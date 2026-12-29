package ai.fourhz.meeting.service

import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.stream.Line
import org.junit.Assert.*
import org.junit.Test

class ImportReviewTest {
    private fun line(id: String, text: String, start: Double = 0.0) =
        Line(id, id, id, start, start + 20, text, partial = false, preliminary = false)

    @Test fun keepsOnlyMissingShortTurnsWithOriginalTimes() {
        val old = listOf("开始吧", "我先说两句", "预算够吗", "我没问题", "那就这样定了")
            .mapIndexed { i, text -> SavedLine("old", i.toDouble(), i + 0.8, text) }
        val result = reviewImport(listOf(line("a", "开始吧。那就加快进度。")), old)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), result.drop(1).map { it.start })
        assertTrue(result.drop(1).all { it.speakerId == null && it.text.startsWith("【待核对】") })
    }

    @Test fun conflictingSuffixKeptOnceWithoutChoosingASpeaker() {
        val phrase = "对对对，下午客户多。"
        val result = reviewImport(listOf(line("a", "谁回答？对对对。下午客户多。"), line("b", phrase), line("c", phrase, 20.0)), emptyList())
        assertEquals(listOf("谁回答？", "【待核对】$phrase", phrase), result.map { it.text })
        assertEquals(listOf("a", null, "c"), result.map { it.speakerId })
    }

    @Test fun preservesDifferentMeaningsAndShortReplies() {
        val lines = listOf(line("a", "不建议增加采购预算。"), line("b", "建议增加采购预算。"), line("c", "好的。"), line("d", "好的。"))
        assertEquals(lines, reviewImport(lines, emptyList()))
    }
}
