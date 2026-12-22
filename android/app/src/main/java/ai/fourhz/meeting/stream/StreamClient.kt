package ai.fourhz.meeting.stream

import ai.fourhz.meeting.data.StreamEndpoint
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
 * 多人会议转写服务的 WebSocket 连接（协议见服务端 /v1/docs）。
 * 音频：16 kHz、单声道、s16le，每 100 ms 一帧，按真实时间推；积压超过约 2 秒就不再推（[stalled]），只保存本地录音。
 */
class StreamClient(
    private val url: String,
    private val key: String,
    private val onEvent: (String) -> Unit,
    private val onFailure: (StreamFailure) -> Unit,
    private val onClosed: () -> Unit,
    private val hotwords: List<String> = emptyList(),
) {
    private val realtime = StreamEndpoint.realtime(url)
    @Volatile private var commands = !realtime
    @Volatile private var hotwordFrames = !realtime
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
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
        val target = if (realtime || "sample_rate=" in url) url else url + (if ("?" in url) "&" else "?") + "sample_rate=16000"
        val request = Request.Builder().url(target).apply {
            if (!realtime) header("Authorization", "Bearer $key")
        }.build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (realtime) webSocket.send(startFrame(url, key, hotwords).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (finished) return
                val event = runCatching { JSONObject(text) }.getOrNull()
                when (event?.optString("type")) {
                    "ready" -> {
                        val options = event.optJSONObject("options")
                        commands = !realtime || options?.optBoolean("known_speakers") == true
                        hotwordFrames = !realtime || options?.optBoolean("hotwords") == true
                        ready = true
                    }
                    "error", "cancelled", null -> if (realtime || !ready) {
                        finished = true
                        val failure = when (event?.optInt("code")) {
                            401, 403 -> StreamFailure.UNAUTHORIZED
                            else -> if (ready) StreamFailure.CLOSED else StreamFailure.UNREACHABLE
                        }
                        onFailure(failure)
                        webSocket.close(1000, null)
                        return
                    }
                }
                if (event != null) onEvent(text)
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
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
    // 记下每帧在队列里的结束位置，就能算出其中还有多少是音频，「积压」只看音频，不被文字帧误判。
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

    @Synchronized private fun sendJson(json: JSONObject) {
        if (realtime) when (json.optString("type")) {
            "hotwords" -> if (!hotwordFrames) return
            "merge_speakers" -> if (!commands) return
        }
        val text = json.toString()
        if (socket?.send(text) == true) { enqueued += text.toByteArray().size; frames.addLast(enqueued to 0) }
    }

    fun sendHotwords(words: List<String>) = sendJson(JSONObject().put("type", "hotwords").put("hotwords", JSONArray(words.take(30))))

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
