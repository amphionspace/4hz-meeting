package ai.fourhz.meeting

import ai.fourhz.meeting.data.*
import ai.fourhz.meeting.summary.MeetingSummary
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MemorySearchTest {
    private val today = LocalDate.of(2026, 12, 18)
    private val midnight = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val meeting = Meeting("m", "项目周会", midnight, 20.0, MeetingStatus.COMPLETE, null, false,
        listOf(SavedSpeaker("a", 1, "王欣")),
        listOf(SavedLine("a", 0.0, 3.0, "周四交付 Preview"), SavedLine("", 4.0, 6.0, "发票明天开")))
    private val summary = MeetingSummary("s", "待办", "model", "完成交付", midnight, false)
    private val data = listOf(MeetingMemory(meeting, listOf(summary)))

    @Test fun namesAndTermsMatchOneLine() = runBlocking {
        val hits = searchMemories(data, MemoryQuery("王欣   preview"), today)
        assertEquals(0, hits.single().lineIndex)
        assertTrue(searchMemories(data, MemoryQuery("王欣 发票"), today).isEmpty())
        assertEquals(1, searchMemories(data, MemoryQuery(speaker = "未确认说话人"), today).single().lineIndex)
    }

    @Test fun summaryAndTitleHaveSeparateDestinations() = runBlocking {
        val hits = searchMemories(data, MemoryQuery("交付"), today)
        assertEquals(2, hits.size)
        assertEquals("s", hits.first().summary?.id)
        assertEquals(0, hits.last().lineIndex)
        assertEquals(meeting, searchMemories(data, MemoryQuery("周会", MemoryScope.TITLE), today).single().meeting)
        assertTrue(searchMemories(data, MemoryQuery("周会", MemoryScope.SUMMARY), today).isEmpty())
    }

    @Test fun dateFilterUsesLocalMidnightAndReturnsOneHitPerMeeting() = runBlocking {
        val yesterday = MeetingMemory(meeting.copy(id = "old", createdAt = midnight - 1), emptyList())
        assertEquals(meeting, searchMemories(data + yesterday, MemoryQuery(days = 1), today).single().meeting)
        assertEquals(2, searchMemories(data + yesterday, MemoryQuery(days = 7), today).size)
    }

    @Test fun voiceServiceFollowsExactStreamEnvironment() {
        val test = "wss://solution.test.fourhz.cn/v1/multi-speaker-separation/realtime"
        val prod = test.replace(".test", "")
        assertEquals("https://api.test.fourhz.cn/v1/", StreamEndpoint.voiceRoot(test))
        assertEquals("https://api.fourhz.cn/v1/", StreamEndpoint.voiceRoot(prod))
        assertEquals("https://api.preview.fourhz.cn/v1/", StreamEndpoint.voiceRoot(test.replace(".test", ".preview")))
        assertNull(StreamEndpoint.voiceRoot(test.replace("fourhz.cn", "fourhz.cn.example.com")))
        assertEquals(prod, StreamEndpoint.resolve(test, prod))
        assertEquals(test, StreamEndpoint.resolve(test, prod, explicit = true))
        assertTrue(StreamEndpoint.allowed(test, prod))
    }

    @Test fun environmentMigrationPreservesCustomAddresses() {
        val preview = "wss://solution.preview.fourhz.cn/v1/multi-speaker-separation/realtime"
        val production = preview.replace(".preview", "")
        val custom = "wss://example.org/v1/stream"
        assertEquals(production, StreamEndpoint.resolve(preview, production))
        assertEquals(custom, StreamEndpoint.resolve(custom, preview))
        assertTrue(StreamEndpoint.realtime(production))
        assertTrue(StreamEndpoint.allowed(preview, production))
        assertFalse(StreamEndpoint.allowed("wss://user@example.org", preview))
    }
}
