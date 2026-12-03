package ai.fourhz.meeting.stream

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.3：每句的时间、结尾没定稿的实时文字、同一处换字的重复。场景来自模拟器导入 three.wav / four.wav。 */
class LineTimesTest {
    private fun ev(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }.toString()
    private fun turn(speaker: String?, start: Double, end: Double, text: String) =
        JSONObject().put("speaker", speaker ?: JSONObject.NULL).put("start", start).put("end", end).put("text", text)
    private fun roster(vararg ids: String) = ev("type" to "speakers", "speakers" to JSONArray().apply { ids.forEach { put(JSONObject().put("id", it).put("enrolled", true)) } })

    /** 同一段两个人：按人转写都带整段的开始时间，显示时要用各自开口的时间。 */
    @Test fun eachSpeakerGetsOwnStartInSharedSegment() {
        val r = MeetingReducer()
        r.receive(roster("B", "C"))
        r.receive(ev("type" to "segment", "segment" to "seg-2", "start" to 6.0, "end" to 14.0,
            "turns" to JSONArray().put(turn("B", 6.4, 10.2, "我负责前台签到")).put(turn("C", 10.8, 14.0, "演示区我来盯"))))
        r.receive(ev("type" to "transcript", "speaker" to "B", "segment" to "seg-2", "start" to 6.0, "end" to 14.0, "text" to "我负责前台签到。"))
        r.receive(ev("type" to "transcript", "speaker" to "C", "segment" to "seg-2", "start" to 6.0, "end" to 14.0, "text" to "演示区我来盯。"))
        val lines = r.snapshot().lines.filter { it.speakerId != null }
        assertEquals(listOf("B" to 6.4, "C" to 10.8), lines.map { it.speakerId to it.start })
    }

    /** 他在这段没有自己的轮次（轮次到达时还没注册）：用这段无主的最早一轮。 */
    @Test fun fallsBackToUnownedTurn() {
        val r = MeetingReducer()
        r.receive(roster("A", "B"))
        r.receive(ev("type" to "segment", "segment" to "seg-1", "start" to 0.0, "end" to 9.0,
            "turns" to JSONArray().put(turn("A", 0.5, 3.0, "开始吧")).put(turn(null, 4.2, 9.0, "我补充一下"))))
        r.receive(ev("type" to "transcript", "speaker" to "B", "segment" to "seg-1", "start" to 0.0, "end" to 9.0, "text" to "我补充一下。"))
        assertEquals(4.2, r.snapshot().lines.single { it.speakerId == "B" }.start, 1e-9)
    }

    /** 结束时只剩 MOSS 实时文字的段：全部保留（短英文也可能是真说的），放在已知的最后时间上，不再是无穷大。 */
    @Test fun leftoverLiveTextGetsRealTimeAndIsKept() {
        val r = MeetingReducer()
        r.receive(roster("A"))
        r.receive(ev("type" to "transcript", "speaker" to "A", "segment" to "seg-1", "start" to 70.0, "end" to 80.0, "text" to "设备检查完我也在群里说一声。"))
        r.receive(ev("type" to "partial", "segment" to "seg-9", "text" to "I"))
        r.receive(ev("type" to "partial", "segment" to "seg-10", "text" to "那我们下次再说"))
        // 中途保存（没等到 done）也不能带无穷大
        assertTrue(r.snapshot(forSave = true).lines.all { it.start < 1e6 && it.end < 1e6 })
        r.receive(ev("type" to "done"))
        val lines = r.snapshot(forSave = true).lines
        assertTrue("识别出的文字一个都不丢，短英文也保留", lines.any { it.text == "I" && it.speakerId == null })
        val kept = lines.single { it.text == "那我们下次再说" }
        assertEquals(80.0, kept.start, 1e-9)
        assertTrue(lines.all { it.start < 1e6 && it.end < 1e6 })
    }

    /** 录音途中实时文字照常显示（排在最后，界面不显示时间）。 */
    @Test fun liveTextStillShownWhileRecording() {
        val r = MeetingReducer()
        r.receive(ev("type" to "partial", "segment" to "seg-1", "text" to "I"))
        assertEquals(listOf("I"), r.snapshot().lines.map { it.text })
    }

    @Test fun sameSpotRecognisedWithDifferentWordsIsNotKeptTwice() {
        assertEquals("", Coverage.remainder("我负责前台签到，需要提前半小时到。", listOf("我负责钱财，先造。", "需要提前半小时到。")))
    }

    @Test fun aShortSentenceOfItsOwnIsNotTreatedAsSubstitution() {
        // 别人插的一句短话自成一句（前面是句号），即使已认领的那句在对应位置也有几个字没对上，也不能当成「换了字」丢掉
        assertEquals("我也同意。", Coverage.remainder("这个方案可以。我也同意。", listOf("这个方案可以，对对对对。")))
    }

    @Test fun othersWordsBetweenOneSpeakersSentencesAreStillKept() {
        assertEquals("我先说两句。…我补充一下。", Coverage.remainder("开始吧。我先说两句。好的。我补充一下。", "开始吧。好的。"))
        // 对应位置长度差得多：不是换字，是别人的话
        assertEquals("前台签到", Coverage.remainder("我负责前台签到", "我负责了"))
    }

    @Test fun clockShowsDashesForMissingTime() {
        assertEquals("--:--", MeetingReducer.clock(Double.MAX_VALUE))
        assertEquals("01:25", MeetingReducer.clock(85.2))
    }
}
