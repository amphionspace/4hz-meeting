package ai.fourhz.meeting.stream

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RecordingTaskTest {
    @get:Rule val files = TemporaryFolder()
    private val requests = mutableListOf<Request>()
    private val stream = "wss://solution.fourhz.ai/v1/multi-speaker-separation/realtime"
    private val endpoint = "https://solution.fourhz.ai/v1/multi-speaker-separation/pre-recorded"

    private fun task(vararg states: String, stop: () -> Boolean = { false }): RecordingTask {
        val wav = File(files.newFolder(), "audio.wav").apply { writeText("wave-fixture") }
        var index = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val state = states[index++]
            if (state == "offline") throw IOException()
            val code = when (state) {
                "accepted", "cancel_requested" -> 202
                "limited" -> 429
                else -> 200
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body("""{"task_id":"job1","status":"$state","result":{"speakers":[]}}""".toResponseBody()).build()
        }.build()
        return RecordingTask(stream, "fixture", wav, stop, {}, {}, http)
    }

    @Test fun retryAndResumeUseOneSubmission() {
        assertThrows(IOException::class.java) { task("offline", "offline", "offline").run() }
        assertThrows(IOException::class.java) { task("limited", "accepted", "offline", "offline", "offline").run() }
        val resumed = task("queued", "reconciling", "unknown", "succeeded")
        assertTrue(resumed.run().snapshot.done)
        val posts = requests.filter { it.method == "POST" }
        assertEquals(5, posts.size)
        assertTrue(posts.all { it.url.toString() == endpoint })
        assertEquals(1, posts.map { it.header("Idempotency-Key")!! }.distinct().size)
        val body = Buffer().also { posts.first().body!!.writeTo(it) }.readUtf8()
        assertTrue(body.contains("name=\"audio\"") && body.contains("wave-fixture"))
        assertTrue(requests.all { it.header("Authorization") == "Bearer fixture" })
        assertTrue(requests.drop(5).all { it.url.toString() == "$endpoint/job1" && it.method == "GET" })
        resumed.completed()
    }

    @Test fun cancelWaitsForTerminalState() {
        val job = task("accepted", "cancel_requested", "running", "cancelled") { requests.isNotEmpty() }
        assertEquals(RecordingTask.CANCELLED, assertThrows(RecordingFailure::class.java) { job.run() }.status)
        assertEquals("$endpoint/job1/cancel", requests[1].url.toString())
        assertEquals("GET", requests.last().method)
    }

    @Test fun unconfirmedCancelReturnsAndReusesReceipt() {
        val job = task("accepted", "cancel_requested", "reconciling", "reconciling") { requests.isNotEmpty() }
        assertEquals(RecordingTask.PENDING, assertThrows(RecordingFailure::class.java) { job.run() }.status)
        assertTrue(task("succeeded").run().snapshot.done)
        assertEquals(listOf("POST", "POST", "GET", "GET", "GET"), requests.map { it.method })
    }

    @Test fun successCanWinCancellationRace() {
        assertTrue(task("accepted", "succeeded") { requests.isNotEmpty() }.run().snapshot.done)
    }

    @Test fun failureIsNotSilence() {
        assertThrows(RecordingFailure::class.java) { task("accepted", "failed").run() }
        assertThrows(RecordingFailure::class.java) { task("accepted", "interrupted").run() }
    }

    @Test fun ordersSpeakersAndPreservesOverlapAndReferenceAudio() {
        val result = RecordingResult.parse(JSONObject("""{
            "merges":[{"gone":["old"],"keep":"A"}],
            "speakers":[
                {"speaker_id":"B","transcripts":[{"segment_id":"1","text":"b","start":2,"end":4,"final":true,"enrollment_used":true}]},
                {"speaker_id":"old","transcripts":[{"segment_id":"1","text":"a","start":1,"end":3,"final":true,"enrollment_used":true}]},
                {"speaker_id":"A","reference_audio":{"data_base64":"sample"},"transcripts":[]}
            ]}"""))
        assertEquals(listOf("A", "B"), result.snapshot.speakers.map { it.id })
        assertEquals(listOf("a", "b"), result.snapshot.lines.map { it.text })
        assertEquals("sample", result.references["A"])
    }
}
