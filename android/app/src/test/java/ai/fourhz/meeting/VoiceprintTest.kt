package ai.fourhz.meeting

import ai.fourhz.meeting.audio.Resampler
import ai.fourhz.meeting.audio.VoiceSample
import ai.fourhz.meeting.data.MeetingStore
import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.data.Voiceprints
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Base64

class VoiceprintTest {
    @Test fun preservesLastSampleAcrossChunks() {
        val resampler = Resampler()
        val frame = ShortArray(1600) { it.toShort() }
        repeat(80) {
            val chunk = resampler.process(frame, 1, 16000)
            assertEquals(3200, chunk.size)
            assertEquals(1599, (chunk.last().toInt() shl 8) + (chunk[3198].toInt() and 255))
        }
    }

    @Test fun unknownOrForeignCandidateDoesNotSetName() {
        val candidates = mapOf("id" to "小周")
        val response = JSONObject().put("status", "unknown").put("enrollment_id", "id")
        assertNull(Voiceprints.matched(response, candidates))
        response.put("status", "matched")
        assertEquals("小周", Voiceprints.matched(response, candidates))
        assertNull(Voiceprints.matched(response.put("enrollment_id", "other"), candidates))
    }

    @Test fun nonOverlappingSamplesOnly() {
        val file = File.createTempFile("meeting", ".wav")
        try {
            file.writeBytes(MeetingStore.wavHeader(640000) + ByteArray(640000) { (it / 32000).toByte() })
            val lines = listOf(SavedLine("one", 0.0, 6.0, "a"), SavedLine("two", 1.0, 4.0, "b"),
                SavedLine("one", 6.0, 18.0, "c"), SavedLine("one", 8.0, 18.0, "duplicate"))
            val clips = VoiceSample.split(VoiceSample.meeting(file, lines, "one", maxSeconds = 18)!!)
            assertEquals(2, clips.size)
            assertEquals(6, clips[0][44].toInt())
            assertEquals(12, clips[1][44].toInt())
            assertNull(VoiceSample.meeting(file, lines, "two"))
        } finally { file.delete() }
    }

    @Test fun invalidShortAndLongReferences() {
        assertNull(VoiceSample.reference("invalid", 3))
        val encoded = Base64.getEncoder().encodeToString(MeetingStore.wavHeader(384000) + ByteArray(384000))
        assertEquals(320044, VoiceSample.reference(encoded, 3)!!.size)
        assertNull(VoiceSample.reference(encoded, 13))
        assertEquals(3, VoiceSample.split(ByteArray(576044)).size)
    }
}
