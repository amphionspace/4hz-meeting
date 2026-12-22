package ai.fourhz.meeting

import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.MeetingStatus
import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.data.TranscriptSearch
import ai.fourhz.meeting.data.TranscriptSearch.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptSearchTest {
    private fun line(text: String, start: Double = 0.0, end: Double = start + 2) = SavedLine("a", start, end, text)
    private fun meeting(id: String, vararg lines: SavedLine) =
        Meeting(id, id, 0, 60.0, MeetingStatus.COMPLETE, null, false, emptyList(), lines.toList())

    @Test fun ignoresCaseAndFullWidth() {
        assertEquals(listOf(3..5), TranscriptSearch.ranges("我们 ＡＰＰ 上线", "app"))
        assertEquals(listOf(0..2), TranscriptSearch.ranges("App上线", " ａｐｐ "))
    }

    @Test fun findsEveryNonOverlappingHit() {
        assertEquals(listOf(0..1, 2..3), TranscriptSearch.ranges("预算预算算", "预算"))
        assertEquals(listOf(0..1, 2..3), TranscriptSearch.ranges("aaaa", "aa"))
    }

    @Test fun blankQueryFindsNothing() {
        assertTrue(TranscriptSearch.ranges("任何文字", "  ").isEmpty())
        assertTrue(TranscriptSearch.search(listOf(meeting("m", line("预算"))), " ").isEmpty())
    }

    @Test fun findReturnsLineIndexesInOrder() {
        val lines = listOf(line("季度预算"), line("别的"), line("预算再议"))
        assertEquals(listOf(0, 2), TranscriptSearch.find(lines, "预算").map { it.line })
    }

    @Test fun searchKeepsMeetingOrderAndSkipsMisses() {
        val result = TranscriptSearch.search(listOf(meeting("new", line("预算")), meeting("none", line("天气")), meeting("old", line("预算"))), "预算")
        assertEquals(listOf("new", "old"), result.map { it.meeting.id })
    }

    @Test fun segmentPadsAndClamps() {
        assertEquals(Segment(9.7, 12.3), TranscriptSearch.segment(line("x", 10.0, 12.0), 60.0))
        // 开头不小于 0，结尾不超过录音
        assertEquals(Segment(0.0, 60.0), TranscriptSearch.segment(line("x", 0.1, 59.9), 60.0))
    }

    @Test fun segmentHasMinimumLengthWhenEndIsMissing() {
        val s = TranscriptSearch.segment(line("x", 5.0, 5.001), 60.0)!!
        assertEquals(4.7, s.start, 1e-9)
        assertEquals(6.8, s.end, 1e-9)
    }

    @Test fun segmentRejectsUnusableTimes() {
        assertNull(TranscriptSearch.segment(line("x", Double.MAX_VALUE, Double.MAX_VALUE), 60.0))
        assertNull(TranscriptSearch.segment(line("x", -1.0, 1.0), 60.0))
        assertNull(TranscriptSearch.segment(line("x", 70.0, 72.0), 60.0))
        assertNull(TranscriptSearch.segment(line("x", Double.NaN, 1.0), 60.0))
    }

    @Test fun snippetKeepsContextAndShiftsRange() {
        val text = "0123456789预算ABCDEFGHIJ"
        val (s, r) = TranscriptSearch.snippet(text, 10..11, context = 3)
        assertEquals("…789预算ABC…", s)
        assertEquals("预算", s.substring(r))
        val (whole, r2) = TranscriptSearch.snippet("预算", 0..1)
        assertEquals("预算", whole)
        assertEquals(0..1, r2)
    }
}
