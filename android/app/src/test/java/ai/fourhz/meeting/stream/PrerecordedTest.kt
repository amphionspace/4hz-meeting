package ai.fourhz.meeting.stream

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrerecordedTest {
    @get:Rule val files = TemporaryFolder()
    private val stream = "wss://solution.fourhz.cn/v1/multi-speaker-separation/realtime"
    private val requests = mutableListOf<Request>()

    private fun submit(vararg states: String, stop: Boolean = false): JSONObject? {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val state = states[requests.size]
            requests += request
            val result = if (state == "succeeded") ""","result":{"speakers":[]}""" else ""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (requests.size == 1) 202 else 200).message("OK")
                .body("""{"task_id":"job1","status":"$state"$result}""".toResponseBody()).build()
        }.build()
        val wav = files.newFile("audio.wav").apply { writeText("fixture") }
        return PrerecordedClient(stream, "sample", { stop && requests.isNotEmpty() }, {}, http, 0)
            .transcribe(wav, "meeting1")
    }

    @Test fun pollsOneFileUntilCompletion() {
        val result = submit("accepted", "queued", "new_state", "running", "succeeded")
        assertTrue(prerecordedResult(result!!).snapshot().done)
        assertEquals("https://solution.fourhz.cn/v1/multi-speaker-separation/pre-recorded", requests.first().url.toString())
        assertEquals("meeting1", requests.first().header("Idempotency-Key"))
        assertTrue(requests.first().body!!.contentType().toString().startsWith("multipart/form-data"))
        assertTrue(requests.drop(1).all { it.method == "GET" && it.url.encodedPath.endsWith("/job1") })
        assertTrue(requests.all { it.header("Authorization") == "Bearer sample" })
    }

    @Test fun cancellationWaitsForActualStatus() {
        assertNull(submit("accepted", "cancel_requested", "cancelled", stop = true))
        assertTrue(requests[1].url.encodedPath.endsWith("/job1/cancel"))
        assertEquals("GET", requests.last().method)
    }

    @Test fun pendingCancellationDoesNotPollIndefinitely() {
        assertThrows(java.io.IOException::class.java) {
            submit("accepted", "running", "reconciling", stop = true)
        }
        assertEquals(listOf("POST", "POST", "GET"), requests.map { it.method })
    }

    @Test fun completedDuringCancellationIsSaved() {
        assertNotNull(submit("accepted", "cancel_requested", "succeeded", stop = true))
    }

    @Test fun completedBeforeCancellationIsSaved() {
        assertNotNull(submit("accepted", "succeeded", stop = true))
    }

    @Test fun failedTaskIsNotEmptySuccess() {
        assertThrows(java.io.IOException::class.java) { submit("accepted", "failed") }
    }

    @Test fun retainsSimultaneousSpeakersReferencesAndTimeOrder() {
        val result = JSONObject("""{"speakers":[
            {"speaker_id":"a","ready":true,"reference_audio":{"data_base64":"sample"},"transcripts":[
              {"segment_id":"1","start":20,"end":30,"text":"后半段","enrollment_used":true,"final":true},
              {"segment_id":"0","start":0,"end":20,"text":"开场","enrollment_used":true,"final":true}]},
            {"speaker_id":"b","ready":true,"transcripts":[
              {"segment_id":"0","start":0,"end":20,"text":"回应","enrollment_used":true,"final":true}]},
            {"speaker_id":"c","ready":false,"transcripts":[]}],"merges":[{"gone":["c"],"keep":"a"}]}""")
        val reducer = prerecordedResult(result)
        val saved = reducer.snapshot(true)
        assertEquals(listOf("开场", "回应", "后半段"), saved.lines.map { it.text })
        assertEquals(listOf("a","b"), saved.speakers.map { it.id })
        assertEquals("sample", reducer.enrollments["a"]?.audioBase64)
    }

    @Test fun labelsSpeakersByFirstOpeningTimeInsteadOfServiceArrayOrder() {
        val result = JSONObject("""{"speakers":[
            {"speaker_id":"late","transcripts":[
              {"segment_id":"2","start":12,"end":15,"text":"后说话","enrollment_used":true,"final":true}]},
            {"speaker_id":"early","transcripts":[
              {"segment_id":"1","start":2,"end":5,"text":"先说话","enrollment_used":true,"final":true}]}
        ]}""")
        val speakers = prerecordedResult(result).snapshot(true).speakers
        assertEquals(listOf("early", "late"), speakers.map { it.id })
        assertEquals(listOf(1, 2), speakers.map { it.label })
    }

    @Test fun removedOpeningActivityDoesNotClaimFirstLabel() {
        val result = JSONObject("""{"speakers":[
            {"speaker_id":"silent","transcripts":[]},
            {"speaker_id":"late","transcripts":[
              {"segment_id":"x","start":0,"end":1,"text":"会议马上开始","timing_basis":"speech_activity","enrollment_used":true,"final":true},
              {"segment_id":"z","start":3,"end":4,"text":"收到","enrollment_used":true,"final":true}]},
            {"speaker_id":"early","transcripts":[
              {"segment_id":"y","start":0,"end":2,"text":"会议马上开始了","timing_basis":"speaker_presence","enrollment_used":true,"final":true}]}]}""")
        val saved = prerecordedResult(result).snapshot(true)
        assertEquals(listOf("early", "late"), saved.lines.map { it.speakerId })
        assertEquals(listOf("early", "late", "silent"), saved.speakers.map { it.id })
        assertEquals(listOf(1, 2, 3), saved.speakers.map { it.label })
    }

    @Test fun mergedOpeningKeepsBothTextsAndTheRetainedReference() {
        val result = JSONObject("""{"speakers":[
            {"speaker_id":"b","transcripts":[
              {"segment_id":"2","start":4,"end":5,"text":"回应","enrollment_used":true,"final":true}]},
            {"speaker_id":"keep","reference_audio":{"data_base64":"preferred"},"transcripts":[
              {"segment_id":"1","start":2,"end":3,"text":"下半句","enrollment_used":true,"final":true}]},
            {"speaker_id":"old","reference_audio":{"data_base64":"other"},"transcripts":[
              {"segment_id":"1","start":0,"end":2,"text":"上半句","enrollment_used":true,"final":true}]}],
            "merges":[{"gone":"old","keep":"keep"}]}""")
        val reducer = prerecordedResult(result)
        val saved = reducer.snapshot(true)
        assertEquals(listOf("keep", "b"), saved.speakers.map { it.id })
        assertEquals(listOf(1, 2), saved.speakers.map { it.label })
        assertEquals(listOf("上半句 下半句", "回应"), saved.lines.map { it.text })
        assertEquals("preferred", reducer.enrollments["keep"]?.audioBase64)
    }

    @Test fun retainsSpeakerTimingWhenActivityRepeatsOnlyTheOpeningWords() {
        val result = JSONObject("""{"speakers":[
            {"speaker_id":"a","transcripts":[
              {"segment_id":"x","start":58.62,"end":60,"text":"A.P.P.这边。","timing_basis":"speech_activity","enrollment_used":true,"final":true},
              {"segment_id":"y","start":6.14,"end":16.42,"text":"硬件现状","timing_basis":"speaker_presence","enrollment_used":true,"final":true}]},
            {"speaker_id":"b","transcripts":[
              {"segment_id":"z","start":58.62,"end":70.31,"text":"APP这边有两条路线。","timing_basis":"speaker_presence","enrollment_used":true,"final":true}]}]}""")
        val lines = prerecordedResult(result).snapshot(true).lines
        assertEquals(listOf(6.14, 58.62), lines.map { it.start })
        assertEquals("b", lines.last().speakerId)
        assertEquals(70.31, lines.last().end, 0.0)
        assertEquals("APP这边有两条路线。", lines.last().text)
    }

    @Test fun retainsOverlappingSpeechWithoutFullEvidenceOfDuplication() {
        val result = JSONObject("""{"speakers":[
            {"speaker_id":"a","transcripts":[
              {"segment_id":"x","start":1,"end":5,"text":"会议马上开始","timing_basis":"speaker_presence","enrollment_used":true,"final":true}]},
            {"speaker_id":"b","transcripts":[
              {"segment_id":"y","start":1,"end":4,"text":"会议马上开始","timing_basis":"speech_activity","enrollment_used":true,"final":true}]}]}""")
        val candidate = result.getJSONArray("speakers").getJSONObject(1).getJSONArray("transcripts").getJSONObject(0)
        fun count() = prerecordedResult(result).snapshot(true).lines.size
        assertEquals(1, count())
        candidate.put("text", "会议马上开始了吗")
        assertEquals(2, count())
        candidate.put("text", "会议马上开始").put("end", 6)
        assertEquals(2, count())
        candidate.put("end", 4).put("start", 1.1)
        assertEquals(2, count())
        candidate.put("start", 1).put("timing_basis", "speaker_presence")
        assertEquals(2, count())
        candidate.remove("timing_basis")
        assertEquals(2, count())
    }
}
