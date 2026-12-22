package ai.fourhz.meeting

import ai.fourhz.meeting.stream.Line
import ai.fourhz.meeting.ui.SpeakingBoard
import ai.fourhz.meeting.ui.SpeakingBoard.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakingBoardTest {
    private fun line(who: String?, seg: String, text: String, partial: Boolean, start: Double = 1.0) =
        Line(if (who == null) "live:$seg" else "$who:$seg", who, seg, start, start + 1, text, partial = partial, preliminary = false)

    @Test fun draftsShowWithoutANameThenFinalLingersWithIt() {
        val b = SpeakingBoard()
        val d = b.update(listOf(line("b", "s1", "大家好", true)), 0).single()
        assertEquals(State.DRAFT, d.state); assertNull(d.line.speakerId) // 候选人可能不对，暂稿不标人
        val r = b.update(listOf(line("a", "s1", "大家好，今天开会。", false)), 100).single()
        assertEquals(State.SETTLED, r.state); assertEquals("a", r.line.speakerId)
        assertEquals(setOf("a:s1"), b.holding())
        assertEquals(900L, b.nextChange())
        assertTrue(b.update(listOf(line("a", "s1", "大家好，今天开会。", false)), 900).isEmpty())
        assertTrue(b.holding().isEmpty())
    }

    @Test fun candidateDraftsOfOneSegmentShowOnce() {
        val b = SpeakingBoard()
        val rows = b.update(listOf(line("a", "s1", "剩下载录音", true), line("b", "s1", "剩下长录音和断线", true)), 0)
        assertEquals("剩下长录音和断线", rows.single().line.text)
    }

    @Test fun draftAlreadyCoveredByAFinalIsNotRepeated() {
        val b = SpeakingBoard()
        b.update(listOf(line("a", "s1", "好的", true), line("b", "s1", "好的", true)), 0)
        // a 定稿了，b 的同一句暂稿还没撤：只显示一次（定稿停在「正在说」）
        val rows = b.update(listOf(line("a", "s1", "好的。", false), line("b", "s1", "好的", true)), 50)
        assertEquals(State.SETTLED, rows.single().state)
    }

    @Test fun finalAlreadyInTheListIsNotPulledBack() {
        val b = SpeakingBoard()
        b.update(listOf(line("a", "s1", "第一句。", false, 1.0), line(null, "s1", "还有", true, 3.0)), 0)
        val rows = b.update(listOf(line("a", "s1", "第一句。", false, 1.0)), 50)
        assertEquals(State.WITHDRAWN, rows.single().state)
        assertTrue(b.holding().isEmpty())
    }

    @Test fun withdrawnDraftFadesOut() {
        val b = SpeakingBoard()
        b.update(listOf(line(null, "s1", "嗯", true)), 0)
        assertEquals(State.WITHDRAWN, b.update(emptyList(), 50).single().state)
        assertEquals(1, b.update(emptyList(), 500).size)
        assertTrue(b.update(emptyList(), 550).isEmpty())
    }

    @Test fun finalsThatWereNeverDraftsGoStraightToTranscript() {
        val b = SpeakingBoard()
        assertTrue(b.update(listOf(line("a", "s1", "定稿", false)), 0).isEmpty())
        assertTrue(b.holding().isEmpty())
    }
}
