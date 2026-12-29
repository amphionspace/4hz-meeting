package ai.fourhz.meeting

import ai.fourhz.meeting.data.PlaybackTimeline
import ai.fourhz.meeting.data.SavedLine
import org.junit.Assert.*
import org.junit.Test

class PlaybackTimelineTest {
    private val group = listOf(
        SavedLine("a", 0.0, 20.0, "我这边先同步硬件现状。"),
        SavedLine("b", 0.0, 20.0, "今天对齐方案，先确认核心需求。"),
        SavedLine("c", 0.0, 20.0, "这点我也留意到了。"),
        SavedLine("b", 20.0, 40.0, "后面继续")
    )

    @Test fun sharedTimeKeepsClickedRowAndAdvancesOnlyAtBoundary() {
        val timeline = PlaybackTimeline(group)
        assertEquals(setOf(0, 1, 2), timeline.shared)
        assertEquals(0, timeline.active(0.0, null))
        for (index in 0..2) {
            assertEquals(index, timeline.active(0.0, index))
            assertEquals(index, timeline.active(19.999, index))
            assertEquals(3, timeline.active(20.0, index))
        }
        assertNull(timeline.active(40.0, null))
    }

    @Test fun exactRecordingRecoversOrderWithoutRewritingTextOrIdentity() {
        val previous = listOf(
            SavedLine("x", 0.7, 4.5, "今天对齐方案先确认核心需求"),
            SavedLine("y", 6.2, 16.4, "好，我这边先同步硬件现状"),
            SavedLine("z", 17.2, 24.7, "这点我也留意到了，APP")
        )
        val t = PlaybackTimeline(group, previous)
        assertEquals(listOf(1, 0, 2, 3), t.order)
        assertEquals(1, t.active(1.0, null))
        assertNull(t.active(5.0, null))
        assertEquals(0, t.active(7.0, null))
        assertEquals(20.0, t.timed[2].end, 0.0)
        assertEquals(group.map { it.text }, t.timed.map { it.text })
        assertEquals(group.map { it.speakerId }, t.timed.map { it.speakerId })
        assertEquals(group, PlaybackTimeline(group, previous.dropLast(1)).timed)
    }

    @Test fun preciseOverlappingSpeechLeavesSelectionAtItsEnd() {
        val t = PlaybackTimeline(listOf(SavedLine("a", 1.0, 3.0, "yes"), SavedLine("b", 2.0, 4.0, "ok")))
        assertEquals(0, t.active(2.5, 0))
        assertEquals(1, t.active(3.0, 0))
        assertNull(t.active(4.0, 1))
    }
}
