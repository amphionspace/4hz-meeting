package ai.fourhz.meeting.stream

import ai.fourhz.meeting.data.StreamEndpoint
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * 实时协议的第一帧。known_speakers 打开的是服务端的说话人指令（会中合并要用），本机不再发已知的人。
 * 热词放在 start 里；会中改热词只在 ready.options.hotwords 为真时发热词帧（旧服务会把它当非法控制帧并结束会话）。
 */
internal fun startFrame(url: String, key: String, hotwords: List<String>): JSONObject {
    val start = JSONObject().put("type", "start").put("api_key", key)
        .put("sample_rate", 16000).put("latency", "low").put("long_session", true)
        .put("continue_on_target_error", true).put("known_speakers", true)
    if (hotwords.isNotEmpty()) start.put("hotwords", JSONArray(hotwords.take(30)))
    return start
}

/** 连接失败的原因，界面按它给出可操作的中文提示。 */
enum class StreamFailure { UNAUTHORIZED, UNREACHABLE, CLOSED }

/**
 * 多人会议转写服务的 WebSocket 连接（协议见服务端 API 文档）。
 * 音频：16 kHz、单声道、s16le，调用方每 100 ms 给一帧，按真实时间推。
 *
 * [resumable] 为真且是实时协议时用 v2：音频带 seq、按 200 ms 一帧发，服务端确认前留在本机（[ResumeLedger]）；
 * 网络断了就在续接窗口内退避重连，回到同一场会话（说话人编号不变），补发没确认的音频，回放的事件按 event_seq 跳过。
 * 服务端不认 v2 时退回旧协议。其他情况（测试连接、旧服务）用旧协议：积压超过约 2 秒就不再推（[stalled]），只保存本地录音。
 */
class StreamClient(
    private val url: String,
    private val key: String,
    private val onEvent: (String) -> Unit,
    private val onFailure: (StreamFailure) -> Unit,
    private val onClosed: () -> Unit,
    private val hotwords: List<String> = emptyList(),
    resumable: Boolean = false,
    /** 断线开始重连时为 true，接回原会话后为 false。 */
    private val onLink: (Boolean) -> Unit = {},
) {
    private val realtime = StreamEndpoint.realtime(url)
    @Volatile private var commands = !realtime
    @Volatile private var hotwordFrames = !realtime
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()
    private val lock = java.lang.Object()
    private var socket: WebSocket? = null
    @Volatile var ready = false
        private set
    /** 转写跟不上了（旧协议积压，或 v2 断线太久、缓存满了）：之后的音频只保存在本机。 */
    @Volatile var stalled = false
        private set
    /** 正在重连（v2）。 */
    @Volatile var reconnecting = false
        private set
    @Volatile private var finished = false

    // v2 状态，都在 lock 里改
    private var v2 = realtime && resumable
    private var triedV2 = v2
    private val ledger = ResumeLedger()
    private var sessionId: String? = null
    private var token: String? = null // 只在内存里，不写日志
    private var gen = 0
    private var live = false
    private var lostAt = 0L
    private var dialing = false
    private var attempt = 0
    private var nextDial = 0L
    private var sent = 0L
    private var nextSendAt = 0L
    private var stopping = false
    private var stopSent = false
    private var done = false
    private val chunk = ByteArray(V2_FRAME)
    private var fill = 0
    private var pump: Thread? = null

    fun connect() { synchronized(lock) { open(resume = false) } }

    private fun open(resume: Boolean) {
        val target = if (realtime || "sample_rate=" in url) url else url + (if ("?" in url) "&" else "?") + "sample_rate=16000"
        val request = Request.Builder().url(target).apply {
            if (!realtime) header("Authorization", "Bearer $key")
        }.build()
        val mine = ++gen
        live = false
        socket = client.newWebSocket(request, Listener(mine, resume))
    }

    private fun now() = System.nanoTime() / 1_000_000

    private inner class Listener(private val mine: Int, private val resume: Boolean) : WebSocketListener() {
        private fun current() = mine == gen && !finished

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!realtime) return
            val frame = synchronized(lock) {
                if (!current()) return
                if (resume) JSONObject().put("type", "resume").put("protocol_version", 2).put("api_key", key)
                    .put("session_id", sessionId).put("resume_token", token).put("last_event_seq", ledger.lastEvent)
                else startFrame(url, key, hotwords).apply { if (v2) put("protocol_version", 2) }
            }
            webSocket.send(frame.toString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val event = runCatching { JSONObject(text) }.getOrNull()
            val type = event?.optString("type")
            var link: Boolean? = null
            var failed: StreamFailure? = null
            synchronized(lock) {
                if (!current()) return
                when (type) {
                    "audio_ack" -> { ledger.ack(event.optLong("audio_seq")); lock.notifyAll(); return }
                    "resumed" -> {
                        ledger.ack(event.optLong("audio_ack_seq"))
                        sent = ledger.acked; live = true; lostAt = 0; dialing = false; attempt = 0; stopSent = false
                        reconnecting = false; link = false
                        Log.i(TAG, "resumed at audio ${ledger.acked}/${ledger.lastSeq}")
                        lock.notifyAll()
                    }
                }
                if (link == null) {
                    if (event != null && event.has("event_seq") && !ledger.accept(event.optLong("event_seq"))) return
                    when (type) {
                        "ready" -> {
                            val options = event.optJSONObject("options")
                            commands = !realtime || options?.optBoolean("known_speakers") == true
                            hotwordFrames = !realtime || options?.optBoolean("hotwords") == true
                            if (v2) {
                                token = event.optString("resume_token").takeIf { it.isNotBlank() }
                                sessionId = event.optString("session_id").takeIf { it.isNotBlank() }
                                if (token == null || sessionId == null) v2 = false // 服务端没给续接凭据：按旧协议发
                                else startPump()
                            }
                            live = true
                            ready = true
                        }
                        "done" -> done = true
                        "error", "cancelled", null -> if (realtime || !ready) {
                            // 服务端不认 v2 的开场：换旧协议重开一次
                            if (v2 && triedV2 && !ready && !resume && event?.optInt("code") == 400) {
                                v2 = false; triedV2 = false
                                webSocket.close(1000, null)
                                open(resume = false)
                                return
                            }
                            finished = true
                            lock.notifyAll()
                            Log.w(TAG, "service ended the session: ${event?.optString("type")} ${event?.optInt("code")} ${event?.optString("error_code")}")
                            failed = when (event?.optInt("code")) {
                                401, 403 -> StreamFailure.UNAUTHORIZED
                                else -> if (ready) StreamFailure.CLOSED else StreamFailure.UNREACHABLE
                            }
                        }
                    }
                }
            }
            failed?.let { onFailure(it); webSocket.close(1000, null); return }
            link?.let(onLink)
            if (event != null && link == null) onEvent(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            lost(if (response?.code == 401 || response?.code == 403) StreamFailure.UNAUTHORIZED else null, clean = false)

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(null, clean = true)

        /** 连接断了：v2 会话还在续接窗口里就重连，否则按原来的方式结束。 */
        private fun lost(auth: StreamFailure?, clean: Boolean) {
            var after: (() -> Unit)? = null
            synchronized(lock) {
                if (!current()) return
                Log.i(TAG, "connection lost (clean=$clean, done=$done, v2=$v2, ready=$ready)")
                if (auth == null && v2 && token != null && !done) {
                    live = false; dialing = false
                    if (lostAt == 0L) { lostAt = now(); attempt = 0; reconnecting = true; after = { onLink(true) } }
                    nextDial = now() + backoff(attempt++)
                    lock.notifyAll()
                } else {
                    finished = true
                    lock.notifyAll()
                    after = when {
                        auth != null -> { { onFailure(auth) } }
                        // 服务端发完 done 后可能直接断开，不算失败
                        clean || done -> onClosed
                        else -> { { onFailure(if (ready) StreamFailure.CLOSED else StreamFailure.UNREACHABLE) } }
                    }
                }
            }
            after?.invoke()
        }
    }

    // 旧协议的发送队列记账：OkHttp 按顺序发，queueSize 是还没写出去的字节（文字帧和音频帧都算）。
    // 记下每帧在队列里的结束位置，就能算出其中还有多少是音频，「积压」只看音频，不被文字帧误判。
    private var enqueued = 0L
    private val frames = ArrayDeque<Pair<Long, Int>>() // (结束位置, 音频字节数；文字帧为 0)

    private fun audioBacklog(): Long {
        val ws = socket ?: return 0L
        val written = enqueued - ws.queueSize()
        while (frames.isNotEmpty() && frames.first().first <= written) frames.removeFirst()
        return frames.sumOf { it.second.toLong() }
    }

    private fun sendJson(json: JSONObject) { synchronized(lock) {
        if (realtime) when (json.optString("type")) {
            "hotwords" -> if (!hotwordFrames) return
            "merge_speakers" -> if (!commands) return
        }
        // v2 断线期间的指令发不出去，服务端也不会收到；和旧协议断线时一样不补发
        if (v2 && !live) return
        val text = json.toString()
        if (socket?.send(text) == true) { enqueued += text.toByteArray().size; frames.addLast(enqueued to 0) }
    } }

    fun sendHotwords(words: List<String>) = sendJson(JSONObject().put("type", "hotwords").put("hotwords", JSONArray(words.take(30))))

    fun merge(from: String, into: String) = sendJson(JSONObject().put("type", "merge_speakers").put("from_speaker", from).put("into_speaker", into))

    /**
     * 推一帧音频。旧协议：音频积压超过约 2 秒（64 KB）就停推（服务端要求按实时速度，不能攒着一次猛推）。
     * v2：攒成 200 ms 一帧交给发送线程；断线时先留在本机，缓存满了才停。
     */
    fun sendAudio(pcm: ByteArray, length: Int = pcm.size) { synchronized(lock) {
        if (stalled || finished) return
        if (v2) {
            var at = 0
            while (at < length) {
                val n = minOf(length - at, V2_FRAME - fill)
                System.arraycopy(pcm, at, chunk, fill, n)
                fill += n; at += n
                if (fill == V2_FRAME) queueChunk()
            }
            return
        }
        val ws = socket ?: return
        if (audioBacklog() > 64_000) { stalled = true; return }
        if (ws.send(pcm.toByteString(0, length))) { enqueued += length; frames.addLast(enqueued to length) }
    } }

    private fun queueChunk() {
        if (fill == 0) return
        if (ledger.add(chunk.copyOf(fill)) == null) stalled = true
        fill = 0
        lock.notifyAll()
    }

    /** 音频结束。v2 等服务端确认了全部音频再发 stop（带最后的 seq），断线重连后会再发一次。 */
    fun stop() { synchronized(lock) {
        if (!v2) { sendJson(JSONObject().put("type", "stop")); return }
        queueChunk()
        stopping = true
        lock.notifyAll()
    } }

    /** 关掉连接。v2 会话还没结束时先发 cancel，让服务端马上释放名额（只断开的话会话会保留几分钟）。 */
    fun cancel() {
        val ws = synchronized(lock) {
            finished = true
            lock.notifyAll()
            socket
        }
        if (ws != null && v2 && live && !done) {
            ws.send(JSONObject().put("type", "cancel").toString())
            ws.close(1000, null)
        } else ws?.cancel()
        client.dispatcher.executorService.shutdown()
    }

    private fun startPump() {
        if (pump != null) return
        pump = Thread({ runPump() }, "meeting-stream").apply { isDaemon = true; start() }
    }

    /**
     * v2 发送线程：按 seq 顺序发没确认的音频，赶上实时之前按约 2 倍速补发；断线时在续接窗口内退避重连；
     * 音频都确认了再发 stop。
     */
    private fun runPump() { synchronized(lock) {
        while (!finished) {
            val t = now()
            if (lostAt != 0L) {
                if (t - lostAt > RESUME_WINDOW_MS) {
                    finished = true
                    reconnecting = false
                    Log.w(TAG, "resume window passed")
                    Thread { onFailure(StreamFailure.CLOSED) }.start()
                    return
                }
                if (!dialing && t >= nextDial) { dialing = true; open(resume = true); continue }
                lock.wait(maxOf(50L, minOf(nextDial - t, 1_000L)))
                continue
            }
            val ws = socket
            if (live && ws != null) {
                val next = ledger.after(sent)
                // 补发按截止时间限速：audio_ack 也会唤醒这里，不能醒了就发
                if (next != null && t < nextSendAt) { lock.wait(maxOf(1L, nextSendAt - t)); continue }
                if (next != null && ws.queueSize() < MAX_QUEUE) {
                    val frame = JSONObject().put("type", "audio").put("seq", next.first)
                        .put("pcm16_b64", Base64.getEncoder().encodeToString(next.second))
                    if (!ws.send(frame.toString())) { lock.wait(200); continue }
                    sent = next.first
                    // 还落后两帧以上就是在补发：每 100 ms 发一帧 200 ms 的音频（约 2 倍速）；赶上后来一帧发一帧
                    nextSendAt = if (ledger.lastSeq - sent > 2) now() + 100 else 0L
                    continue
                }
                if (next == null && stopping && !stopSent && ledger.allAcked) {
                    ws.send(JSONObject().put("type", "stop").put("last_audio_seq", ledger.lastSeq).toString())
                    stopSent = true
                }
                if (next != null) { lock.wait(100); continue }
            }
            lock.wait(500)
        }
    } }

    private fun backoff(attempt: Int): Long {
        val base = RETRY_MS[minOf(attempt, RETRY_MS.lastIndex)]
        return base + (Math.random() * base * 0.3).toLong()
    }

    private companion object {
        const val TAG = "MeetingStream"
        const val V2_FRAME = 6_400 // 200 ms，服务端建议的帧长
        const val MAX_QUEUE = 256_000L
        const val RESUME_WINDOW_MS = 290_000L // 服务端从断开起保留 300 秒，留一点余量
        val RETRY_MS = longArrayOf(1_000, 2_000, 3_000, 5_000, 8_000, 10_000, 15_000)
    }
}
