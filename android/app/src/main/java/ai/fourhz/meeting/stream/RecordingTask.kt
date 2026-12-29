package ai.fourhz.meeting.stream

import ai.fourhz.meeting.audio.compressRecording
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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class ImportStage { PREPARING, UPLOADING, QUEUED, RUNNING, RETRYING, CANCELLING, SAVING }

class RecordingFailure(val status: Int) : IOException()

internal class RecordingResult(val snapshot: MeetingSnapshot, val references: Map<String, String>) {
    companion object {
        fun parse(result: JSONObject): RecordingResult {
            val merges = mutableMapOf<String, String>()
            val changes = result.optJSONArray("merges") ?: JSONArray()
            for (i in 0 until changes.length()) {
                val merge = changes.getJSONObject(i)
                val gone = merge.optJSONArray("gone") ?: JSONArray().put(merge.getString("gone"))
                for (j in 0 until gone.length()) merges[gone.getString(j)] = merge.getString("keep")
            }
            val rows = mutableListOf<Line>()
            val references = mutableMapOf<String, String>()
            val ids = linkedSetOf<String>()
            val people = result.getJSONArray("speakers")
            for (i in 0 until people.length()) {
                val person = people.getJSONObject(i)
                val original = person.getString("speaker_id")
                var id = original
                val seen = mutableSetOf<String>()
                while (id in merges && seen.add(id)) id = merges.getValue(id)
                require(id.isNotBlank() && id !in seen)
                ids.add(id)
                val reference = person.optJSONObject("reference_audio")?.optString("data_base64").orEmpty()
                if (reference.isNotBlank() && (id == original || id !in references)) references[id] = reference
                val transcripts = person.getJSONArray("transcripts")
                for (j in 0 until transcripts.length()) {
                    val item = transcripts.getJSONObject(j)
                    val text = item.getString("text").trim()
                    if (text.isEmpty()) continue
                    require(item.getBoolean("final") && item.getBoolean("enrollment_used"))
                    val start = item.getDouble("start")
                    val end = item.getDouble("end")
                    require(start.isFinite() && end.isFinite() && start >= 0 && end >= start)
                    rows.add(Line("$i:$j", id, item.optString("segment_id"), start, end, text, false, false))
                }
            }
            rows.sortBy { it.start }
            val ordered = rows.mapNotNull { it.speakerId }.toMutableSet().apply { addAll(ids) }
            val speakers = ordered.mapIndexed { index, id -> Speaker(id, index + 1, id in references, 1.0, null) }
            return RecordingResult(MeetingSnapshot(null, 0.0, speakers, rows, null, emptySet(), true, false), references)
        }
    }
}

/** A pending upload survives a lost response or an app restart. Match only the same
 * decoded recording, endpoint and credential. Never persist the bearer credential. */
internal class RecordingTask(
    streamUrl: String, private val key: String, private val wav: File,
    private val stopping: () -> Boolean, private val stage: (ImportStage) -> Unit,
    private val pause: (Long) -> Unit = Thread::sleep,
    private val http: OkHttpClient = client,
) {
    private val endpoint = streamUrl.replaceFirst("wss://", "https://").toHttpUrl().let { url ->
        require(streamUrl.startsWith("wss://") && url.encodedPath == "/v1/multi-speaker-separation/realtime")
        url.newBuilder().encodedPath("/v1/multi-speaker-separation/pre-recorded").build()
    }
    private val receipt by lazy {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update((endpoint.toString() + "\n" + key + "\n").toByteArray())
        wav.inputStream().buffered().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        val name = "pending-" + hash.digest().joinToString("") { "%02x".format(it) } + ".json"
        val dir = wav.parentFile!!
        dir.parentFile?.listFiles()?.firstOrNull { File(it, name).isFile }?.let { File(it, name) } ?: File(dir, name)
    }

    private fun persist(state: JSONObject) {
        val temp = File(receipt.parentFile, receipt.name + ".tmp")
        temp.writeText(state.toString())
        Files.move(temp.toPath(), receipt.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun completed() { receipt.delete() }

    @Volatile private var active: okhttp3.Call? = null

    fun interruptTransfer() {
        active?.cancel()
    }

    private fun waitUnlessStopped(millis: Long) {
        var remaining = millis
        while (remaining > 0 && !stopping()) {
            val step = minOf(remaining, 100L)
            pause(step)
            remaining -= step
        }
    }

    private fun request(request: Request, expected: Int, deadline: Long? = null): JSONObject {
        for (attempt in 0..2) {
            var delay = 1L shl attempt
            try {
                val call = http.newCall(request)
                if (deadline != null) {
                    call.timeout().deadlineNanoTime(deadline)
                } else {
                    active = call
                    if (stopping()) throw RecordingFailure(PENDING)
                }
                call.execute().use { response ->
                    if (response.code == expected || (request.method == "POST" && expected == 200 && response.code == 202)) {
                        return JSONObject(response.body!!.string())
                    }
                    if (response.code != 429 && response.code < 500) throw RecordingFailure(response.code)
                    delay = response.header("Retry-After")?.toLongOrNull()?.coerceAtLeast(1) ?: delay
                    if (delay > 120 || attempt == 2) throw RecordingFailure(response.code)
                }
            } catch (error: RecordingFailure) {
                throw error
            } catch (error: IOException) {
                if (attempt == 2 || stopping()) throw error
            } finally {
                active = null
            }
            if (deadline != null || stopping()) throw RecordingFailure(PENDING)
            stage(ImportStage.RETRYING)
            waitUnlessStopped(delay * 1000)
        }
        throw IOException()
    }

    fun run(): RecordingResult {
        val state = if (receipt.exists()) JSONObject(receipt.readText())
            else JSONObject().put("submission", UUID.randomUUID().toString()).also(::persist)
        fun builder() = Request.Builder().header("Authorization", "Bearer $key")
        var task = state.optString("task")
        if (task.isEmpty()) {
            val file = if (wav.length() <= LIMIT) wav else compressRecording(wav, stopping)
            try {
                if (stopping()) throw RecordingFailure(CANCELLED)
                if (file.length() !in 1..LIMIT) throw RecordingFailure(413)
                stage(ImportStage.UPLOADING)
                val type = if (file == wav) "audio/wav" else "audio/mp4"
                val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("audio", file.name, file.asRequestBody(type.toMediaType())).build()
                val submit = builder().url(endpoint).header("Idempotency-Key", state.getString("submission")).post(body).build()
                task = try {
                    request(submit, 202).getString("task_id")
                } catch (failure: RecordingFailure) {
                    if (failure.status in listOf(400, 401, 403, 413, 415, 422)) completed()
                    throw failure
                } catch (error: IOException) {
                    if (stopping()) throw RecordingFailure(PENDING)
                    throw error
                }
                require(task.isNotBlank() && task != "." && task != "..")
                persist(state.put("task", task))
            } finally {
                if (file != wav) file.delete()
            }
        }
        val url = endpoint.newBuilder().addPathSegment(task).build()
        var cancelDeadline: Long? = null
        var checksLeft = 2
        val started = System.nanoTime()
        while (TimeUnit.NANOSECONDS.toHours(System.nanoTime() - started) < 4) {
            val cancel = stopping() && cancelDeadline == null
            val query = if (cancel) {
                stage(ImportStage.CANCELLING)
                cancelDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
                val cancelUrl = url.newBuilder().addPathSegment("cancel").build()
                builder().url(cancelUrl).post(ByteArray(0).toRequestBody()).build()
            } else builder().url(url).build()
            val response = try {
                request(query, 200, cancelDeadline)
            } catch (error: IOException) {
                if (cancelDeadline != null) throw RecordingFailure(PENDING)
                if (stopping()) continue
                if (error is RecordingFailure && error.status == 410) completed()
                throw error
            }
            require(response.getString("task_id") == task)
            when (response.getString("status")) {
                "succeeded" -> return RecordingResult.parse(response.getJSONObject("result"))
                "cancelled", "failed", "interrupted" -> {
                    completed()
                    throw RecordingFailure(if (response.getString("status") == "cancelled") CANCELLED else 0)
                }
            }
            val deadline = cancelDeadline
            if (deadline == null) {
                val queued = response.getString("status") in listOf("accepted", "queued", "submitted")
                stage(if (queued) ImportStage.QUEUED else ImportStage.RUNNING)
                waitUnlessStopped(2000)
            } else {
                if (checksLeft == 0 || deadline - System.nanoTime() <= TimeUnit.SECONDS.toNanos(1)) {
                    throw RecordingFailure(PENDING)
                }
                checksLeft--
                pause(1000)
            }
        }
        throw IOException()
    }

    companion object {
        private val client = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS).writeTimeout(90, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS).callTimeout(15, TimeUnit.MINUTES).build()
        const val LIMIT = 100L * 1024 * 1024
        const val CANCELLED = -1
        const val PENDING = -2
    }
}
