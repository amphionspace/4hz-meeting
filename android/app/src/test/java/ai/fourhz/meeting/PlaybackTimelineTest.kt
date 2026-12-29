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

    @Test fun sharedPlaybackHighlightsTheWindowUntilUserPicksASpecificLine() {
        val timeline = PlaybackTimeline(group)
        fun highlights(at: Double, selected: Int?) = group.indices.filter {
            timeline.highlighted(it, timeline.active(at, selected), selected)
        }
        assertEquals(listOf(0, 1, 2), highlights(3.0, null))
        assertEquals(listOf(2), highlights(3.0, 2))
        assertEquals(listOf(3), highlights(20.0, 2))
        assertTrue(highlights(40.0, 2).isEmpty())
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

    @Test fun recoversChronologyWhenOneTurnIsSplitAcrossWindows() {
        val raw = listOf(
            SavedLine("A", 120.0, 140.0, "明白，第一版样品下周可以给到。"),
            SavedLine("B", 120.0, 140.0, "好，就定这个，还有可靠性测试。"),
            SavedLine("C", 120.0, 140.0, "采样格式收到，样品到了，我这边马上对接。")
        )
        val old = listOf(
            SavedLine("1", 121.0, 122.0, "好就定这个。"),
            SavedLine("1", 122.0, 130.0, "还有可靠性测试，后面打样。"),
            SavedLine("2", 132.0, 137.8, "明白，第一版样品下周可以给到。"),
            SavedLine("3", 138.0, 142.0, "到了我这边马上对接SDK先跑通文件获取流程。")
        )
        val t = PlaybackTimeline(raw, old)
        assertEquals(listOf(1, 0, 2), t.order)
        assertEquals(listOf(121.0, 132.0, 138.0), t.order.map { t.timed[it].start })
        assertEquals(140.0, t.timed[2].end, 0.0)
    }

    @Test fun recoveredSearchSegmentEndsAtNextTurnEvenWhenOldTranscriptOverlaps() {
        val window = listOf(
            SavedLine("a", 140.0, 146.6, "今天散会"),
            SavedLine("b", 140.0, 146.6, "SDK先跑通文件获取流程")
        )
        val reference = listOf(
            window[1].copy(start = 138.0),
            window[0].copy(start = 142.2)
        )
        val timeline = PlaybackTimeline(window, reference)
        assertEquals(142.2, timeline.timed[1].end, 0.0)
        assertEquals(0, timeline.active(142.3, 1))
        assertEquals(146.6, timeline.timed[0].end, 0.0)
    }

    @Test fun preciseOverlappingSpeechLeavesSelectionAtItsEnd() {
        val t = PlaybackTimeline(listOf(SavedLine("a", 1.0, 3.0, "yes"), SavedLine("b", 2.0, 4.0, "ok")))
        assertEquals(0, t.active(2.5, 0))
        assertEquals(1, t.active(3.0, 0))
        assertNull(t.active(4.0, 1))
    }
}
