package ai.fourhz.meeting.data

/**
 * 转写文字搜索，以及「一句话 → 录音里的一段」定位。纯函数，界面只负责展示。
 *
 * 匹配规则：忽略大小写和全角/半角（「ＡＢＣ」「abc」「Abc」相同），查询前后的空白去掉；按字面连续匹配，不分词。
 */
object TranscriptSearch {
    /** 一句话里的命中：[line] 是句子在 [Meeting.lines] 里的位置，[ranges] 是命中的字符区间。 */
    data class Hit(val line: Int, val ranges: List<IntRange>)

    data class MeetingHits(val meeting: Meeting, val hits: List<Hit>)

    /** 录音里的一段，单位秒。 */
    data class Segment(val start: Double, val end: Double)

    /** 单句播放前后各留一点，避免切掉句首句尾的字。 */
    const val PAD_SECONDS = 0.3

    /** 结束时间缺失或不可信（等于开始）时，至少播这么长。 */
    const val MIN_SECONDS = 1.5

    private fun fold(c: Char): Char {
        val half = when (c) {
            in '\uFF01'..'\uFF5E' -> c - 0xFEE0
            '\u3000' -> ' '
            else -> c
        }
        return half.lowercaseChar()
    }

    /** [text] 里所有不重叠的 [query] 位置。查询为空时没有命中。 */
    fun ranges(text: String, query: String): List<IntRange> {
        val q = query.trim().map(::fold)
        if (q.isEmpty() || text.length < q.size) return emptyList()
        val t = text.map(::fold)
        val out = mutableListOf<IntRange>()
        var i = 0
        while (i <= t.size - q.size) {
            var k = 0
            while (k < q.size && t[i + k] == q[k]) k++
            if (k == q.size) { out += i until i + q.size; i += q.size } else i++
        }
        return out
    }

    /** 一场会议里命中的句子，按时间顺序。 */
    fun find(lines: List<SavedLine>, query: String): List<Hit> =
        lines.mapIndexedNotNull { i, l -> ranges(l.text, query).takeIf { it.isNotEmpty() }?.let { Hit(i, it) } }

    /** 所有会议里命中的句子；没有命中的会议不返回。保持传入的会议顺序（列表通常已按时间倒序）。 */
    fun search(meetings: List<Meeting>, query: String): List<MeetingHits> =
        if (query.isBlank()) emptyList()
        else meetings.mapNotNull { m -> find(m.lines, query).takeIf { it.isNotEmpty() }?.let { MeetingHits(m, it) } }

    /**
     * 这句话在录音里的一段（含前后余量，并限制在录音长度内）。
     * 时间不可用（负数、非有限值、超出录音）时返回 null，界面就不提供单句播放。
     * [duration] 不知道时传 0，不做上限裁剪。
     */
    fun segment(line: SavedLine, duration: Double): Segment? {
        val start = line.start
        if (!start.isFinite() || start < 0 || (duration > 0 && start >= duration)) return null
        val end = if (line.end.isFinite() && line.end > start) line.end else start + MIN_SECONDS
        val from = (start - PAD_SECONDS).coerceAtLeast(0.0)
        val to = (maxOf(end, start + MIN_SECONDS) + PAD_SECONDS).let { if (duration > 0) it.coerceAtMost(duration) else it }
        return Segment(from, to)
    }

    /**
     * 搜索结果里展示的一小段原文：命中处前后各留 [context] 个字，截断处加省略号。
     * 返回的文字和命中区间（已换算到片段内）。
     */
    fun snippet(text: String, hit: IntRange, context: Int = 16): Pair<String, IntRange> {
        val from = (hit.first - context).coerceAtLeast(0)
        val to = (hit.last + 1 + context).coerceAtMost(text.length)
        val head = if (from > 0) "…" else ""
        val tail = if (to < text.length) "…" else ""
        val shift = head.length - from
        return head + text.substring(from, to) + tail to (hit.first + shift)..(hit.last + shift)
    }
}
