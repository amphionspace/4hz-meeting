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

    @Test fun tappingASharedLineDoesNotClaimTheOtherSpeakersAreSilent() {
        val timeline = PlaybackTimeline(group)
        fun highlights(at: Double, selected: Int?) = group.indices.filter {
            timeline.highlighted(it, timeline.active(at, selected))
        }
        assertEquals(listOf(0, 1, 2), highlights(6.0, null))
        assertEquals(listOf(0, 1, 2), highlights(17.0, 2))
        assertEquals(listOf(3), highlights(20.0, 2))
        assertTrue(highlights(40.0, 2).isEmpty())
    }

    @Test fun usesOnlyCurrentTranscriptTimesAndPreservesSourceIndices() {
        val lines = listOf(group.last(), group[1], group[0], group[2])
        val timeline = PlaybackTimeline(lines)
        assertEquals(listOf(1, 2, 3, 0), timeline.order)
        assertEquals(setOf(1, 2, 3), timeline.shared)
        assertEquals(1, timeline.active(6.0, null))
        assertEquals(1, timeline.active(17.0, null))
        assertEquals(0, timeline.active(20.0, null))
    }

    @Test fun tappingAnotherSharedLineDuringPlaybackDoesNotRewind() {
        val timeline = PlaybackTimeline(group)
        assertNull(timeline.seekOnTap(1, 6.0))
        assertNull(timeline.seekOnTap(2, 19.999))
        assertEquals(0.0, timeline.seekOnTap(2, 20.0))
        assertEquals(0.0, timeline.seekOnTap(1, null))
        assertEquals(20.0, timeline.seekOnTap(3, 6.0))
        assertEquals(20.0, timeline.seekOnTap(3, 24.0))
    }

    @Test fun preciseTimesInCurrentTranscriptAreUsedDirectly() {
        val lines = listOf(
            group[0].copy(start = 6.2, end = 16.4),
            group[1].copy(start = 0.7, end = 4.5),
            group[2].copy(start = 17.2)
        )
        val timeline = PlaybackTimeline(lines)
        assertTrue(timeline.shared.isEmpty())
        assertEquals(listOf(1, 0, 2), timeline.order)
        assertEquals(1, timeline.active(0.7, null))
        assertNull(timeline.active(5.0, null))
        assertEquals(0, timeline.active(6.2, null))
        assertEquals(2, timeline.active(17.2, null))
    }

    @Test fun singleLinePlaybackDoesNotPadIntoTheNextTurn() {
        val lines = listOf(
            SavedLine("a", 142.56, 146.12, "散会"),
            SavedLine("b", 137.96, 142.44, "SDK"),
            SavedLine("a", 93.21, 99.97, "打样")
        )
        val timeline = PlaybackTimeline(lines)
        assertEquals(142.44, timeline.segment(1, 146.66)!!.end, 0.001)
        assertEquals(100.27, timeline.segment(2, 146.66)!!.end, 0.001)
        assertEquals(146.42, timeline.segment(0, 146.66)!!.end, 0.001)
    }

    @Test fun preciseOverlappingSpeechLeavesSelectionAtItsEnd() {
        val t = PlaybackTimeline(listOf(SavedLine("a", 1.0, 3.0, "yes"), SavedLine("b", 2.0, 4.0, "ok")))
        assertEquals(0, t.active(2.5, 0))
        assertEquals(1, t.active(3.0, 0))
        assertNull(t.active(4.0, 1))
    }
}
