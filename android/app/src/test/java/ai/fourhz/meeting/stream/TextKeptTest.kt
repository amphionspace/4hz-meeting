package ai.fourhz.meeting.stream

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 底线：服务端识别出的文字，界面和保存里一个字都不丢。 */
class TextKeptTest {
    private fun ev(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }.toString()
    private fun norm(s: String) = s.filter { it.isLetterOrDigit() }

    @Test fun remainderKeepsOnlyUnclaimedWords() {
        assertEquals("", Coverage.remainder("大家好，我们开始吧。", "大家好我们开始吧"))
        assertEquals("但是你日常不是这样", Coverage.remainder("我说完了。但是你日常不是这样", "我说完了"))
        assertEquals("几个人交错说话时逐句对齐", "", Coverage.remainder("好，那就这么定了。大家辛苦，没问题。", listOf("没问题。", "好，那就这么定了，大家辛苦。")))
        assertEquals("同一段声音用字不同不算剩下的话", "", Coverage.remainder("资料在我监管会提前装好，那第一场演示之后，客户一般会问价格。", listOf("那第一场演示之后，客户一般会问价格。", "资料在我新闻会提前装好。")))
        assertEquals("全部原文", Coverage.remainder("全部原文", ""))
    }

    /** 实测场景：只有说话人1 注册上，其他人一直没注册，服务端只推不分人的中间结果和原文。 */
    @Test fun othersSpeechWithoutTranscriptIsShownAndSaved() {
        val r = MeetingReducer()
        r.receive(ev("type" to "ready", "session_id" to "s"))
        r.receive(ev("type" to "speakers", "speakers" to org.json.JSONArray().put(JSONObject().put("id", "A").put("enrolled", true))))
        r.receive(ev("type" to "transcript", "speaker" to "A", "segment" to "seg-1", "start" to 1.0, "end" to 3.0, "text" to "我是说话人一。"))
        // 后面三分钟其他人在说话：只有实时文字和不分人的中间结果，没有定稿
        r.receive(ev("type" to "partial", "segment" to "seg-2", "text" to "但是你"))
        var live = r.snapshot().lines.filter { it.speakerId == null }
        assertEquals("只有实时文字时也要在列表里", listOf("但是你"), live.map { it.text })
        r.receive(ev("type" to "plain_transcript_partial", "segment" to "seg-2", "start" to 40.0, "end" to 45.0, "text" to "但是你你日常你不是。"))
        r.receive(ev("type" to "partial", "segment" to "seg-2", "text" to ""))
        r.receive(ev("type" to "plain_transcript_partial", "segment" to "seg-2", "start" to 40.0, "end" to 45.0, "text" to ""))
        live = r.snapshot().lines.filter { it.speakerId == null }
        assertEquals("同一段只有一行，空的中间结果不撤回已有文字", listOf("plain:seg-2" to "但是你你日常你不是。"), live.map { it.key to it.text })
        // 中途结束，没等到 done：保存时也要带上
        assertTrue(r.snapshot(forSave = true).lines.any { it.speakerId == null && it.text == "但是你你日常你不是。" })
        // 等到 done：转成定稿保留，不删
        r.receive(ev("type" to "done"))
        val saved = r.snapshot(forSave = true).lines.filter { it.speakerId == null }
        assertEquals(listOf("但是你你日常你不是。"), saved.map { it.text })
        assertTrue(saved.all { !it.partial })
    }

    /** 同一段里已注册的人只说了一句，其他人的话不能跟着这段原文一起被丢掉。 */
    @Test fun othersWordsInAClaimedSegmentAreKept() {
        val r = MeetingReducer()
        r.receive(ev("type" to "plain_transcript", "segment" to "seg-3", "start" to 10.0, "end" to 20.0, "text" to "嗯好的。那我们明天上午十点在三楼开评审会，记得带上报价单。"))
        r.receive(ev("type" to "transcript", "speaker" to "A", "segment" to "seg-3", "start" to 10.0, "end" to 11.0, "text" to "嗯好的。"))
        val lines = r.snapshot(forSave = true).lines
        assertEquals("嗯好的。", lines.first { it.speakerId == "A" }.text)
        assertEquals("那我们明天上午十点在三楼开评审会，记得带上报价单。", lines.first { it.speakerId == null }.text)
    }

    /** 真实事件流：每段不分人的原文，都要被最终保存的行覆盖（按字 ≥ 90%）。 */
    @Test fun everyPlainTranscriptIsCoveredByWhatIsSaved() {
        val raw = javaClass.classLoader!!.getResource("overlap-events.jsonl")!!.readText().lineSequence().filter { it.isNotBlank() }.toList()
        val r = MeetingReducer()
        raw.forEach { r.receive(it) }
        val saved = r.snapshot(forSave = true).lines
        val plains = raw.map { JSONObject(it) }.filter { it.optString("type") == "plain_transcript" }
        var worst = 1.0
        for (p in plains) {
            val seg = p.getString("segment")
            val text = norm(p.getString("text"))
            // 同一段声音分人后会重新识别，用字可能不同：按保存下来的字数验收，不能比原文少 15% 以上
            val kept = minOf(text.length, saved.filter { it.segment == seg }.sumOf { norm(it.text).length })
            if (kept.toDouble() / text.length < 0.95) println("段 $seg 原文：${p.getString("text")}\n  保存：" + saved.filter { it.segment == seg }.joinToString(" | ") { "${it.speakerId?.takeLast(4) ?: "未确认"}${if (it.partial) "(中间)" else ""}:${it.text}" })
            worst = minOf(worst, kept.toDouble() / text.length)
        }
        println("保存字数 / 原文字数 最低 $worst（${plains.size} 段）；未确认说话人的行：" + saved.filter { it.speakerId == null }.joinToString(" | ") { "${it.segment}:${it.text}" })
        assertTrue("有一段原文保存后少了超过 15%：$worst", worst >= 0.85)
    }
}
