package ai.fourhz.meeting.data

import ai.fourhz.meeting.summary.MeetingSummary
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class MeetingMemory(val meeting: Meeting, val summaries: List<MeetingSummary>)

enum class MemoryScope(val label: String) {
    ALL("全部"), TRANSCRIPT("发言"), SUMMARY("总结"), TITLE("标题")
}

data class MemoryQuery(
    val text: String = "",
    val scope: MemoryScope = MemoryScope.ALL,
    val speaker: String? = null,
    val days: Int = 0,
) {
    val terms = text.trim().split(Regex("\\s+")).filter(String::isNotEmpty).distinct()
    val empty get() = terms.isEmpty() && days == 0 && speaker == null && scope == MemoryScope.ALL
}

data class MemoryHit(
    val meeting: Meeting,
    val excerpt: String,
    val lineIndex: Int? = null,
    val summary: MeetingSummary? = null,
)

private val markdown = Regex("(?m)^#{1,6} +|\\*\\*")

private fun excerpt(source: String, terms: List<String>): String {
    val match = terms.map { source.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
    val start = (match - 22).coerceAtLeast(0)
    val end = (start + 100).coerceAtMost(source.length)
    return (if (start > 0) "…" else "") + source.substring(start, end).replace(markdown, "").replace('\n', ' ') +
        (if (end < source.length) "…" else "")
}

/** 多个词必须在同一条记录内命中，允许把发言人姓名和原话组合查询。 */
suspend fun searchMemories(
    memories: List<MeetingMemory>,
    query: MemoryQuery,
    today: LocalDate = LocalDate.now(),
): List<MemoryHit> {
    if (query.empty) return emptyList()
    val since = today.minusDays(query.days.toLong() - 1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val hits = mutableListOf<MemoryHit>()
    val context = currentCoroutineContext()
    fun matches(text: String, name: String = "") = query.terms.all {
        text.contains(it, ignoreCase = true) || name.contains(it, ignoreCase = true)
    }
    for ((meeting, summaries) in memories) {
        context.ensureActive()
        if (query.days > 0 && meeting.createdAt < since) continue
        val all = query.scope == MemoryScope.ALL
        val dateOnly = all && query.terms.isEmpty() && query.speaker == null
        if (query.speaker == null && (all || query.scope == MemoryScope.TITLE) && matches(meeting.title)) {
            hits += MemoryHit(meeting, meeting.title)
        }
        if (dateOnly) continue
        if (query.speaker == null && (all || query.scope == MemoryScope.SUMMARY)) {
            for (summary in summaries) {
                if (matches(summary.text, summary.templateName)) {
                    hits += MemoryHit(meeting, excerpt(summary.text, query.terms), summary = summary)
                }
            }
        }
        if (all || query.scope == MemoryScope.TRANSCRIPT) {
            val names = meeting.speakers.associate { it.id to it.name }
            meeting.lines.forEachIndexed { index, line ->
                context.ensureActive()
                val name = names[line.speakerId] ?: "未确认说话人"
                if ((query.speaker == null || query.speaker == name) && matches(line.text, name)) {
                    hits += MemoryHit(meeting, excerpt(line.text, query.terms), lineIndex = index)
                }
            }
        }
    }
    return hits
}
