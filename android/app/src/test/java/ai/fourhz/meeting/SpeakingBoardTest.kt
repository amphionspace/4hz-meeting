package ai.fourhz.meeting

import ai.fourhz.meeting.stream.Line
import ai.fourhz.meeting.ui.SpeakingBoard
import ai.fourhz.meeting.ui.SpeakingBoard.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakingBoardTest {
    private fun line(key: String, text: String, partial: Boolean) = Line(key, "a", "s1", 1.0, 2.0, text, partial = partial, preliminary = false)

    @Test fun finalLingersThenMovesToTranscript() {
        val b = SpeakingBoard()
        assertEquals(State.DRAFT, b.update(listOf(line("a:s1", "大家好", true)), 0).single().state)
        val r = b.update(listOf(line("a:s1", "大家好，今天开会。", false)), 100).single()
        assertEquals(State.SETTLED, r.state); assertEquals("大家好，今天开会。", r.line.text)
        assertEquals(setOf("a:s1"), b.holding()) // 停留期间转写列表不显示
        assertEquals(900L, b.nextChange())
        assertTrue(b.update(listOf(line("a:s1", "大家好，今天开会。", false)), 900).isEmpty())
        assertTrue(b.holding().isEmpty())
    }

    @Test fun withdrawnDraftFadesOut() {
        val b = SpeakingBoard()
        b.update(listOf(line("live:s1", "嗯", true)), 0)
        assertEquals(State.WITHDRAWN, b.update(emptyList(), 50).single().state)
        assertTrue(b.holding().isEmpty())
        assertEquals(1, b.update(emptyList(), 500).size)
        assertTrue(b.update(emptyList(), 550).isEmpty())
    }

    @Test fun finalsThatWereNeverDraftsGoStraightToTranscript() {
        val b = SpeakingBoard()
        assertTrue(b.update(listOf(line("a:s1", "定稿", false)), 0).isEmpty())
        assertTrue(b.holding().isEmpty())
    }
}
