package ai.fourhz.meeting.service

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.data.MeetingStore
import ai.fourhz.meeting.device.DeviceEvent
import ai.fourhz.meeting.device.DeviceState
import ai.fourhz.meeting.device.PenButtonPolicy
import ai.fourhz.meeting.device.RecorderAction
import ai.fourhz.meeting.device.RecorderMode
import ai.fourhz.meeting.device.RecordingFile
import ai.fourhz.meeting.device.Task
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File

/**
 * 用背贴录的一场会议。
 * [recorded]：已看到背贴为这场会议在录音（之后背贴回到待机就是这场录音结束了）；[file] 是背贴上的录音文件名。
 * [stopping]：用户点了结束，等背贴停下。[hidden]：用户先回了首页，录音在背贴上继续。
 * [address]：这场会议用的背贴；只对它发命令、认它的录音（旧版本留下的会议没有，连上的第一台认作它）。
 */
internal data class PenLive(
    val title: String,
    val startedAt: Long,
    val address: String? = null,
    val recorded: Boolean = false,
    val file: String? = null,
    val stopping: Boolean = false,
    val hidden: Boolean = false,
)

internal enum class SyncPhase { QUEUED, DOWNLOADING, WAITING_TRANSCRIBE, TRANSCRIBING, FAILED }

/** 同步失败的环节：取回（录音还在背贴上）或转写（录音已在手机上，重试不用再取回）。 */
internal enum class SyncFailure { FETCH, TRANSCRIBE }

/** 一条待同步的背贴录音。[fromLive]：来自 App 里开始的会议（结束后界面要接着显示取回进度）。 */
internal data class PenSync(
    val address: String,
    val file: RecordingFile,
    val title: String,
    val startedAt: Long? = null,
    val phase: SyncPhase = SyncPhase.QUEUED,
    val progress: Float? = null,
    val fromLive: Boolean = false,
    val failure: SyncFailure? = null,
) {
    /** 背贴 + 文件名：不同背贴上可能有同名文件。 */
    val id get() = key(address, file.name)
}

internal fun key(address: String, name: String) = "$address|$name"

/** 多台背贴时会议和取回的归属规则（纯函数，便于单测）。 */
internal object PenOwnership {
    /** 会议能不能对当前连着的背贴发命令：只对这场会议用的那台。 */
    fun commands(live: PenLive, connected: String?) = connected != null && (live.address == null || live.address == connected)

    /** 下一条该处理的取回：本机已有副本的随时可以转写；否则只取当前连着的那台背贴上的（别的背贴的等它连上）。 */
    fun next(syncs: List<PenSync>, connected: String?, hasCopy: (PenSync) -> Boolean): PenSync? =
        syncs.firstOrNull { it.phase == SyncPhase.QUEUED && (hasCopy(it) || it.address == connected) }
}

/** 需要告诉用户、但不属于某条同步的结果。 */
internal enum class PenNotice { NOT_STARTED }

internal data class PenMeetingState(val live: PenLive? = null, val syncs: List<PenSync> = emptyList(), val notice: PenNotice? = null) {
    /** 刚结束的那场会议还在取回、等转写：界面继续停在背贴会议页显示进度。 */
    val handoff get() = syncs.firstOrNull { it.fromLive && it.phase != SyncPhase.TRANSCRIBING }
    /** 背贴会议页是否占据界面。 */
    val showing get() = (live != null && !live.hidden) || handoff != null
    val active get() = live != null || syncs.any { it.phase == SyncPhase.DOWNLOADING || it.phase == SyncPhase.QUEUED }
}

/**
 * 背贴会议编排（中介者）：把设备层的录音和会议层的转写接起来，设备层不认识会议。
 *
 * 会议控制用「期望状态 + 对账」：会议只记录用户想要什么（在录 / 结束），每次设备状态变化时比较背贴的实际状态，
 * 缺什么补发什么命令。这样无论背贴是刚唤醒还没读到状态、链路上有别的操作占着、还是中途断开重连，最终都会收敛：
 * - 还没录：背贴待机 → 补发开始；背贴已在录（先按了键）→ 直接接管这段录音。
 * - 已点结束：背贴还在录 → 补发停止；断开期间点的结束，重连后补发。
 * - 背贴回到待机（App 里结束、背贴上按键结束、App 被杀期间结束）→ 这场录音结束，按文件名进入同步。
 *
 * 同步：按列表比对找出未同步的录音，取回 → 去掉私有头写入本机 → 走现有导入转写（单任务，排队）。
 * 取回的本机副本保留到转写开始，转写失败重试不用再取回。背贴上的文件不删，已同步集合在 DeviceStore。
 */
internal class PenMeetings(private val app: MeetingApp, private val scope: CoroutineScope) {
    private val devices get() = app.devices
    private val prefs = app.getSharedPreferences("pen_meetings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(PenMeetingState(live = restoreLive()))
    val state: StateFlow<PenMeetingState> = _state.asStateFlow()
    private var worker: Job? = null
    /** 对账时已补发的命令次数（同一目标最多 3 次，避免背贴一直拒绝时无限重发）。 */
    private var attempts = 0
    private var attemptFor: RecorderAction? = null

    fun start() {
        devices.owner = _state.value.live?.address
        scope.launch { devices.events.collect(::onEvent) }
        scope.launch { devices.state.collect(::onDevice) }
    }

    // ---------- 会议控制（用户意图） ----------

    /** 用背贴开始一场会议：只记下意图，由对账发出开始命令（背贴已在录就接管）。返回是否开始。 */
    fun begin(title: String = MeetingStore.defaultTitle(System.currentTimeMillis())): Boolean {
        if (_state.value.live != null || devices.state.value.device == null) return false
        setLive(PenLive(title, System.currentTimeMillis(), address = devices.state.value.device?.address))
        _state.update { it.copy(notice = null) }
        DeviceService.sync(app)
        reconcile(devices.state.value)
        return true
    }

    fun pause() = devices.control(RecorderAction.PAUSE)
    fun resume() = devices.control(RecorderAction.RESUME)

    /** 结束会议：断开时也可以点，背贴重连后补发停止。 */
    fun finish() {
        val live = _state.value.live ?: return
        setLive(live.copy(stopping = true))
        reconcile(devices.state.value)
    }

    /** 先回首页：录音在背贴上继续，首页可以回到会议页。 */
    fun hide() {
        _state.value.live?.let { setLive(it.copy(hidden = true)) }
        // 结束后的取回也转到首页显示
        _state.update { s -> s.copy(syncs = s.syncs.map { it.copy(fromLive = false) }) }
    }

    fun show() { _state.value.live?.let { setLive(it.copy(hidden = false)) } }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    /** 清除本机数据：丢掉进行中的背贴会议记录、同步队列和已取回的副本（背贴上的录音不受影响）。 */
    fun reset() {
        worker?.cancel()
        prefs.edit().clear().apply()
        File(app.filesDir, "pen-sync").deleteRecursively()
        _state.value = PenMeetingState()
    }

    fun retry(id: String) {
        _state.update { s -> s.copy(syncs = s.syncs.map { if (it.id == id && it.phase == SyncPhase.FAILED) it.copy(phase = SyncPhase.QUEUED, failure = null) else it }) }
        kick()
    }

    // ---------- 对账 ----------

    private fun onEvent(event: DeviceEvent) {
        // 背贴停止录音：如果正是这场会议的录音，立即收尾（不必等下一次状态比对）。
        if (event is DeviceEvent.Forgotten) return forgotten(event.address)
        val live = _state.value.live ?: return
        // 只认这场会议那台背贴的停止
        if (event is DeviceEvent.RecordingStopped && live.recorded && PenOwnership.commands(live, devices.state.value.device?.address))
            closeLive(event.file ?: live.file)
    }

    /** 背贴被移除：它上面还没取回的录音取不到了，从队列里去掉（本机已有副本的照常转写）。 */
    private fun forgotten(address: String) {
        // 会议用的背贴被移除：这场会议没法再控制和取回了，录音留在背贴上
        if (_state.value.live?.address == address) { attemptFor = null; setLive(null) }
        if (unclaimed?.address == address) unclaimed = null
        _state.update { s -> s.copy(syncs = s.syncs.filter { it.address != address || it.phase == SyncPhase.TRANSCRIBING || it.phase == SyncPhase.WAITING_TRANSCRIBE || localCopy(it).exists() }) }
    }

    private fun reconcile(device: DeviceState) {
        var live = _state.value.live ?: return
        val recorder = device.recorder ?: return
        if (!device.connected || device.operation != null || recorder.switchingTo != null) return
        val here = device.device?.address
        // 别的背贴连上了：这场会议的背贴不在，什么也不做，等它回来
        if (!PenOwnership.commands(live, here)) return
        if (live.address == null && here != null) { live = live.copy(address = here); setLive(live) }
        if (recorder.mode != RecorderMode.IDLE) {
            // 背贴在录：认作这场会议的录音（包括用户先按了键再点开始）。
            if (!live.recorded || (live.file == null && recorder.file != null)) setLive(live.copy(recorded = true, file = recorder.file ?: live.file))
            if (live.stopping) command(RecorderAction.STOP)
            return
        }
        when {
            live.recorded -> closeLive(live.file)                   // 背贴已回到待机：这场录音结束了
            live.stopping -> closeLive(null)                       // 还没开始录就点了结束
            !command(RecorderAction.START) -> {                    // 背贴一直不肯开始：放弃并提示
                setLive(null)
                _state.update { it.copy(notice = PenNotice.NOT_STARTED) }
            }
        }
    }

    /** 补发一条命令；同一目标已试满 3 次返回 false。 */
    private fun command(action: RecorderAction): Boolean {
        if (attemptFor != action) { attemptFor = action; attempts = 0 }
        if (attempts >= 3) return false
        if (devices.control(action)) attempts++
        return true
    }

    /** 会议对应的录音已停止：把标题记到文件名上，等列表刷新后进入同步队列。文件名未知时从列表里认领。 */
    private fun closeLive(file: String?) {
        val live = _state.value.live ?: return
        attemptFor = null
        val address = live.address ?: devices.state.value.device?.address
        if (file != null && address != null) {
            titles = titles + (key(address, file) to live.title)
            starts = starts + (key(address, file) to live.startedAt)
            if (!live.hidden) liveFiles = liveFiles + key(address, file)
        } else if (live.recorded) {
            unclaimed = live.copy(address = address)
        }
        setLive(null)
        // 设备层停止后会自动刷新列表，onDevice 里比对入队；这里再主动读一次，避免列表晚到。
        scope.launch { delay(1500); if (file != null && address != null && _state.value.syncs.none { it.id == key(address, file) }) devices.listFiles() }
    }

    private fun onDevice(device: DeviceState) {
        // 下载进度
        val op = device.operation
        _state.update { s ->
            s.copy(syncs = s.syncs.map {
                if (it.phase == SyncPhase.DOWNLOADING && op?.task == Task.DOWNLOAD && op.file == it.file.name && device.device?.address == it.address) it.copy(progress = op.progress) else it
            })
        }
        reconcile(device)
        val address = device.device?.address ?: return
        val files = device.files ?: return
        if (!device.connected) return
        // 结束时不知道文件名（例如断开期间在背贴上按键结束）：认领会议开始后最新的一条录音。
        unclaimed?.takeIf { it.address == null || it.address == address }?.let { live ->
            files.filter { it.time >= live.startedAt - 60_000 && !devices.store.isSynced(address, it) }.maxByOrNull { it.time }?.let { f ->
                titles = titles + (key(address, f.name) to live.title)
                starts = starts + (key(address, f.name) to live.startedAt)
                unclaimed = null
            }
        }
        // 会议记下的标题、开始时间按「背贴 + 文件名」；旧版本只按文件名，也认
        val known = titles
        val begun = starts
        val shown = liveFiles
        fun title(name: String) = known[key(address, name)] ?: known[name]
        // 第一次读到这台设备的列表：已有录音记为已见，不自动转写历史录音（会议录的除外）。
        if (devices.store.baseline(address, files.filter { title(it.name) == null })) return
        val policy = devices.store.penButton
        val live = _state.value.live?.takeIf { it.address == null || it.address == address }
        val recording = device.recorder?.takeIf { it.mode != RecorderMode.IDLE }?.file ?: live?.file
        val queued = _state.value.syncs.filter { it.address == address }.map { it.file.name }.toSet()
        val unsynced = files.filter { it.name !in queued && it.name != recording && it.size > 0 && !devices.store.isSynced(address, it) }
        val fresh = unsynced.filter { title(it.name) != null || policy == PenButtonPolicy.IMPORT }
        // 策略为「不处理」时录的按键录音记为已见：之后再打开自动转写，也不会把积压的旧录音一下子全转了。
        if (policy == PenButtonPolicy.NONE) devices.store.markSeen(address, unsynced.filter { title(it.name) == null })
        if (fresh.isEmpty()) return kick()
        _state.update { s ->
            s.copy(syncs = s.syncs + fresh.map {
                val k = key(address, it.name)
                val time = (begun[k] ?: begun[it.name]) ?: it.time.takeIf { t -> t > 0 }
                PenSync(address, it, title(it.name) ?: MeetingStore.defaultTitle(time ?: System.currentTimeMillis()), time, fromLive = k in shown || it.name in shown)
            })
        }
        kick()
    }

    // ---------- 同步队列 ----------

    private fun kick() {
        if (worker?.isActive == true || _state.value.syncs.none { it.phase == SyncPhase.QUEUED }) return
        DeviceService.sync(app)
        worker = scope.launch {
            while (true) {
                // 本机已有取回的副本就不需要连接；否则只取当前连着的那台背贴上的，别的等它连上后 onDevice 再 kick。
                val connected = devices.state.value.takeIf { it.connected }?.device?.address
                val next = PenOwnership.next(_state.value.syncs, connected) { localCopy(it).exists() } ?: break
                runCatching { syncOne(next) }.onFailure { fail(next.id, SyncFailure.FETCH) }
            }
            DeviceService.sync(app)
        }
    }

    /** 本机副本：按背贴分开存（旧版本按文件名存在根目录的也认）。 */
    private fun localCopy(item: PenSync): File {
        val dir = File(app.filesDir, "pen-sync")
        val name = item.file.name.substringAfterLast('/')
        return File(dir, name).takeIf { it.exists() } ?: File(File(dir, item.address.filter { it.isLetterOrDigit() }), name)
    }

    private suspend fun syncOne(item: PenSync) {
        val name = item.file.name
        val id = item.id
        val copy = localCopy(item)
        if (!copy.exists()) {
            set(id) { it.copy(phase = SyncPhase.DOWNLOADING, progress = 0f) }
            val pulled = devices.pullWhenFree(name, item.address)
            if (pulled == null) {
                // 断开或换成了别的背贴：回到队列等它连上；连着这台却失败：标失败让用户重试。
                if (devices.state.value.connected && devices.state.value.device?.address == item.address) fail(id, SyncFailure.FETCH)
                else set(id) { it.copy(phase = SyncPhase.QUEUED, progress = null) }
                return
            }
            // 先写临时文件再改名：进程中途被杀不会留下半个副本。
            withContext(Dispatchers.IO) {
                copy.parentFile?.mkdirs()
                val part = File(copy.path + ".part")
                pulled.file.inputStream().use { input ->
                    input.channel.position(pulled.offset)
                    part.outputStream().use { input.copyTo(it) }
                }
                check(part.renameTo(copy))
            }
        }
        set(id) { it.copy(phase = SyncPhase.WAITING_TRANSCRIBE, progress = null) }
        // 转写是单任务：等手机正在开的会或别的导入结束。
        while (MeetingController.busy) delay(1000)
        runCatching { MeetingService.startImport(app, Uri.fromFile(copy), item.title, null, item.startedAt) }
            .onFailure { return fail(id, SyncFailure.TRANSCRIBE) }
        set(id) { it.copy(phase = SyncPhase.TRANSCRIBING) }
        // 等导入真正开始（音频进入会议目录）：之后即使转写失败，也能在会议详情里重新转写，背贴上的这条算已同步。
        // 长录音解码要十几秒：解码期间 preparing 为真，也算已开始
        val began = withTimeoutOrNull(15000L) { while (!MeetingController.busy && !MeetingController.preparing) delay(200); true } == true
        if (!began) return fail(id, SyncFailure.TRANSCRIBE)
        devices.store.markSynced(item.address, item.file)
        titles = titles - id - name
        starts = starts - id - name
        liveFiles = liveFiles - id - name
        while (MeetingController.busy) delay(1000)
        copy.delete()
        _state.update { s -> s.copy(syncs = s.syncs.filter { it.id != id }) }
    }

    private fun fail(id: String, failure: SyncFailure) = set(id) { it.copy(phase = SyncPhase.FAILED, progress = null, failure = failure) }

    private fun set(id: String, change: (PenSync) -> PenSync) =
        _state.update { s -> s.copy(syncs = s.syncs.map { if (it.id == id) change(it) else it }) }

    // ---------- 持久化（进程被杀后恢复） ----------

    private fun map(key: String) = prefs.getString(key, null)?.let { raw -> JSONObject(raw).let { j -> j.keys().asSequence().associateWith { j.get(it) } } }.orEmpty()

    private var titles: Map<String, String>
        get() = map("titles").mapValues { it.value.toString() }
        set(value) = prefs.edit().putString("titles", JSONObject(value).toString()).apply()

    private var starts: Map<String, Long>
        get() = map("starts").mapValues { (it.value as Number).toLong() }
        set(value) = prefs.edit().putString("starts", JSONObject(value).toString()).apply()

    private var liveFiles: Set<String>
        get() = prefs.getStringSet("live_files", emptySet()).orEmpty()
        set(value) = prefs.edit().putStringSet("live_files", value).apply()

    /** 结束时文件名未知、待从列表认领的会议。 */
    private var unclaimed: PenLive?
        get() = prefs.getString("unclaimed", null)?.let { JSONObject(it) }?.let {
            PenLive(it.getString("title"), it.getLong("startedAt"), it.optString("address").ifEmpty { null }, recorded = true)
        }
        set(value) = prefs.edit().apply {
            if (value == null) remove("unclaimed")
            else putString("unclaimed", JSONObject().put("title", value.title).put("startedAt", value.startedAt).put("address", value.address ?: "").toString())
        }.apply()

    private fun setLive(live: PenLive?) {
        prefs.edit().apply {
            if (live == null) remove("live")
            else putString("live", JSONObject().put("title", live.title).put("startedAt", live.startedAt).put("recorded", live.recorded)
                .put("file", live.file ?: "").put("stopping", live.stopping).put("address", live.address ?: "").toString())
        }.apply()
        _state.update { it.copy(live = live) }
        devices.owner = live?.address
    }

    private fun restoreLive(): PenLive? {
        val json = prefs.getString("live", null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        return PenLive(json.getString("title"), json.getLong("startedAt"), json.optString("address").ifEmpty { null },
            json.optBoolean("recorded"), json.optString("file").ifEmpty { null }, json.optBoolean("stopping"))
    }
}
