package ai.fourhz.meeting.service

import ai.fourhz.meeting.i18n.tr
import ai.fourhz.meeting.R
import ai.fourhz.meeting.audio.AudioSource
import ai.fourhz.meeting.audio.compressImport
import ai.fourhz.meeting.stream.ImportStage
import ai.fourhz.meeting.stream.PrerecordedClient
import ai.fourhz.meeting.stream.prerecordedResult
import ai.fourhz.meeting.audio.VoiceSample
import ai.fourhz.meeting.audio.FRAME_BYTES
import ai.fourhz.meeting.data.IncompleteReason
import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.MeetingStatus
import ai.fourhz.meeting.data.MeetingStore
import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.data.SavedSpeaker
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.data.Voiceprints
import ai.fourhz.meeting.stream.MeetingReducer
import ai.fourhz.meeting.stream.MeetingSnapshot
import ai.fourhz.meeting.data.StreamEndpoint
import ai.fourhz.meeting.stream.StreamClient
import ai.fourhz.meeting.stream.StreamFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.FileOutputStream
import java.util.UUID

internal val ImportStage.label: Int get() = when (this) {
    ImportStage.PREPARING -> R.string.file_preparing
    ImportStage.UPLOADING -> R.string.file_uploading
    ImportStage.PROCESSING -> R.string.file_processing
    ImportStage.CANCELLING -> R.string.file_cancelling
}

enum class Phase { IDLE, LIVE, FINISHING }

/** 转写这一路的状态，状态条按它显示文字（不只靠颜色）。 */
/** RECONNECTING：网络断了，正在接回同一场会话（录音照常保存，连上后补发）。 */
enum class Transcribing { CONNECTING, ON, RECONNECTING, PAUSED_NETWORK, SERVICE_DOWN, AUTH_FAILED, AUDIO_ONLY }

data class LiveState(
    val phase: Phase = Phase.IDLE,
    val meetingId: String? = null,
    val imported: Boolean = false,
    val title: String = "",
    val elapsed: Double = 0.0,
    /** 导入文件的总时长。 */
    val total: Double? = null,
    val transcribing: Transcribing = Transcribing.CONNECTING,
    val snapshot: MeetingSnapshot? = null,
    /** 结束后可以「不等了，先保存」。 */
    val canSkipWait: Boolean = false,
    /** 刚保存好的会议，界面跳到详情后清掉。 */
    val savedId: String? = null,
    /** 没能开始的原因（麦克风被占用、文件读不出来），常驻显示直到用户关掉。 */
    val error: String? = null,
    /** 用户在会中改的名字（只在本机，优先于服务端的名字）。 */
    val names: Map<String, String> = emptyMap(),
    val matchedNames: Map<String, String> = emptyMap(),
    val voiceError: Boolean = false,
    /** 实际在用的收音设备（麦克风会议才有）。 */
    val input: String? = null,
    /** 收音设备变化要告诉用户的话（断开、切回），常驻到用户关掉。 */
    val inputNotice: String? = null,
    /** 这场结束后要生成的总结（模板名），导入进度页的步骤用；null 表示不总结。 */
    val summaryPlan: String? = null,
    val importStage: ImportStage? = null,
)

/**
 * 一场会议（或一次导入）的全过程：音频来源 → 本地录音文件 + 转写服务 → 事件折叠 → 结束收尾 → 保存。
 * 同一时间只有一场。由 [MeetingService]（前台服务）驱动，界面只读 [state]。
 */
object MeetingController {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state

    @Volatile private var stopRequested = false
    @Volatile private var skipWait = false
    private var client: StreamClient? = null
    @Volatile private var mic: ai.fourhz.meeting.audio.MicSource? = null
    private var reducer = MeetingReducer()

    val busy get() = _state.value.phase != Phase.IDLE
    /** 已经接下一场导入、正在解码音频（长 MP3 要十几秒），还没进入 LIVE。背贴同步据此判断「转写已开始」。 */
    @Volatile var preparing = false
        private set
    /** 服务收下这一场、线程还没跑起来时就算「准备中」，避免背贴同步在这几毫秒里误判。 */
    fun accepting() { stopRequested = false; preparing = true }

    @Volatile private var fileClient: PrerecordedClient? = null

    fun requestStop() {
        stopRequested = true
        fileClient?.interruptTransfer()
    }
    fun skipWaiting() { skipWait = true }
    fun consumeSaved() { _state.value = _state.value.copy(savedId = null) }
    fun clearError() { _state.value = _state.value.copy(error = null) }
    fun clearInputNotice() = publish { it.copy(inputNotice = null) }
    /** 开会中换收音设备。 */
    fun selectInput(key: String) { mic?.select(key) }

    /** 开始前就失败了（还没有录音文件）。 */
    fun failed(e: Exception) {
        val message = when (e.message) {
            "mic unavailable", "mic busy" -> tr(R.string.service_mic_busy)
            "too long" -> tr(R.string.service_too_long)
            "too short" -> tr(R.string.service_too_short)
            else -> tr(if (_state.value.imported || e is IllegalArgumentException || e is java.io.IOException) R.string.service_unreadable else R.string.service_start_failed)
        }
        client?.cancel(); client = null
        publish { LiveState(error = message) }
    }

    fun merge(from: String, into: String) = client?.merge(from, into)
    fun rename(speaker: String, name: String) = publish { it.copy(names = it.names + (speaker to name.trim().take(20))) }
    @Volatile private var recordingFile: java.io.File? = null
    /**
     * 录音文件比发给服务的音频多出的开头秒数。连上服务（ready）之前只缓存最近 2 秒，更早的帧不发；
     * 服务给的时间从它收到的第一帧算起，加上这个数才对得上录音文件。
     */
    @Volatile private var audioOffset = 0.0
    private fun saved(l: ai.fourhz.meeting.stream.Line, offset: Double = audioOffset) =
        SavedLine(l.speakerId.orEmpty(), l.start + offset, l.end + offset, l.text)
    fun registrationSamples(speaker: String): List<ByteArray> {
        val file = recordingFile ?: return emptyList()
        val lines = snapshot().lines.filter { !it.failed && !it.partial && !it.preliminary }.map { saved(it) }
        return VoiceSample.meeting(file, lines, speaker, maxSeconds = 18)?.let(VoiceSample::split).orEmpty()
    }

    private fun publish(update: (LiveState) -> LiveState) = synchronized(this) { _state.value = update(_state.value) }
    private fun snapshot() = synchronized(reducer) { reducer.snapshot() }

    /** 在后台线程里跑完整场会议。[openSource] 在这里打开（导入的文件在这一步解码）。 */
    /** 保存好、等界面跳转的那一场（先启动总结再通知界面，详情页一打开就能看到「生成中」）。 */
    private var saved: LiveState? = null
    fun publishSaved() { saved?.let { s -> saved = null; publish { s } } }

    /** 返回保存好的会议 id；调用方处理完（如启动总结）后调 [publishSaved] 让界面跳到详情。 */
    /** [startedAt]：会议实际开始的时刻（背贴录音取回后导入时是背贴开始录音的时刻），默认现在。 */
    fun run(settings: Settings, store: MeetingStore, imported: Boolean, title: String, summaryPlan: String?, startedAt: Long? = null, previous: Meeting? = null, openSource: () -> AudioSource): String {
        skipWait = false
        audioOffset = 0.0
        reducer = MeetingReducer(settings.readySeconds, realtime = settings.realtime)
        val id = UUID.randomUUID().toString()
        val createdAt = startedAt ?: System.currentTimeMillis()
        val fileTask = imported && settings.realtime && settings.configured
        if (fileTask) publish { LiveState(Phase.LIVE, id, true, title, summaryPlan = summaryPlan, importStage = ImportStage.PREPARING) }
        preparing = true
        val source = try { openSource() } finally { preparing = false }
        val selected = if (settings.supportsVoices && settings.configured) settings.voiceSelection else emptyMap()
        publish { LiveState(Phase.LIVE, id, imported, title, 0.0, source.totalSeconds, if (settings.configured) Transcribing.CONNECTING else Transcribing.AUDIO_ONLY, summaryPlan = summaryPlan,
            importStage = if (fileTask) ImportStage.PREPARING else null) }
        (source as? ai.fourhz.meeting.audio.MicSource)?.let { m ->
            mic = m
            m.watch { label, notice -> publish { if (it.phase != Phase.LIVE) it else it.copy(input = label, inputNotice = notice ?: it.inputNotice) } }
        }

        val failure = java.util.concurrent.atomic.AtomicReference<StreamFailure?>(null)
        val audioAllowed = java.util.concurrent.atomic.AtomicBoolean(false)
        val matcher = if (selected.isEmpty()) null else VoiceMatcher(Voiceprints(settings), selected) { speaker, name, failed ->
            publish { current ->
                if (current.meetingId != id) current
                else if (failed) current.copy(voiceError = true)
                else if (name != null) current.copy(matchedNames = current.matchedNames + (speaker to name))
                else current
            }
        }
        if (fileTask) {
            return importFile(source, settings, store, matcher, id, title, createdAt, previous)
        }
        val stream = if (!settings.configured) null else StreamClient(settings.streamUrl, settings.apiKey,
            onEvent = { text ->
                val event = JSONObject(text)
                val changed = synchronized(reducer) { reducer.receive(event) }
                if (matcher != null && event.optString("type") == "enrollment") {
                    val speaker = event.optString("speaker_id")
                    if (speaker.isNotBlank()) matcher.offer(speaker, event.optString("wav_b64"))
                }
                if (!audioAllowed.get() && event.optString("type") == "ready") {
                    // 热词要在第一帧音频之前发（实时协议已放在开场帧里）。
                    if (!StreamEndpoint.realtime(settings.streamUrl)) settings.hotwords.takeIf { it.isNotEmpty() }?.let { client?.sendHotwords(it) }
                    snapshot().readySeconds.let { settings.readySeconds = it }
                    audioAllowed.set(true)
                    publish { it.copy(transcribing = Transcribing.ON) }
                }
                if (changed) {
                    val current = snapshot()
                    publish { it.copy(snapshot = current, transcribing = if (current.gatewayClosed) Transcribing.SERVICE_DOWN else it.transcribing) }
                }
            },
            onFailure = { f -> failure.set(f); publish { it.copy(transcribing = when (f) {
                StreamFailure.UNAUTHORIZED -> Transcribing.AUTH_FAILED
                StreamFailure.UNREACHABLE -> if (audioAllowed.get()) Transcribing.SERVICE_DOWN else Transcribing.AUDIO_ONLY
                StreamFailure.CLOSED -> Transcribing.SERVICE_DOWN
            }) } },
            hotwords = settings.hotwords,
            resumable = true,
            onLink = { lost -> publish {
                if (it.transcribing != Transcribing.ON && it.transcribing != Transcribing.RECONNECTING) it
                else it.copy(transcribing = if (lost) Transcribing.RECONNECTING else Transcribing.ON)
            } },
            onClosed = {
                if (!snapshot().done) {
                    failure.set(StreamFailure.CLOSED)
                    publish { it.copy(transcribing = Transcribing.SERVICE_DOWN) }
                }
            },
        )
        client = stream
        stream?.connect()

        val dir = store.dir(id).apply { mkdirs() }
        val frame = ByteArray(FRAME_BYTES)
        val pending = ArrayDeque<ByteArray>() // ready 之前只留最近 2 秒，丢掉的计入 audioOffset
        audioOffset = 0.0
        var frames = 0L
        val started = System.nanoTime()
        var paused = 0L
        var sourceEnded = false
        recordingFile = store.pcm(id)
        FileOutputStream(store.pcm(id)).use { pcm ->
            while (!stopRequested) {
                val n = source.read(frame)
                if (n <= 0) { sourceEnded = true; break }
                pcm.write(frame, 0, n); pcm.flush()
                frames++
                if (stream != null) {
                    val copy = frame.copyOf(n)
                    if (audioAllowed.get()) {
                        while (pending.isNotEmpty()) stream.sendAudio(pending.removeFirst())
                        stream.sendAudio(copy)
                        if (stream.stalled && _state.value.transcribing != Transcribing.PAUSED_NETWORK) publish { it.copy(transcribing = Transcribing.PAUSED_NETWORK) }
                    } else {
                        // 丢最旧的而不是最新的：发出去的音频保持连续，和录音文件只差一个固定的开头
                        if (pending.size >= 20) { pending.removeFirst(); audioOffset += 0.1 }
                        pending.addLast(copy)
                    }
                }
                if (frames % 2 == 0L) publish { it.copy(elapsed = frames * 0.1) }
                // 导入的文件按原速推：服务端按实时处理。麦克风本身就是实时的。
                if (source.totalSeconds != null) {
                    // 断线重连期间先不读文件，接回后从这里接着推（不把整段文件攒在内存里）
                    if (stream?.reconnecting == true) {
                        while (stream.reconnecting && !stopRequested) Thread.sleep(200)
                        paused = System.nanoTime() - (started + frames * 100_000_000L)
                    }
                    val due = started + paused.coerceAtLeast(0) + frames * 100_000_000L
                    val wait = due - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                }
            }
        }
        mic = null
        recordingFile = null
        source.close()
        publish { it.copy(phase = Phase.FINISHING, elapsed = frames * 0.1) }
        val duration = store.finishAudio(id)

        // 收尾：发 stop，等 profiles 和 done，最多 180 秒；15 秒后允许「不等了」。
        var waited = false
        if (stream != null && audioAllowed.get() && failure.get() == null && !snapshot().gatewayClosed && !stream.stalled) {
            stream.stop()
            val begin = System.currentTimeMillis()
            while (!snapshot().done && failure.get() == null && !skipWait && System.currentTimeMillis() - begin < 180_000) {
                if (System.currentTimeMillis() - begin > 15_000) publish { if (it.canSkipWait) it else it.copy(canSkipWait = true) }
                Thread.sleep(200)
            }
            waited = snapshot().done
        }
        stream?.cancel(); client = null

        val snap = synchronized(reducer) { reducer.snapshot(forSave = true) }
        val (status, reason) = when {
            !audioAllowed.get() -> MeetingStatus.AUDIO_ONLY to IncompleteReason.NOT_CONNECTED
            stream?.stalled == true -> MeetingStatus.INCOMPLETE to IncompleteReason.NETWORK
            snap.gatewayClosed || failure.get() != null -> MeetingStatus.INCOMPLETE to IncompleteReason.SERVICE
            imported && !sourceEnded -> MeetingStatus.INCOMPLETE to IncompleteReason.STOPPED_IMPORT
            !waited -> MeetingStatus.INCOMPLETE to IncompleteReason.NOT_WAITED
            else -> MeetingStatus.COMPLETE to null
        }
        return save(store, id, title, createdAt, duration, imported, matcher, snap, status, reason)
    }

    private fun importFile(
        source: AudioSource, settings: Settings, store: MeetingStore, matcher: VoiceMatcher?,
        id: String, title: String, createdAt: Long, previous: Meeting?,
    ): String {
        val dir = store.dir(id)
        try {
            require((source.totalSeconds ?: 0.0) <= 10800) { "too long" }
            dir.mkdirs()
            store.pcm(id).outputStream().buffered().use { output ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = source.read(buffer)
                    if (count <= 0) break
                    output.write(buffer, 0, count)
                }
            }
        } finally {
            source.close()
        }
        val duration = store.finishAudio(id)
        val wav = store.audio(id)
        val compressed = java.io.File(dir, "upload.m4a")
        val task = PrerecordedClient(settings.streamUrl, settings.apiKey, { stopRequested }, { stage ->
            publish { it.copy(importStage = stage) }
        })
        // 在提交前先保存可回听的完整录音，网络异常或进程中断也能重新转写。
        store.save(Meeting(id, title.ifBlank { MeetingStore.defaultTitle(createdAt) }, createdAt, duration,
            MeetingStatus.INCOMPLETE, IncompleteReason.INTERRUPTED, true, emptyList(), emptyList()))
        val reason = try {
            val upload = if (wav.length() <= PrerecordedClient.MAX_BYTES) wav else {
                compressImport(wav, compressed) { stopRequested }
                compressed
            }
            fileClient = task
            val result = task.transcribe(upload, id)
            if (result == null) IncompleteReason.STOPPED_IMPORT else {
                reducer = prerecordedResult(result)
                reducer.enrollments.values.forEach { matcher?.offer(it.speakerId, it.audioBase64) }
                null
            }
        } catch (e: java.io.IOException) {
            if (stopRequested) IncompleteReason.CANCEL_PENDING else IncompleteReason.NETWORK
        } catch (e: Exception) {
            if (stopRequested) IncompleteReason.CANCEL_PENDING else IncompleteReason.SERVICE
        } finally {
            fileClient = null
            compressed.delete()
        }
        val raw = reducer.snapshot(forSave = true)
        val snap = if (reason == null) raw.copy(lines = reviewImport(raw.lines, previous?.lines.orEmpty())) else raw
        publish { it.copy(phase = Phase.FINISHING, snapshot = snap, elapsed = duration, importStage = null) }
        val status = if (reason == null) MeetingStatus.COMPLETE else MeetingStatus.INCOMPLETE
        return save(store, id, title, createdAt, duration, true, matcher, snap, status, reason)
    }

    private fun save(
        store: MeetingStore, id: String, title: String, createdAt: Long, duration: Double, imported: Boolean,
        matcher: VoiceMatcher?, snap: MeetingSnapshot, status: MeetingStatus, reason: IncompleteReason?,
    ): String {
        val dir = store.dir(id)
        matcher?.finish(store.audio(id), snap, skipWait, audioOffset)
        val names = _state.value.matchedNames + _state.value.names
        val speakers = snap.speakers.map { SavedSpeaker(it.id, it.label, names[it.id]?.takeIf { n -> n.isNotBlank() } ?: it.displayName()) }
        // 保存所有已出字的行（包括还没定稿的）；没认出是谁的话记在「未确认说话人」（空编号）名下，一个字都不丢。
        val lines = snap.lines.filter { it.text.isNotBlank() && !it.failed }.map { saved(it) }
        val meeting = Meeting(id, title.ifBlank { MeetingStore.defaultTitle(createdAt) }, createdAt, duration, status, reason, imported, speakers, lines)
        store.save(meeting)
        // 服务端给的注册音频和 profiles 原样存一份：会后注册声纹时录音里切不出样本就用它兜底（MeetingStore.enrollments）。
        synchronized(reducer) {
            val raw = JSONObject().put("profiles", reducer.profiles)
                .put("enrollments", JSONObject(reducer.enrollments.mapValues { JSONObject().put("version", it.value.version).put("speech", it.value.speech).put("audio", it.value.audioBase64) }))
            java.io.File(dir, "speakers.json").writeText(raw.toString())
        }
        saved = LiveState(savedId = id)
        return id
    }
}
