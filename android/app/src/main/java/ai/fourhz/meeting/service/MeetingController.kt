package ai.fourhz.meeting.service

import ai.fourhz.meeting.audio.AudioSource
import ai.fourhz.meeting.audio.VoiceSample
import ai.fourhz.meeting.audio.FRAME_BYTES
import ai.fourhz.meeting.data.IncompleteReason
import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.MeetingStatus
import ai.fourhz.meeting.data.MeetingStore
import ai.fourhz.meeting.data.People
import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.data.SavedSpeaker
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.data.Voiceprints
import ai.fourhz.meeting.stream.MeetingReducer
import ai.fourhz.meeting.stream.MeetingSnapshot
import ai.fourhz.meeting.stream.StreamClient
import ai.fourhz.meeting.stream.StreamFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.FileOutputStream
import java.util.UUID

enum class Phase { IDLE, LIVE, FINISHING }

/** 转写这一路的状态，状态条按它显示文字（不只靠颜色）。 */
enum class Transcribing { CONNECTING, ON, PAUSED_NETWORK, SERVICE_DOWN, AUTH_FAILED, AUDIO_ONLY }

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
    /** 开会时带上的已知的人：人物 id → 名字（疑似确认时显示）。 */
    val knownNames: Map<String, String> = emptyMap(),
    /** 刚保存的这场记住/更新了几位，详情页提示一次。 */
    val remembered: Int = 0,
    /** 实际在用的收音设备（麦克风会议才有）。 */
    val input: String? = null,
    /** 收音设备变化要告诉用户的话（断开、切回），常驻到用户关掉。 */
    val inputNotice: String? = null,
    /** 这场结束后要生成的总结（模板名），导入进度页的步骤用；null 表示不总结。 */
    val summaryPlan: String? = null,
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

    fun requestStop() { stopRequested = true }
    fun skipWaiting() { skipWait = true }
    fun consumeSaved() { _state.value = _state.value.copy(savedId = null) }
    fun clearError() { _state.value = _state.value.copy(error = null) }
    fun clearInputNotice() = publish { it.copy(inputNotice = null) }
    /** 开会中换收音设备。 */
    fun selectInput(key: String) { mic?.select(key) }

    /** 开始前就失败了（还没有录音文件）。 */
    fun failed(e: Exception) {
        val message = when (e.message) {
            "mic unavailable", "mic busy" -> "麦克风正被其他应用使用，关掉它再试一次"
            "too long" -> "录音超过 4 小时，请先剪短再导入"
            "too short" -> "录音太短（不到 1 秒），换一个文件试试"
            else -> if (_state.value.imported || e is IllegalArgumentException || e is java.io.IOException) "这个文件读不出来，换一个试试" else "没能开始录音，请再试一次"
        }
        client?.cancel(); client = null
        publish { LiveState(error = message) }
    }

    fun confirmKnown(speaker: String, known: String, yes: Boolean) = client?.confirmKnown(speaker, known, yes)
    fun merge(from: String, into: String) = client?.merge(from, into)
    fun rename(speaker: String, name: String) = publish { it.copy(names = it.names + (speaker to name.trim().take(20))) }
    @Volatile private var recordingFile: java.io.File? = null
    fun registrationSamples(speaker: String): List<ByteArray> {
        val file = recordingFile ?: return emptyList()
        val lines = snapshot().lines.filter { !it.failed && !it.partial && !it.preliminary }
            .map { SavedLine(it.speakerId.orEmpty(), it.start, it.end, it.text) }
        return VoiceSample.meeting(file, lines, speaker, maxSeconds = 18)?.let(VoiceSample::split).orEmpty()
    }

    private fun publish(update: (LiveState) -> LiveState) = synchronized(this) { _state.value = update(_state.value) }
    private fun snapshot() = synchronized(reducer) { reducer.snapshot() }

    /** 在后台线程里跑完整场会议。[openSource] 在这里打开（导入的文件在这一步解码）。 */
    /** 保存好、等界面跳转的那一场（先启动总结再通知界面，详情页一打开就能看到「生成中」）。 */
    private var saved: LiveState? = null
    fun publishSaved() { saved?.let { s -> saved = null; publish { s } } }

    /** 返回保存好的会议 id；调用方处理完（如启动总结）后调 [publishSaved] 让界面跳到详情。 */
    fun run(settings: Settings, store: MeetingStore, people: People, imported: Boolean, title: String, summaryPlan: String?, openSource: () -> AudioSource): String {
        stopRequested = false; skipWait = false
        reducer = MeetingReducer(settings.readySeconds)
        val id = UUID.randomUUID().toString()
        val createdAt = System.currentTimeMillis()
        val source = openSource()
        // 人物识别关着时不带记住的人的声音，也不会认出谁
        val selected = if (settings.supportsVoices && settings.configured) settings.voiceSelection else emptyMap()
        settings.voiceSelection = emptyMap()
        val peopleOn = settings.peopleReady && selected.isEmpty()
        val known = if (peopleOn) people.knownSpeakers(settings.readySeconds) else org.json.JSONArray()
        val knownNames = (0 until known.length()).associate { known.getJSONObject(it).getString("id") to known.getJSONObject(it).getString("name") }
        if (settings.realtime) reducer.solutionNames = knownNames
        publish { LiveState(Phase.LIVE, id, imported, title, 0.0, source.totalSeconds, if (settings.configured) Transcribing.CONNECTING else Transcribing.AUDIO_ONLY, knownNames = knownNames, summaryPlan = summaryPlan) }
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
        val stream = if (!settings.configured) null else StreamClient(settings.streamUrl, settings.apiKey,
            onEvent = { text ->
                val event = JSONObject(text)
                val changed = synchronized(reducer) { reducer.receive(event) }
                if (matcher != null && event.optString("type") == "enrollment") {
                    val speaker = event.optString("speaker_id")
                    if (speaker.isNotBlank()) matcher.offer(speaker, event.optString("wav_b64"))
                }
                if (!audioAllowed.get() && event.optString("type") == "ready") {
                    // 大模型、已知的人、热词都要在第一帧音频之前发。
                    if (settings.llmReady) settings.namingModel?.let { m -> client?.sendLlm(m.baseUrl, m.model, m.key) }
                    settings.hotwords.takeIf { it.isNotEmpty() }?.let { client?.sendHotwords(it) }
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
        val pending = ArrayDeque<ByteArray>() // ready 之前最多缓存 2 秒
        var frames = 0L
        val started = System.nanoTime()
        var sourceEnded = false
        var knownSent = 0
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
                        // 已知的人一位一条，在音频帧之间、前一条发完后再发，不挡住实时音频
                        if (knownSent < known.length() && stream.textBacklog() == 0L) stream.sendKnown(org.json.JSONArray().put(known.getJSONObject(knownSent++)))
                        if (stream.stalled) publish { it.copy(transcribing = Transcribing.PAUSED_NETWORK) }
                    } else if (pending.size < 20) pending.addLast(copy)
                }
                if (frames % 2 == 0L) publish { it.copy(elapsed = frames * 0.1) }
                // 导入的文件按原速推：服务端按实时处理。麦克风本身就是实时的。
                if (source.totalSeconds != null) {
                    val due = started + frames * 100_000_000L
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
        matcher?.finish(store.audio(id), snap, skipWait)
        val names = _state.value.matchedNames + _state.value.names
        val speakers = snap.speakers.map { SavedSpeaker(it.id, it.label, names[it.id]?.takeIf { n -> n.isNotBlank() } ?: it.displayName()) }
        // 保存所有已出字的行（包括还没定稿的）；没认出是谁的话记在「未确认说话人」（空编号）名下，一个字都不丢。
        val lines = snap.lines.filter { it.text.isNotBlank() && !it.failed }.map { SavedLine(it.speakerId ?: "", it.start, it.end, it.text) }
        val (status, reason) = when {
            !audioAllowed.get() -> MeetingStatus.AUDIO_ONLY to IncompleteReason.NOT_CONNECTED
            stream?.stalled == true -> MeetingStatus.INCOMPLETE to IncompleteReason.NETWORK
            snap.gatewayClosed || failure.get() != null -> MeetingStatus.INCOMPLETE to IncompleteReason.SERVICE
            imported && !sourceEnded -> MeetingStatus.INCOMPLETE to IncompleteReason.STOPPED_IMPORT
            !waited -> MeetingStatus.INCOMPLETE to IncompleteReason.NOT_WAITED
            else -> MeetingStatus.COMPLETE to null
        }
        val meeting = Meeting(id, title.ifBlank { MeetingStore.defaultTitle(createdAt) }, createdAt, duration, status, reason, imported, speakers, lines)
        store.save(meeting)
        // 会后要写人物记忆的原始资料（注册音频、记忆、profiles）先原样存一份，P3 的「核对说话人」用。
        synchronized(reducer) {
            val raw = JSONObject().put("profiles", reducer.profiles)
                .put("memories", JSONObject(reducer.memories as Map<*, *>))
                .put("enrollments", JSONObject(reducer.enrollments.mapValues { JSONObject().put("version", it.value.version).put("speech", it.value.speech).put("audio", it.value.audioBase64) }))
            java.io.File(dir, "speakers.json").writeText(raw.toString())
        }
        // 人物记忆：有名字的说话人记住（或更新认出的那位），下次开会直接认出。人物识别关着时不记。
        val linked = if (!peopleOn) emptyMap() else try {
            val named = snap.speakers.mapNotNull { s -> (names[s.id]?.takeIf { it.isNotBlank() } ?: s.name)?.let { s.id to it } }.toMap()
            val knownIds = snap.speakers.mapNotNull { s -> s.knownId?.let { s.id to it } }.toMap()
            val audio = synchronized(reducer) { reducer.enrollments.filterValues { !it.version.startsWith("known-") }.mapValues { it.value.audioBase64 to it.value.speech } }
            people.remember(named, knownIds, audio)
        } catch (e: Exception) { emptyMap() }
        if (linked.isNotEmpty()) store.save(meeting.copy(personIds = linked))
        saved = LiveState(savedId = id, remembered = linked.size)
        return id
    }
}
