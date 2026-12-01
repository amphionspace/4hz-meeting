package ai.fourhz.meeting.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 事件折叠规则（与网页版 meeting-transcriber.js 一致）。 */
class MeetingReducerTest {
    private fun MeetingReducer.feed(vararg events: String) = events.forEach { receive(it) }
    private fun speakers(vararg s: String) = """{"type":"speakers","speakers":[${s.joinToString(",")}]}"""
    private fun spk(id: String, enrolled: Boolean, name: String? = null) =
        """{"id":"$id","enrolled":$enrolled,"progress":${if (enrolled) 3.0 else 1.2}${name?.let { ",\"name\":\"$it\"" } ?: ""}}"""

    @Test fun readyUpdatesThreshold() {
        val r = MeetingReducer()
        r.feed("""{"type":"ready","session_id":"abc","reference_ready_seconds":2.5}""")
        assertEquals(2.5, r.snapshot().readySeconds, 0.0)
        assertEquals("abc", r.snapshot().sessionId)
    }

    @Test fun partialThenSegmentThenTranscript() {
        val r = MeetingReducer()
        r.feed("""{"type":"partial","segment":1,"text":"大家好"}""")
        assertEquals(listOf("大家好"), r.snapshot().lines.map { it.text })
        assertEquals(null, r.snapshot().lines[0].speakerId)
        // MOSS 初步分人：替换「正在听」
        r.feed(speakers(spk("a", false)), """{"type":"segment","segment":1,"start":0.5,"end":2.0,"turns":[{"speaker":"a","start":0.5,"end":2.0,"text":"大家好啊"}]}""")
        val pre = r.snapshot().lines.single()
        assertTrue(pre.preliminary); assertEquals("a", pre.speakerId)
        // 注册后的按人中间结果 → 定稿，替换初步结果
        r.feed(speakers(spk("a", true)),
            """{"type":"transcript_partial","speaker":"a","segment":1,"start":0.5,"end":1.5,"text":"大家"}""",
            """{"type":"transcript","speaker":"a","segment":1,"start":0.5,"end":2.0,"text":"大家好。"}""")
        val line = r.snapshot().lines.single()
        assertEquals("大家好。", line.text); assertFalse(line.partial); assertFalse(line.preliminary)
        // 定稿后迟到的中间结果不再顶掉它
        r.feed("""{"type":"transcript_partial","speaker":"a","segment":1,"text":"大"}""")
        assertEquals("大家好。", r.snapshot().lines.single().text)
    }

    @Test fun emptyPartialRetracts() {
        val r = MeetingReducer()
        r.feed(speakers(spk("a", true), spk("b", true)),
            """{"type":"transcript_partial","speaker":"b","segment":2,"start":3.0,"text":"他说的"}""",
            """{"type":"transcript_partial","speaker":"b","segment":2,"text":""}""")
        assertTrue(r.snapshot().lines.isEmpty())
    }

    @Test fun vanishedSpeakerIsDroppedAndMergeMovesLines() {
        val r = MeetingReducer()
        r.feed(speakers(spk("a", true), spk("b", true)),
            """{"type":"transcript","speaker":"a","segment":1,"start":0.0,"text":"一"}""",
            """{"type":"transcript","speaker":"b","segment":2,"start":5.0,"text":"二"}""",
            """{"type":"speaker_merge","from_speaker":"b","into_speaker":"a"}""")
        assertEquals(listOf("a", "a"), r.snapshot().lines.map { it.speakerId })
        // 之后服务端用保留的编号重发，不出现重复行
        r.feed(speakers(spk("a", true, "张三")), """{"type":"transcript","speaker":"a","segment":2,"start":5.0,"text":"二。"}""")
        val snap = r.snapshot()
        assertEquals(listOf("一", "二。"), snap.lines.map { it.text })
        assertEquals("张三", snap.speakers.single().displayName())
    }

    @Test fun labelsFollowFirstAppearance() {
        val r = MeetingReducer()
        r.feed(speakers(spk("zzz", false)), speakers(spk("zzz", true), spk("aaa", false)))
        assertEquals(listOf(1, 2), r.snapshot().speakers.map { it.label })
        assertEquals("说话人2", r.snapshot().speakers[1].displayName())
    }

    @Test fun doneDropsUnclaimedPreliminaryNoise() {
        val r = MeetingReducer()
        r.feed(speakers(spk("a", true)),
            """{"type":"segment","segment":3,"start":9.0,"end":9.4,"turns":[{"speaker":null,"start":9.0,"end":9.4,"text":"Okay."}]}""",
            """{"type":"target_progress","pending":2}""")
        assertEquals(2, r.snapshot().pendingTargets)
        r.feed("""{"type":"done"}""")
        assertTrue(r.snapshot().lines.isEmpty())
        assertTrue(r.snapshot().done)
    }

    @Test fun gatewayClosedAndEditAndFailure() {
        val r = MeetingReducer()
        r.feed(speakers(spk("a", true)),
            """{"type":"transcript","speaker":"a","segment":1,"start":0.0,"text":"我是余明栋"}""",
            """{"type":"transcript_edit","speaker":"a","segment":1,"text":"我是余铭栋"}""",
            """{"type":"target_failure","speaker":"a","segment":2,"start":4.0,"end":6.0}""",
            """{"type":"error","code":"gateway_closed","message":"x"}""")
        val snap = r.snapshot()
        assertEquals("我是余铭栋", snap.lines[0].text)
        assertTrue(snap.lines[1].failed)
        assertTrue(snap.gatewayClosed)
    }

    /** 服务端的段号是字符串：同一个人不同段的话要各占一行（曾因按整数解析而互相覆盖）。 */
    @Test fun stringSegmentsKeepEveryLine() {
        val r = MeetingReducer()
        r.feed(speakers(spk("a", true)),
            """{"type":"transcript","speaker":"a","segment":"seg-1","start":0.0,"text":"第一句"}""",
            """{"type":"transcript","speaker":"a","segment":"seg-2","start":3.0,"text":"第二句"}""",
            """{"type":"transcript_partial","speaker":"a","segment":"seg-3","start":6.0,"text":"第三"}""",
            """{"type":"transcript_edit","speaker":"a","segment":"seg-1","text":"第一句。"}""")
        assertEquals(listOf("第一句。", "第二句", "第三"), r.snapshot().lines.map { it.text })
    }

    @Test fun clockFormat() {
        assertEquals("01:05", MeetingReducer.clock(65.4))
        assertEquals("1:00:00", MeetingReducer.clock(3600.0))
    }
}
