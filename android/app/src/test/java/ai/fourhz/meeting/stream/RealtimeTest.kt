package ai.fourhz.meeting.stream

import org.junit.Assert.*
import org.junit.Test

class RealtimeTest {
    private val reducer = MeetingReducer(realtime = true)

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

    @Test fun mergesHistory() {
        reducer.receive("""{"type":"speakers","speakers":[{"id":"a","speech":3,"enroll":{}},{"id":"b"}]}""")
        reducer.receive("""{"type":"transcript","speaker_id":"b","segment_id":"s","text":"你好","final":true,"enrollment_used":true}""")
        reducer.receive("""{"type":"merge","gone":["b"],"keep":"a"}""")
        val result = reducer.snapshot(true)
        assertEquals("a", result.speakers.single().id)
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

    private fun t(json: String) = reducer.receive(json)

    @Test fun startFrameCarriesHotwordsWhenSet() {
        val start = startFrame("wss://solution.preview.fourhz.cn/v1/multi-speaker-separation/realtime", "k", listOf("王凯"))
        assertEquals("王凯", start.getJSONArray("hotwords").getString(0))
        assertEquals("low", start.getString("latency"))
        assertFalse(startFrame("wss://solution.fourhz.cn/v1/multi-speaker-separation/realtime", "k", emptyList()).has("hotwords"))
    }

    /** 两个人的暂稿一句是另一句的开头时，会中只显示一份；结束保存时两份都保留，不因去重丢字。 */
    @Test fun draftDedupeIsDisplayOnly() {
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"好的。","final":false,"enrollment_used":true}""")
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"b","text":"好的，我来做","final":false,"enrollment_used":true}""")
        assertEquals(1, reducer.snapshot().lines.size)
        assertEquals(2, reducer.snapshot(forSave = true).lines.size)
    }

    @Test fun latePartialAfterSegmentEndIsNotShownTwice() {
        t("""{"type":"partial","segment_id":"s1","start":1,"text":"大家好"}""")
        t("""{"type":"segment","segment_id":"s1","turns":[{"speaker_id":"a","start":1,"end":2,"text":"大家好"}]}""")
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","start":1,"end":2,"text":"大家好。","final":true,"enrollment_used":true}""")
        t("""{"type":"partial","segment_id":"s1","start":1,"text":"大家好"}""")
        t("""{"type":"done"}""")
        assertEquals(listOf("大家好。"), reducer.snapshot(true).lines.map { it.text })
    }

    @Test fun failureWithNothingHeardStillMarksFailed() {
        t("""{"type":"transcript_failure","segment_id":"s1","speaker_id":"a","start":1,"end":2,"final":true}""")
        assertTrue(reducer.snapshot().lines.single().failed)
    }

    @Test fun lateDraftAfterWithdrawalStaysGone() {
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"嗯","final":false,"enrollment_used":true}""")
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"","final":true,"enrollment_used":true}""")
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"嗯","final":false,"enrollment_used":true}""")
        assertTrue(reducer.snapshot().lines.isEmpty())
        // 定稿之后再来的定稿照常替换（合并或重新识别后服务端会重发）
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"嗯，好的","final":true,"enrollment_used":true}""")
        assertEquals("嗯，好的", reducer.snapshot().lines.single().text)
    }

    @Test fun sameDraftUnderTwoCandidatesShowsOnce() {
        t("""{"type":"speakers","speakers":[{"id":"a","speech":3,"enroll":{}},{"id":"b","speech":3,"enroll":{}}]}""")
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"好的，那下周三","final":false,"enrollment_used":true}""")
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"b","text":"好的，那下周三之前","final":false,"enrollment_used":true}""")
        // 还看不出是谁时显示在编号较小的人名下，文字取较长的一份
        assertEquals(listOf("a" to "好的，那下周三之前"), reducer.snapshot().lines.map { it.speakerId to it.text })
        // 之后 a 的暂稿更长也好、更短也好，都不再换人
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"b","text":"好的，那下周三之前把","final":false,"enrollment_used":true}""")
        assertEquals(listOf("a"), reducer.snapshot().lines.map { it.speakerId })
        // 轮次说明是 a 在说：显示 a 的那份
        t("""{"type":"segment","segment_id":"s1","turns":[{"speaker_id":"a","start":1,"end":3}]}""")
        assertEquals(listOf("a"), reducer.snapshot().lines.map { it.speakerId })
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"好的，那下周三之前。","final":true,"enrollment_used":true}""")
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"b","text":"","final":true,"enrollment_used":true}""")
        assertEquals(listOf("好的，那下周三之前。"), reducer.snapshot(true).lines.map { it.text })
    }

    @Test fun partialYieldsToSpeakerText() {
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"测试这边已经完成了","final":false,"enrollment_used":true}""")
        t("""{"type":"partial","segment_id":"s1","text":"测试这边已经完成了列表读取"}""")
        assertEquals(listOf("a"), reducer.snapshot().lines.map { it.speakerId })
    }

    /** 按服务端文档：transcript_failure 撤下这个人这段的暂定文字，之后迟到的暂稿也不再显示。 */
    @Test fun failureWithdrawsDraft() {
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","start":4,"end":6,"text":"预算再看","final":false,"enrollment_used":true}""")
        t("""{"type":"transcript_failure","segment_id":"s1","speaker_id":"a","start":4,"end":6,"final":true}""")
        t("""{"type":"transcript","segment_id":"s1","speaker_id":"a","start":4,"end":6,"text":"预算再看一下","final":false,"enrollment_used":true}""")
        val line = reducer.snapshot().lines.single()
        assertTrue(line.failed); assertEquals("", line.text)
    }

    /** 按服务端文档：合并后沿用被保留那个人的显示编号。 */
    @Test fun mergeKeepsTheKeptNumber() {
        t("""{"type":"speakers","speakers":[{"id":"a","speech":3,"enroll":{}},{"id":"b","speech":3,"enroll":{}},{"id":"c","speech":3,"enroll":{}}]}""")
        t("""{"type":"merge","gone":["a"],"keep":"c"}""")
        assertEquals(mapOf("b" to 2, "c" to 3), reducer.snapshot().speakers.associate { it.id to it.label })
    }
}
