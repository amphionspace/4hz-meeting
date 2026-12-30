package ai.fourhz.meeting.stream

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class ImportStage { PREPARING, UPLOADING, PROCESSING, CANCELLING }

/** 同一份录音只提交一次，轮询和取消都使用原服务地址及凭据。 */
internal class PrerecordedClient(
    streamUrl: String,
    private val key: String,
    private val stopped: () -> Boolean,
    private val stage: (ImportStage) -> Unit,
    private val http: OkHttpClient = client,
    private val waitMillis: Long = 2000,
) {
    @Volatile private var active: okhttp3.Call? = null

    fun interruptTransfer() {
        active?.cancel()
    }

    private val endpoint = fileEndpoint(streamUrl)
    private fun request(url: HttpUrl) = Request.Builder().url(url).header("Authorization", "Bearer $key")

    fun transcribe(file: File, id: String): JSONObject? {
        if (stopped()) return null
        require(file.length() in 1..MAX_BYTES)
        val mime = if (file.extension == "m4a") "audio/mp4" else "audio/wav"
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("audio", file.name, file.asRequestBody(mime.toMediaType())).build()
        stage(ImportStage.UPLOADING)
        val response = execute(request(endpoint).header("Idempotency-Key", id).post(body).build())
        val taskId = response.getString("task_id")
        require(taskId.isNotBlank() && taskId != "." && taskId != "..")
        val task = endpoint.newBuilder().addPathSegment(taskId).build()
        File(file.parentFile, "task.id").writeText(taskId)
        stage(ImportStage.PROCESSING)
        var state = response
        val deadline = System.nanoTime() + TimeUnit.HOURS.toNanos(4)
        while (System.nanoTime() < deadline) {
            when (state.getString("status")) {
                "succeeded" -> return state.getJSONObject("result")
                "cancelled" -> return null
                "failed", "interrupted" -> throw IOException("Transcription failed")
            }
            pause(waitMillis)
            if (stopped()) return cancel(task)
            try {
                state = execute(request(task).build())
            } catch (e: IOException) {
                if (stopped()) return cancel(task)
                throw e
            }
        }
        throw IOException("Transcription timed out")
    }

    // 撤销和最后一次查询共享短时限。未确认终态时保留 task.id 和录音，不能当作已撤销。
    private fun cancel(task: HttpUrl): JSONObject? {
        stage(ImportStage.CANCELLING)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        val cancel = task.newBuilder().addPathSegment("cancel").build()
        val post = request(cancel).post(ByteArray(0).toRequestBody()).build()
        for (req in listOf(post, request(task).build())) {
            val call = http.newCall(req)
            call.timeout().deadlineNanoTime(deadline)
            val state = call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("Cancellation unconfirmed")
                JSONObject(response.body!!.string())
            }
            when (state.getString("status")) {
                "succeeded" -> return state.getJSONObject("result")
                "cancelled" -> return null
            }
            if (req == post) Thread.sleep(minOf(waitMillis, 1000L))
        }
        throw IOException("Cancellation unconfirmed")
    }

    private fun pause(millis: Long) {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        while (!stopped()) {
            val remaining = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime())
            if (remaining <= 0) return
            Thread.sleep(minOf(remaining, 100L))
        }
    }

    private fun execute(request: Request): JSONObject {
        var delay = 1000L
        for (attempt in 0..4) {
            try {
                val call = http.newCall(request)
                active = call
                if (stopped()) throw IOException("Stopped")
                call.execute().use { response ->
                    if (response.isSuccessful) return JSONObject(response.body!!.string())
                    if (response.code !in listOf(408, 429, 500, 502, 503, 504)) {
                        throw IllegalStateException("HTTP ${response.code}")
                    }
                    delay = response.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 120)?.times(1000) ?: delay
                }
            } catch (e: IOException) {
                if (attempt == 4 || stopped()) throw e
            } finally {
                active = null
            }
            if (attempt == 4) break
            pause(delay)
            delay = (delay * 2).coerceAtMost(30000)
        }
        throw IOException("Service unavailable")
    }

    companion object {
        const val MAX_BYTES = 100L * 1024 * 1024
        private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS).build()

        fun fileEndpoint(streamUrl: String): HttpUrl {
            require(streamUrl.startsWith("wss://"))
            val url = streamUrl.replaceFirst("wss://", "https://").toHttpUrl()
            val path = url.encodedPath.trimEnd('/')
            require(path.endsWith("/v1/multi-speaker-separation/realtime"))
            return url.newBuilder().encodedPath(path.substringBeforeLast('/') + "/pre-recorded").build()
        }
    }
}

/** 离线结果按人分组，同一片段可以有多位说话人，时间从文件开头算起。 */
internal fun prerecordedResult(result: JSONObject): MeetingReducer {
    val reducer = MeetingReducer(realtime = true)
    val speakers = result.getJSONArray("speakers")
    val mergedInto = mutableMapOf<String, String>()
    val merges = result.optJSONArray("merges") ?: JSONArray()
    for (i in 0 until merges.length()) {
        val merge = merges.getJSONObject(i)
        val keep = merge.getString("keep")
        val gone = merge.optJSONArray("gone") ?: JSONArray().put(merge.getString("gone"))
        for (j in 0 until gone.length()) mergedInto[gone.getString(j)] = keep
    }
    fun canonical(id: String): String {
        var current = id
        val seen = mutableSetOf<String>()
        while (current in mergedInto && seen.add(current)) current = mergedInto.getValue(current)
        return current
    }

    data class SpeakerData(
        val id: String,
        val firstStart: Double?,
        val inputOrder: Int,
        var speech: Double,
        var ready: Boolean,
        var audio: String?,
    )

    val speakerData = linkedMapOf<String, SpeakerData>()
    val roster = JSONArray()
    val transcriptsByStart = mutableMapOf<Double, MutableList<JSONObject>>()
    for (index in 0 until speakers.length()) {
        val speaker = speakers.getJSONObject(index)
        val originalId = speaker.getString("speaker_id")
        require(originalId.isNotBlank())
        val id = canonical(originalId)
        val audio = speaker.optJSONObject("reference_audio")?.optString("data_base64")
        val transcripts = speaker.getJSONArray("transcripts")
        val firstStart = (0 until transcripts.length()).asSequence()
            .map { transcripts.getJSONObject(it) }
            .filter { it.getString("text").isNotBlank() }
            .map { it.getDouble("start") }
            .minOrNull()
        val previous = speakerData[id]
        speakerData[id] = if (previous == null) {
            SpeakerData(id, firstStart, index, speaker.optDouble("speech_seconds", 0.0), speaker.optBoolean("ready"), audio)
        } else {
            previous.copy(
                firstStart = listOfNotNull(previous.firstStart, firstStart).minOrNull(),
                speech = maxOf(previous.speech, speaker.optDouble("speech_seconds", 0.0)),
                ready = previous.ready || speaker.optBoolean("ready"),
                audio = previous.audio ?: audio,
            )
        }
        if (!audio.isNullOrBlank()) {
            reducer.receive(JSONObject().put("type", "enrollment").put("speaker_id", id)
                .put("wav_b64", audio).put("version", speaker.optString("version"))
                .put("speech", speaker.optDouble("speech_seconds", 0.0)))
        }
        for (i in 0 until transcripts.length()) {
            val line = transcripts.getJSONObject(i)
            if (line.getString("text").isBlank()) continue
            require(line.getBoolean("final") && line.getBoolean("enrollment_used"))
            require(line.getDouble("start") >= 0 && line.getDouble("end") >= line.getDouble("start"))
            require(line.getString("segment_id").isNotBlank())
            val event = JSONObject(line.toString()).put("type", "transcript").put("speaker_id", id)
            transcriptsByStart.getOrPut(line.getDouble("start")) { mutableListOf() }.add(event)
        }
    }
    speakerData.values.sortedWith(compareBy<SpeakerData> { it.firstStart ?: Double.POSITIVE_INFINITY }.thenBy { it.inputOrder })
        .forEach { data ->
            val item = JSONObject().put("id", data.id).put("speech", data.speech)
            if (data.ready) item.put("enroll", JSONObject())
            roster.put(item)
        }
    for (group in transcriptsByStart.values) {
        for (event in group) {
            if (!isActivityDuplicate(event, group)) reducer.receive(event)
        }
    }
    reducer.receive(JSONObject().put("type", "speakers").put("speakers", roster))
    reducer.receive(JSONObject().put("type", "done"))
    return reducer
}

/** 同起点的活动片段有时重复了另一人定稿的开头。仅处理时间和文字都被覆盖的情况。 */
private fun isActivityDuplicate(event: JSONObject, group: List<JSONObject>): Boolean {
    if (group.size < 2 || event.optString("timing_basis") != "speech_activity") return false
    val text = normalized(event.getString("text"))
    if (text.length < 5) return false
    return group.any { other ->
        other.optString("timing_basis") == "speaker_presence" &&
            other.getString("speaker_id") != event.getString("speaker_id") &&
            other.getDouble("end") >= event.getDouble("end") &&
            normalized(other.getString("text")).startsWith(text)
    }
}
