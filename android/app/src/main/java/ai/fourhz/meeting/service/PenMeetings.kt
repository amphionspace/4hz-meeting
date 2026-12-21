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

/** 用背贴录的一场会议（录音进行中）。[stopping]：已点结束，等背贴停下。 */
internal data class PenLive(val title: String, val startedAt: Long, val stopping: Boolean = false)

internal enum class SyncPhase { QUEUED, DOWNLOADING, WAITING_TRANSCRIBE, TRANSCRIBING, FAILED }

/** 一条待同步的背贴录音。[fromLive]：来自 App 里开始的会议（结束后界面要接着显示取回进度）。 */
internal data class PenSync(
    val address: String,
    val file: RecordingFile,
    val title: String,
    val phase: SyncPhase = SyncPhase.QUEUED,
    val progress: Float? = null,
    val fromLive: Boolean = false,
)

internal data class PenMeetingState(val live: PenLive? = null, val syncs: List<PenSync> = emptyList()) {
    /** 刚结束的那场会议还在取回、等转写：界面继续停在背贴会议页显示进度。 */
    val handoff get() = syncs.firstOrNull { it.fromLive && it.phase != SyncPhase.TRANSCRIBING }
    val active get() = live != null || syncs.any { it.phase == SyncPhase.DOWNLOADING || it.phase == SyncPhase.QUEUED }
}

/**
 * 背贴会议编排（中介者）：把设备层的录音和会议层的转写接起来，设备层不认识会议。
 *
 * - 开始：背贴已连接时让背贴录音，记下会议标题（落盘，进程被杀后恢复）。
 * - 结束：背贴停止后，按列表比对找出未同步的录音，取回 → 去掉私有头写入本机 → 走现有导入转写。
 * - 按键录音：按 [PenButtonPolicy] 决定是否自动同步。背贴上的文件不删，已同步集合在 DeviceStore。
 * - 转写是单任务：取回后的转写排队，等当前会议或导入结束再开始。
 */
internal class PenMeetings(private val app: MeetingApp, private val scope: CoroutineScope) {
    private val devices get() = app.devices
    private val prefs = app.getSharedPreferences("pen_meetings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(PenMeetingState(live = restoreLive()))
    val state: StateFlow<PenMeetingState> = _state.asStateFlow()
    private var worker: Job? = null

    fun start() {
        scope.launch { devices.events.collect(::onEvent) }
        scope.launch { devices.state.collect(::onDevice) }
    }

    // ---------- 会议控制 ----------

    /** 用背贴开始一场会议。背贴已在录（用户先按了键）就直接接管这段录音。返回是否开始。 */
    fun begin(title: String = MeetingStore.defaultTitle(System.currentTimeMillis())): Boolean {
        val device = devices.state.value
        if (!device.connected || _state.value.live != null) return false
        val live = PenLive(title, System.currentTimeMillis())
        saveLive(live)
        _state.update { it.copy(live = live) }
        if (device.recorder?.mode == RecorderMode.IDLE) devices.control(RecorderAction.START)
        DeviceService.sync(app)
        return true
    }

    fun pause() = devices.control(RecorderAction.PAUSE)
    fun resume() = devices.control(RecorderAction.RESUME)

    fun finish() {
        val live = _state.value.live ?: return
        _state.update { it.copy(live = live.copy(stopping = true)) }
        if (devices.state.value.recorder?.mode == RecorderMode.IDLE) closeLive(null)
        else devices.control(RecorderAction.STOP)
    }

    fun retry(name: String) {
        _state.update { s -> s.copy(syncs = s.syncs.map { if (it.file.name == name && it.phase == SyncPhase.FAILED) it.copy(phase = SyncPhase.QUEUED) else it }) }
        kick()
    }

    // ---------- 设备事件 ----------

    private fun onEvent(event: DeviceEvent) {
        if (event is DeviceEvent.RecordingStopped) closeLive(event.file)
    }

    /** 会议对应的录音已停止：把标题记到文件名上，等列表刷新后进入同步队列。 */
    private fun closeLive(file: String?) {
        val live = _state.value.live ?: return
        if (file != null) titles = titles + (file to live.title)
        if (file != null) liveFiles = liveFiles + file
        saveLive(null)
        _state.update { it.copy(live = null) }
        // 设备层停止后会自动刷新列表，onDevice 里比对入队；这里再主动读一次，避免列表晚到。
        scope.launch { delay(1500); if (_state.value.syncs.none { it.file.name == file }) devices.listFiles() }
    }

    private fun onDevice(device: DeviceState) {
        // 下载进度
        val op = device.operation
        _state.update { s ->
            s.copy(syncs = s.syncs.map {
                if (it.phase == SyncPhase.DOWNLOADING) it.copy(progress = if (op?.task == Task.DOWNLOAD && op.file == it.file.name) op.progress else it.progress) else it
            })
        }
        // App 被杀期间背贴已停止：恢复出来的会议没有对应的录音了，收掉（录音按按键策略同步）。
        val live = _state.value.live
        val recorder = device.recorder
        if (live != null && !live.stopping && recorder != null && recorder.mode == RecorderMode.IDLE && recorder.switchingTo == null &&
            device.operation == null && System.currentTimeMillis() - live.startedAt > 15000) closeLive(null)
        val address = device.device?.address ?: return
        val files = device.files ?: return
        if (!device.connected) return
        // 第一次读到这台设备的列表：已有录音记为已见，不自动转写历史录音（会议录的除外）。
        if (devices.store.baseline(address, files.filter { it.name !in titles })) return
        val policy = devices.store.penButton
        val recording = device.recorder?.takeIf { it.mode != RecorderMode.IDLE }?.file
        val queued = _state.value.syncs.map { it.file.name }.toSet()
        val fresh = files.filter {
            it.name !in queued && it.name != recording && it.size > 0 && !devices.store.isSynced(address, it) &&
                (it.name in titles || policy == PenButtonPolicy.IMPORT)
        }
        if (fresh.isEmpty()) return kick()
        _state.update { s ->
            s.copy(syncs = s.syncs + fresh.map {
                PenSync(address, it, titles[it.name] ?: MeetingStore.defaultTitle(it.time.takeIf { t -> t > 0 } ?: System.currentTimeMillis()),
                    fromLive = it.name in liveFiles)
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
                val next = _state.value.syncs.firstOrNull { it.phase == SyncPhase.QUEUED } ?: break
                if (!devices.state.value.connected) break // 连上后 onDevice 会再 kick
                runCatching { syncOne(next) }.onFailure { set(next.file.name) { s -> s.copy(phase = SyncPhase.FAILED) } }
            }
            DeviceService.sync(app)
        }
    }

    private suspend fun syncOne(item: PenSync) {
        val name = item.file.name
        set(name) { it.copy(phase = SyncPhase.DOWNLOADING, progress = 0f) }
        val pulled = devices.pullWhenFree(name)
        if (pulled == null) {
            // 断开或下载失败：断开时回到队列等重连，否则标失败让用户重试。
            set(name) { it.copy(phase = if (devices.state.value.connected) SyncPhase.FAILED else SyncPhase.QUEUED, progress = null) }
            return
        }
        val dir = File(app.filesDir, "pen-sync").apply { mkdirs() }
        val copy = File(dir, name.substringAfterLast('/'))
        withContext(Dispatchers.IO) {
            pulled.file.inputStream().use { input ->
                input.channel.position(pulled.offset)
                copy.outputStream().use { input.copyTo(it) }
            }
        }
        set(name) { it.copy(phase = SyncPhase.WAITING_TRANSCRIBE, progress = null) }
        // 转写是单任务：等手机正在开的会或别的导入结束。
        while (MeetingController.busy) delay(1000)
        MeetingService.startImport(app, Uri.fromFile(copy), item.title, null)
        set(name) { it.copy(phase = SyncPhase.TRANSCRIBING) }
        // 等导入真正开始（音频进入会议目录）再结束：之后即使转写失败，也能在会议详情里重新转写。
        val began = withTimeoutOrNull(15000L) { while (!MeetingController.busy) delay(200); true } == true
        if (!began) {
            set(name) { it.copy(phase = SyncPhase.FAILED) }
            return
        }
        while (MeetingController.busy) delay(1000)
        devices.store.markSynced(item.address, item.file)
        titles = titles - name
        liveFiles = liveFiles - name
        copy.delete()
        _state.update { s -> s.copy(syncs = s.syncs.filter { it.file.name != name }) }
    }

    private fun set(name: String, change: (PenSync) -> PenSync) =
        _state.update { s -> s.copy(syncs = s.syncs.map { if (it.file.name == name) change(it) else it }) }

    // ---------- 持久化 ----------

    private var titles: Map<String, String>
        get() = prefs.getString("titles", null)?.let { raw -> JSONObject(raw).let { j -> j.keys().asSequence().associateWith { j.getString(it) } } }.orEmpty()
        set(value) = prefs.edit().putString("titles", JSONObject(value).toString()).apply()

    private var liveFiles: Set<String>
        get() = prefs.getStringSet("live_files", emptySet()).orEmpty()
        set(value) = prefs.edit().putStringSet("live_files", value).apply()

    private fun saveLive(live: PenLive?) = prefs.edit().apply {
        if (live == null) remove("live_title").remove("live_started")
        else putString("live_title", live.title).putLong("live_started", live.startedAt)
    }.apply()

    private fun restoreLive(): PenLive? {
        val title = prefs.getString("live_title", null) ?: return null
        return PenLive(title, prefs.getLong("live_started", System.currentTimeMillis()))
    }
}
