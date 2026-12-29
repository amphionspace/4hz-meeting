package ai.fourhz.meeting.stream

import org.json.JSONArray

/** 一段内的回听位置和有多次识别证据的文字。收到轮次后即可释放整段累积暂稿。 */
internal data class ReviewTurn(
    val speaker: String?,
    val start: Double,
    val end: Double,
    val text: String? = null,
    val boundary: String? = null,
    val plainBoundary: String? = null,
)

internal fun normalized(text: String) = text.filter { it.isLetterOrDigit() }.lowercase()

/** 按有效字符计数，保留定稿原有标点、大小写和空格。 */
private fun cutAfter(text: String, prefix: String): Int? {
    if (!normalized(text).startsWith(prefix)) return null
    var count = 0
    for (i in text.indices) {
        if (!text[i].isLetterOrDigit()) continue
        if (count == prefix.length) return i
        count++
    }
    return null
}

internal fun reviewTurns(list: JSONArray, drafts: List<Line>, confirmed: Map<String, String>): List<ReviewTurn> {
    val turns = (0 until list.length()).map { index ->
        val item = list.getJSONObject(index)
        val start = item.optDouble("start")
        val end = item.optDouble("end")
        if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start) return emptyList()
        ReviewTurn(item.optString("speaker_id").takeUnless { it.isBlank() || it == "null" }, start, end)
    }
    if (turns.zipWithNext().any { (a, b) -> a.start > b.start }) return emptyList()

    // partial 从段首累积，只有上一轮的结尾可以精确对齐时才从中截取后续发言。
    val ends = turns.mapIndexed { index, turn ->
        val next = turns.getOrNull(index + 1)?.start ?: Double.POSITIVE_INFINITY
        drafts.lastOrNull { it.end > turn.start && it.end <= minOf(turn.end + 0.25, next) }
            ?.takeIf { turn.end - it.end <= 0.8 }
    }
    return turns.mapIndexed { index, turn ->
        val prev = turns.getOrNull(index - 1)
        val next = turns.getOrNull(index + 1)
        if ((prev != null && prev.end > turn.start) || (next != null && next.start < turn.end)) return@mapIndexed turn
        val last = ends[index]
        val stable = when {
            last == null -> null
            index == 0 -> confirmedText(turn, last, drafts, confirmed, "")
            else -> ends[index - 1]?.let { confirmedText(turn, last, drafts, confirmed, normalized(it.text)) }
        }
        if (index != 0 || next == null) return@mapIndexed turn.copy(text = stable)

        // 第一个暂稿有时在换人后才到。候选人暂稿反复出现且与原文前缀一致时，可用于拆分定稿。
        val repeated = confirmed[turn.speaker]?.takeIf { prefix ->
            drafts.any { normalized(it.text).startsWith(prefix) }
        }
        // 无归属的两轮快问快答：识别会延迟到下一人开口之后。只拿句末靠近换人的原文
        // 与定稿里的断句比对，用来分开回听，不用它改动有明确归属的定稿。
        val plainBoundary = drafts.lastOrNull {
            it.end >= turn.end - 0.3 && it.end <= minOf(turn.end + 0.8, next.start + 0.35) &&
                it.text.trimEnd().lastOrNull() in sentenceEnds && meaningful(it.text) >= 3
        }
        turn.copy(text = stable, boundary = stable?.let(::normalized) ?: repeated,
            plainBoundary = plainBoundary?.let { normalized(it.text) })
    }
}

internal val sentenceEnds = "。！？.!?".toSet()
private val breaks = sentenceEnds + "，；,;".toSet()

// 短句要在不同时间看到同一句，或由该人的稳定暂稿佐证。切分后续轮次还需验证前一轮断句。
private fun confirmedText(
    turn: ReviewTurn,
    last: Line,
    drafts: List<Line>,
    confirmed: Map<String, String>,
    prior: String,
): String? {
    val text = if (prior.isEmpty()) last.text else {
        val cut = cutAfter(last.text, prior) ?: return null
        if (last.text.take(cut).trimEnd().lastOrNull() !in breaks) return null
        last.text.drop(cut)
    }
    if (meaningful(text) < 3) return null
    val full = normalized(last.text)
    val repeated = drafts.any {
        it.end != last.end && it.end > turn.start && normalized(it.text).startsWith(full)
    }
    return text.takeIf { repeated || confirmed[turn.speaker] == normalized(text) }
}

/** 只调整收尾快照。分人修订、合并或重放后始终从服务端原始行重新推导。 */
internal fun reconcileTurns(
    turns: List<ReviewTurn>,
    lines: List<Line>,
    mark: String,
    firstFinished: Boolean,
): List<Line> {
    if (turns.size < 2 || lines.any { it.partial || it.failed }) return lines
    val first = turns[0]
    val second = turns[1]
    val plain = lines.singleOrNull { it.speakerId == null }
    val overlapping = turns.zipWithNext().any { (a, b) -> a.end > b.start }
    if (overlapping && plain != null && lines.size > 1) {
        val unknown = turns.singleOrNull { it.speaker == null }
        return lines.map { line ->
            if (line != plain) line else line.copy(text = mark + line.text,
                start = unknown?.start ?: line.start, end = unknown?.end ?: line.end)
        }
    }
    if (overlapping || (first.speaker != null && first.speaker == second.speaker)) return lines
    val unassigned = plain != null && lines.size == 1 && turns.size == 2
    val prefix = (if (unassigned) first.plainBoundary ?: first.boundary else first.boundary) ?: return lines
    val target = if (unassigned) {
        plain ?: return lines
    } else {
        val id = first.speaker ?: return lines
        if (!firstFinished || lines.any { it.speakerId == id } || second.speaker == null || plain != null) return lines
        lines.singleOrNull { it.speakerId == second.speaker } ?: return lines
    }
    val cut = cutAfter(target.text, prefix) ?: return lines
    val leading = target.text.take(cut).trimEnd()
    val rest = target.text.drop(cut)
    if (leading.lastOrNull() !in breaks || meaningful(rest) < 2) return lines
    val before = target.copy(key = "review:split:${target.segment}", speakerId = null,
        start = first.start, end = first.end, text = if (unassigned) leading else mark + leading)
    val after = target.copy(start = second.start, end = second.end, text = rest)
    return lines - target + before + after
}

/** 定稿只保留句首时只补稳定的尾部。替换字、近似匹配不能用来重写原句。 */
internal fun missingTail(draft: String, final: String): String? {
    val prefix = normalized(final)
    if (prefix.length < 3) return null
    val cut = cutAfter(draft, prefix) ?: return null
    return draft.drop(cut).takeIf { meaningful(it) >= 3 }
}
