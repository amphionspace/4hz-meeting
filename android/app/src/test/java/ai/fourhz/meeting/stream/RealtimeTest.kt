package ai.fourhz.meeting.stream

import org.junit.Assert.*
import org.junit.Test

class RealtimeTest {
    private val reducer = MeetingReducer().apply { solutionNames = mapOf("person" to "小周") }

    @Test fun keepsShortResidualUntilExplicitWithdrawal() {
        reducer.receive("""{"type":"transcript","segment_id":"x","speaker_id":null,"text":"OK","final":true,"enrollment_used":false}""")
        reducer.receive("""{"type":"transcript","segment_id":"x","speaker_id":"a","text":"我来做","final":true,"enrollment_used":true}""")
        assertEquals(listOf("我来做", "OK"), reducer.snapshot(true).lines.map { it.text })
        reducer.receive("""{"type":"transcript","segment_id":"x","speaker_id":null,"text":"","final":true,"enrollment_used":false}""")
        assertEquals("我来做", reducer.snapshot(true).lines.single().text)
    }

    @Test fun finalReplacesTemporaryAndEmptyFinalClearsRow() {
        reducer.receive("""{"type":"partial","segment_id":42,"text":"会"}""")
        reducer.receive("""{"type":"transcript","speaker_id":"a","segment_id":42,"text":"会议","final":false,"enrollment_used":true}""")
        assertTrue(reducer.snapshot().lines.single().partial)
        reducer.receive("""{"type":"transcript","speaker_id":"a","segment_id":42,"text":"","final":true,"enrollment_used":true}""")
        assertTrue(reducer.snapshot(true).lines.isEmpty())
    }

    @Test fun associatesKnownVoiceAndMergesHistory() {
        reducer.receive("""{"type":"speakers","speakers":[{"id":"a","speech":3,"enroll":{},"known":{"id":"person"}},{"id":"b"}]}""")
        reducer.receive("""{"type":"transcript","speaker_id":"b","segment_id":"s","text":"你好","final":true,"enrollment_used":true}""")
        reducer.receive("""{"type":"merge","gone":["b"],"keep":"a"}""")
        val result = reducer.snapshot(true)
        assertEquals("小周", result.speakers.single().name)
        assertEquals("a", result.lines.single().speakerId)
    }

    @Test fun pendingAndFailureKeepOtherSpeakers() {
        reducer.receive("""{"type":"transcript_pending","segment_id":"z","speaker_id":"a"}""")
        assertEquals(1, reducer.snapshot().pendingTargets)
        reducer.receive("""{"type":"transcript","segment_id":"z","speaker_id":"b","enrollment_used":false,"text":"好","final":true}""")
        reducer.receive("""{"type":"transcript_failure","segment_id":"z","speaker_id":"a","final":true}""")
        assertNull(reducer.snapshot().pendingTargets)
        assertNull(reducer.snapshot(true).lines.single { it.text == "好" }.speakerId)
    }

    @Test fun keepsRepeatedCompleteDraftOnlyWhenNoFinalCoversIt() {
        for (id in 1..2) {
            reducer.receive("""{"type":"transcript","segment_id":"$id","speaker_id":"a","start":$id,"end":4,"text":"设备检查完了。","final":false,"enrollment_used":true}""")
            reducer.receive("""{"type":"transcript","segment_id":"$id","speaker_id":"a","start":$id,"end":4,"text":"","final":true,"enrollment_used":true}""")
        }
        assertTrue(reducer.snapshot().lines.isEmpty())
        assertEquals("【待核对】设备检查完了。", reducer.snapshot(true).lines.single().text)
        reducer.receive("""{"type":"transcript","segment_id":"2","speaker_id":"a","start":2,"end":4,"text":"设备检查完成了。","final":true,"enrollment_used":true}""")
        assertEquals("设备检查完成了。", reducer.snapshot(true).lines.single().text)
    }
}
