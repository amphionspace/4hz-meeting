package ai.fourhz.meeting.device

import ai.fourhz.meeting.device.aipen.AiPenScanner
import ai.fourhz.meeting.device.aipen.AiPenSession
import ai.fourhz.meeting.device.aipen.FrameLog
import ai.fourhz.meeting.device.aipen.PenLink
import ai.fourhz.meeting.device.aipen.PenRadio
import ai.fourhz.meeting.device.aipen.PenStatus
import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 外接录音设备的门面：界面和会议联动只和它打交道。
 *
 * - 状态：[state] 是唯一状态源，所有写入都经 [update]。
 * - 事件：[events] 推送录音开始/停止、意外断开，供 service 层编排（设备层不认识会议）。
 * - 并发：同一时刻只跑一个 [Operation]；连接和等待唤醒单独一个任务，不占用操作槽，页面不会被锁住。
 */
internal class DeviceManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val scanner: PenRadio = AiPenScanner(context),
) {
    val store = DeviceStore(context)
    private val _state = MutableStateFlow(DeviceState(known = store.devices()))
    val state: StateFlow<DeviceState> = _state.asStateFlow()
    private val _level = MutableStateFlow(0f)
    /** 录音电平 0..1（单独一路，避免每秒 11 次刷新整份状态）。 */
    val level: StateFlow<Float> = _level.asStateFlow()
    private val _events = MutableSharedFlow<DeviceEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<DeviceEvent> = _events

    private var session: AiPenSession? = null
    /** 同时等多台背贴唤醒时的候选链路；有一台连上后其余关掉。 */
    private var waiters: List<AiPenSession> = emptyList()
    private var linkJob: Job? = null

    /** 背贴会议用的那台：会议进行中后台只等它唤醒（由会议编排设置）。 */
    var owner: String? = null
        set(value) {
            if (field == value) return
            field = value
            // 正在等别的背贴时，改成只等会议那台
            val link = state.value.link
            if (value != null && link is Link.Waiting && (link.device.address != value || link.others.isNotEmpty())) { disconnect(); awaitKnown() }
        }
    private var operationJob: Job? = null
    private var scanTimeout: Job? = null

    private inline fun update(change: (DeviceState) -> DeviceState) = _state.update(change)
    private fun notify(problem: Problem?) = update { it.copy(notice = problem?.let(::Notice)) }

    // ---------- 生命周期 ----------

    private val hasPermission get() = (if (android.os.Build.VERSION.SDK_INT >= 31)
        listOf(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
    else listOf(android.Manifest.permission.ACCESS_FINE_LOCATION))
        .all { context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }

    /**
     * App 启动时调用：有已保存的设备就挂起等待唤醒，这样首页「开始会议」能直接用背贴；
     * 手机蓝牙关闭时断开，重新打开后再次等待。
     */
    fun start() {
        val filter = android.content.IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, intent: android.content.Intent) {
                when (intent.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1)) {
                    android.bluetooth.BluetoothAdapter.STATE_ON -> resume()
                    android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF, android.bluetooth.BluetoothAdapter.STATE_OFF ->
                        if (state.value.link != Link.Idle) disconnect(Problem.BLUETOOTH_OFF)
                }
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
        resume()
    }

    /** 有权限、蓝牙开着、没在连接时，进入等待唤醒。 */
    fun resume() {
        if (hasPermission && scanner.available) awaitKnown()
    }

    // ---------- 扫描与连接 ----------

    fun scan() {
        val current = state.value
        if (current.scanning || current.operation?.task == Task.SAVE) return
        if (current.link != Link.Idle) disconnect()
        update { it.copy(scanning = true, candidates = emptyList(), notice = null) }
        val started = try {
            scanner.start(
                onFound = { found -> update { it.copy(candidates = (it.candidates + found).sortedByDescending(Candidate::isPen)) } },
                onFailed = { update { it.copy(scanning = false, notice = Notice(Problem.SCAN_FAILED)) } },
            )
        } catch (_: SecurityException) {
            update { it.copy(scanning = false, notice = Notice(Problem.PERMISSION)) }
            return
        }
        if (!started) return update { it.copy(scanning = false, notice = Notice(Problem.BLUETOOTH_OFF)) }
        scanTimeout = scope.launch {
            delay(12000)
            stopScan()
            if (state.value.candidates.isEmpty()) notify(Problem.NOT_FOUND)
        }
    }

    fun stopScan() {
        scanTimeout?.cancel()
        scanner.stop()
        update { it.copy(scanning = false) }
    }

    /**
     * 已保存的设备不在线时挂起等待：用户按一下设备按键，系统扫到广播就自动连上。
     * 保存了多台时同时等，哪台先唤醒就连哪台（同一时刻只保持一条连接）。
     */
    fun awaitKnown() {
        if (state.value.link != Link.Idle || state.value.operation?.task == Task.SAVE) return
        val targets = PenChoice.toAwait(state.value.known, owner)
        when (targets.size) {
            0 -> Unit
            1 -> connect(targets[0].address, waitForWake = true)
            else -> awaitAny(targets)
        }
    }

    private fun awaitAny(targets: List<SavedDevice>) {
        stopScan()
        val log = FrameLog(context.getExternalFilesDir("pen"))
        val candidates = targets.mapNotNull { d -> scanner.connector(d.address, log)?.let { c -> d to newSession(d.address, c, log) } }
        if (candidates.isEmpty()) return notify(Problem.BLUETOOTH_OFF)
        waiters = candidates.map { it.second }
        update { it.copy(link = Link.Waiting(candidates[0].first, candidates.drop(1).map { c -> c.first })) }
        linkJob = scope.launch {
            val winner = CompletableDeferred<Pair<SavedDevice, AiPenSession>>()
            val tries = candidates.map { (d, s) ->
                launch {
                    // 某一台的链路出错只算这台没等到，不影响其他几台
                    try {
                        s.open(waitForWake = true)
                        winner.complete(d to s)
                    } catch (e: Exception) {
                        if (e is CancellationException && e !is TimeoutCancellationException) throw e
                        Log.w(TAG, "wait failed: ${e.javaClass.simpleName}")
                    }
                }
            }
            val all = launch { tries.forEach { it.join() }; winner.completeExceptionally(IllegalStateException("none woke")) }
            val picked = try {
                winner.await()
            } catch (e: Exception) {
                // 取消等待（用户点取消、改连某一台、移除设备）：直接结束，不能再走断开，否则会断掉刚发起的新连接
                if (e is CancellationException) { all.cancel(); tries.forEach { it.cancel() }; throw e }
                null
            }
            all.cancel()
            tries.forEach { it.cancel() }
            candidates.forEach { (_, s) -> if (s !== picked?.second) s.close() }
            waiters = emptyList()
            if (picked == null) { disconnect(Problem.INTERRUPTED); return@launch }
            session = picked.second
            // 选中前收到的状态被挡掉了，补一次
            picked.second.latest?.let(::onStatus)
            established(picked.second, picked.first)
        }
    }

    /** 每条链路的回调只在它是当前连接时才生效：多台同时等待时，没被选中的那几台的回调不能改状态。 */
    private fun newSession(address: String, connector: (PenLink.Listener) -> PenLink, log: FrameLog): AiPenSession {
        lateinit var mine: AiPenSession
        val guard = object : AiPenSession.Listener {
            override fun onStatus(status: PenStatus) { if (session === mine) this@DeviceManager.onStatus(status) }
            override fun onResponsive(responsive: Boolean) { if (session === mine) this@DeviceManager.onResponsive(responsive) }
            override fun onUnresponsive() { if (session === mine) this@DeviceManager.onUnresponsive() }
            override fun onDropped(code: Int) { if (session === mine) this@DeviceManager.onDropped(code) }
            override fun onLevel(level: Float) { if (session === mine) this@DeviceManager.onLevel(level) }
        }
        mine = AiPenSession(address, connector, scope, log, guard)
        return mine
    }

    fun connect(address: String, waitForWake: Boolean = false) {
        // 正在后台等待唤醒时，用户点了某一台：先停掉等待，再连这台
        if (!waitForWake && state.value.link is Link.Waiting) disconnect()
        val current = state.value
        if (current.link != Link.Idle || current.operation?.task == Task.SAVE) return
        val saved = current.candidates.firstOrNull { it.device.address == address }?.device
            ?: current.known.firstOrNull { it.address == address } ?: return
        val log = FrameLog(context.getExternalFilesDir("pen"))
        val connector = scanner.connector(address, log) ?: return notify(Problem.BLUETOOTH_OFF)
        stopScan()
        val next = newSession(address, connector, log)
        session = next
        update { it.copy(link = if (waitForWake) Link.Waiting(saved) else Link.Connecting(saved), notice = if (waitForWake) it.notice else null) }
        linkJob = scope.launch {
            try {
                next.open(waitForWake)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                Log.w(TAG, "connect failed: ${e.javaClass.simpleName}")
                if (session === next) disconnect(Problem.INTERRUPTED)
                return@launch
            }
            established(next, saved)
        }
    }

    /** 链路已建立：记下设备、读信息、对时、读列表、开看门狗。 */
    private suspend fun established(next: AiPenSession, saved: SavedDevice) {
        try {
            // 已建立 GATT 即视为连接成功；录音状态读不到（固件帧与文档不符等）也保留连接，由看门狗补查。
            update { it.copy(link = Link.Connected(saved), notice = null, operation = Operation(Task.CONNECT)) }
            store.remember(saved)
            update { it.copy(known = store.devices()) }
            val info = next.readInfo()
            next.syncClock()
            update { it.copy(info = info, notice = if (it.recorder == null) Notice(Problem.STATUS_UNREADABLE) else it.notice) }
            if (next.latest?.mode == 0) loadFiles(next)
            next.startWatchdog()
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            Log.w(TAG, "connect failed: ${e.javaClass.simpleName}")
            if (session === next) disconnect(Problem.INTERRUPTED)
        } finally {
            if (session === next) update { if (it.operation?.task == Task.CONNECT) it.copy(operation = null) else it }
        }
    }

    /** 断开连接（也用于取消等待唤醒）。设备本身不受影响，正在进行的录音会在设备上继续。 */
    fun disconnect(problem: Problem? = null) {
        stopScan()
        linkJob?.cancel()
        operationJob?.cancel()
        session?.close()
        session = null
        waiters.forEach { it.close() }
        waiters = emptyList()
        _level.value = 0f
        update {
            val recording = it.recorder?.mode?.let { mode -> mode != RecorderMode.IDLE } == true
            it.copy(link = Link.Idle, candidates = emptyList(), recorder = null, info = null, files = null,
                operation = it.operation?.takeIf { op -> op.task == Task.SAVE },
                notice = problem?.let { p -> Notice(p, recordingContinues = recording) })
        }
    }

    /** 清除本机数据：断开并忘记所有设备。设备上的录音不受影响。 */
    fun reset() {
        disconnect()
        store.clear()
        update { it.copy(known = emptyList(), pulled = null, notice = null) }
    }

    fun forget(address: String) {
        val link = state.value.link
        val involved = link.device?.address == address || (link as? Link.Waiting)?.others?.any { it.address == address } == true
        if (involved) disconnect()
        store.forget(address)
        update { it.copy(known = store.devices(), notice = null) }
        _events.tryEmit(DeviceEvent.Forgotten(address))
        // 还保存着别的背贴：继续在后台等它们
        if (involved) awaitKnown()
    }

    // ---------- 设备回调（主线程） ----------

    private fun onStatus(status: PenStatus) {
        val before = state.value.recorder
        val mode = status.recorderMode
        if (mode != RecorderMode.RECORDING) _level.value = 0f
        val next = Recorder(mode, status.seconds, status.source, System.currentTimeMillis(),
            file = status.file ?: before?.file?.takeIf { mode != RecorderMode.IDLE },
            switchingTo = before?.switchingTo?.takeIf { it != mode })
        update {
            it.copy(recorder = next,
                link = (it.link as? Link.Connected)?.copy(responsive = true) ?: it.link,
                notice = it.notice?.takeIf { n -> n.problem != Problem.STATUS_UNREADABLE })
        }
        if (before == null || before.mode == mode) return
        if (before.mode == RecorderMode.IDLE) _events.tryEmit(DeviceEvent.RecordingStarted(next.file))
        else if (mode == RecorderMode.IDLE) {
            _events.tryEmit(DeviceEvent.RecordingStopped(before.file))
            // 在设备上按键停止录音后，自动刷新列表把新录音带出来。
            if (state.value.operation == null) scope.launch { delay(600); if (state.value.recorder?.mode == RecorderMode.IDLE) listFiles() }
        }
    }

    private fun onResponsive(responsive: Boolean) =
        update { s -> (s.link as? Link.Connected)?.let { s.copy(link = it.copy(responsive = responsive)) } ?: s }

    private fun onUnresponsive() = disconnect(Problem.UNRESPONSIVE)

    private fun onLevel(level: Float) { _level.value = level }

    /** 意外断开：设备空闲约 5 分钟会自动休眠（断开码 8）。断开后转入等待唤醒，按键即自动重连。 */
    private fun onDropped(code: Int) {
        if (session == null) return
        // 只有连上过才转入等待唤醒；连接阶段就失败的不自动重试，避免系统反复回调时死循环。
        val wasConnected = state.value.connected
        val asleep = code == 8
        disconnect(if (asleep) Problem.ASLEEP else Problem.DROPPED)
        if (!wasConnected) return
        _events.tryEmit(DeviceEvent.Dropped(asleep))
        awaitKnown()
    }

    // ---------- 操作 ----------

    /** 在已连接时跑一个操作；已有操作在跑则忽略。链路异常时断开并提示。 */
    private fun launchOperation(operation: Operation, block: suspend (AiPenSession) -> Unit): Boolean {
        val current = session ?: return false
        if (!state.value.connected || state.value.operation != null) return false
        update { it.copy(operation = operation, notice = null) }
        operationJob = scope.launch {
            try {
                block(current)
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                Log.w(TAG, "${operation.task} failed: ${e.javaClass.simpleName}")
                if (session === current) disconnect(Problem.INTERRUPTED)
            } finally {
                if (session === current) update { it.copy(operation = null) }
            }
        }
        return true
    }

    fun refresh() = launchOperation(Operation(Task.REFRESH)) { s ->
        val info = s.readInfo()
        update { it.copy(info = info, notice = if (it.recorder == null) Notice(Problem.STATUS_UNREADABLE) else null) }
    }

    fun setUsb(on: Boolean) = launchOperation(Operation(if (on) Task.USB_ON else Task.USB_OFF)) { s ->
        val usb = s.setUsb(on)
        update { it.copy(info = (it.info ?: DeviceInfo()).copy(usb = usb), notice = if (usb != on) Notice(Problem.USB_UNCONFIRMED) else null) }
    }

    fun control(action: RecorderAction) = launchOperation(Operation(Task.valueOf(action.name))) { s ->
        update { it.copy(recorder = it.recorder?.copy(switchingTo = action.target)) }
        try {
            notify(s.control(action))
            if (action == RecorderAction.STOP && s.latest?.mode == 0) loadFiles(s)
        } finally {
            update { it.copy(recorder = it.recorder?.copy(switchingTo = null)) }
        }
    }

    fun listFiles() = launchOperation(Operation(Task.LIST)) { loadFiles(it) }

    private suspend fun loadFiles(s: AiPenSession) {
        update { it.copy(files = null) }
        val files = s.list()
        update { it.copy(files = files, notice = if (files == null) Notice(Problem.LIST_INCOMPLETE) else it.notice) }
    }

    fun fetch(name: String) = launchOperation(Operation(Task.DOWNLOAD, name)) { pull(it, name) }

    /**
     * 等当前操作结束后按文件名取回一段录音（会议联动用）。录音刚停止时列表可能稍晚出现，最多重试 3 次。
     * 未连接、连着的不是 [address] 这台或失败返回 null。
     */
    suspend fun pullWhenFree(name: String, address: String): PulledRecording? {
        while (session != null && state.value.operation != null) delay(300)
        // 录音在别的背贴上：不从当前这台取
        if (state.value.device?.address != address) return null
        var result: PulledRecording? = null
        val done = Job()
        val started = launchOperation(Operation(Task.DOWNLOAD, name)) { s ->
            try {
                for (attempt in 0 until 3) {
                    loadFiles(s)
                    if (state.value.files?.any { it.name == name } == true) break
                    if (attempt < 2) delay(1200)
                }
                result = pull(s, name)
            } finally {
                done.complete()
            }
        }
        if (!started) return null
        done.join()
        return result
    }

    private suspend fun pull(s: AiPenSession, name: String): PulledRecording? {
        val source = state.value.device?.label ?: return null
        val outcome = s.download(name, context.cacheDir) { p -> update { it.copy(operation = Operation(Task.DOWNLOAD, name, p)) } }
        if (outcome is AiPenSession.Download.Failed) {
            notify(outcome.problem)
            return null
        }
        outcome as AiPenSession.Download.Done
        val pulled = PulledRecording(source, name, outcome.size, outcome.file, outcome.playable, outcome.offset)
        state.value.pulled?.file?.delete()
        update { it.copy(pulled = pulled, operation = Operation(Task.CONFIRM_SYNC)) }
        if (!s.confirmSync()) notify(Problem.SYNC_UNCONFIRMED)
        loadFiles(s)
        return pulled
    }

    fun cancelDownload() {
        val name = state.value.operation?.takeIf { it.task == Task.DOWNLOAD }?.file ?: return
        operationJob?.cancel()
        session?.cancelDownload(name)
        update { it.copy(operation = null) }
    }

    /** 把取回的录音另存到用户选择的位置；不需要连接。 */
    fun save(target: Uri) {
        val pending = state.value.pulled ?: return
        if (state.value.operation != null) return
        update { it.copy(operation = Operation(Task.SAVE), notice = null) }
        scope.launch {
            try {
                withContext(Dispatchers.IO) { RecordingFiles.save(context, pending, target) }
                update { it.copy(pulled = pending.copy(saved = target)) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                notify(Problem.SAVE_FAILED)
            } finally {
                update { if (it.operation?.task == Task.SAVE) it.copy(operation = null) else it }
            }
        }
    }

    companion object {
        private const val TAG = "MeetingDevice"
    }
}
