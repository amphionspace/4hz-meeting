package ai.fourhz.meeting.stream

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 连接失败的原因，界面按它给出可操作的中文提示。 */
enum class StreamFailure { UNAUTHORIZED, UNREACHABLE, CLOSED }

/**
 * 多人会议转写服务的 WebSocket 连接（协议见服务端 /v1/docs）。
 * 音频：16 kHz、单声道、s16le，每 100 ms 一帧，按真实时间推；积压超过约 2 秒就不再推（[stalled]），只保存本地录音。
 */
class StreamClient(
    private val url: String,
    private val key: String,
    private val onEvent: (String) -> Unit,
    private val onFailure: (StreamFailure) -> Unit,
    private val onClosed: () -> Unit,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private var socket: WebSocket? = null
    @Volatile var ready = false
        private set
    @Volatile var stalled = false
        private set
    @Volatile private var finished = false

    fun connect() {
        val target = if ("sample_rate=" in url) url else url + (if ("?" in url) "&" else "?") + "sample_rate=16000"
        val request = Request.Builder().url(target).header("Authorization", "Bearer $key").build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!ready && text.contains("\"ready\"")) ready = true
                onEvent(text)
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                android.util.Log.w("MeetingStream", "connection failed: http=${response?.code} ${t.javaClass.simpleName}: ${t.message}")
                if (finished) return
                finished = true
                onFailure(if (response?.code == 401 || response?.code == 403) StreamFailure.UNAUTHORIZED else if (ready) StreamFailure.CLOSED else StreamFailure.UNREACHABLE)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (finished) return
                finished = true
                onClosed()
            }
        })
    }

    // 发送队列记账：OkHttp 按顺序发，queueSize 是还没写出去的字节（文字帧和音频帧都算）。
    // 记下每帧在队列里的结束位置，就能算出其中还有多少是音频，「积压」只看音频，不被大的已知的人消息误判。
    private var enqueued = 0L
    private val frames = ArrayDeque<Pair<Long, Int>>() // (结束位置, 音频字节数；文字帧为 0)

    @Synchronized private fun backlog(): Pair<Long, Long> {
        val ws = socket ?: return 0L to 0L
        val written = enqueued - ws.queueSize()
        while (frames.isNotEmpty() && frames.first().first <= written) frames.removeFirst()
        val audio = frames.sumOf { it.second.toLong() }
        return audio to (ws.queueSize() - audio)
    }
    /** 还没发出去的音频字节。 */
    fun audioBacklog(): Long = backlog().first
    /** 还没发出去的文字帧字节（如已知的人）。 */
    fun textBacklog(): Long = backlog().second

    @Synchronized private fun sendJson(json: JSONObject) {
        val text = json.toString()
        if (socket?.send(text) == true) { enqueued += text.toByteArray().size; frames.addLast(enqueued to 0) }
    }

    /** 大模型设置：必须在第一帧音频之前发。 */
    fun sendLlm(baseUrl: String, model: String, apiKey: String) =
        sendJson(JSONObject().put("type", "llm").put("base_url", baseUrl).apply { if (model.isNotBlank()) put("model", model) }.put("api_key", apiKey).put("extra_body", JSONObject()))

    /** 已知的人（一条消息里的若干位）。服务端支持分几条、开会中也可以发（ready.known_batches）。 */
    fun sendKnown(speakers: JSONArray) { if (speakers.length() > 0) sendJson(JSONObject().put("type", "known_speakers").put("speakers", speakers)) }

    fun sendHotwords(words: List<String>) = sendJson(JSONObject().put("type", "hotwords").put("hotwords", JSONArray(words.take(30))))

    fun confirmKnown(speaker: String, known: String, yes: Boolean) =
        sendJson(JSONObject().put("type", if (yes) "confirm_known" else "reject_known").put("speaker", speaker).put("known", known))

    fun merge(from: String, into: String) = sendJson(JSONObject().put("type", "merge_speakers").put("from_speaker", from).put("into_speaker", into))

    /** 推一帧音频。音频积压超过约 2 秒（64 KB）就停推：服务端要求按实时速度，不能攒着一次猛推。 */
    @Synchronized fun sendAudio(pcm: ByteArray, length: Int = pcm.size) {
        val ws = socket ?: return
        if (stalled || finished) return
        if (audioBacklog() > 64_000) { stalled = true; return }
        if (ws.send(pcm.toByteString(0, length))) { enqueued += length; frames.addLast(enqueued to length) }
    }

    fun stop() = sendJson(JSONObject().put("type", "stop"))

    fun cancel() {
        finished = true
        socket?.cancel()
        client.dispatcher.executorService.shutdown()
    }
}
