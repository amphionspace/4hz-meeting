package ai.fourhz.meeting.service

import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.stream.Line

/** 同窗两人的文字若共享一整句，单列一次留待回听，不凭列表顺序决定属于谁。 */
internal fun reviewImport(fresh: List<Line>, previous: List<SavedLine>): List<Line> {
    val check = Lang.pick("【待核对】", "[Check] ")
    val reviewed = fresh.groupBy { it.start to it.end }.values
        .flatMap { reviewWindow(it, check) }.toMutableList()

    // 只补明显缺失的短句。粗粒度整窗旧稿、零散字词和局部改写都不拼进新稿。
    if (previous.isNotEmpty()) {
        val ordered = fresh.sortedBy { it.start }
        var first = 0
        for ((index, old) in previous.sortedBy { it.start }.withIndex()) {
            if (old.end - old.start !in 0.1..8.0) continue
            val text = old.text.removePrefix("【待核对】").removePrefix("[Check] ").trim()
            val key = text.filter { it.isLetterOrDigit() }.lowercase()
            if (key.length < 3 || (key.all { it.code < 128 } && text.none { it.isWhitespace() })) continue
            while (first < ordered.size && ordered[first].end < old.start - 0.5) first++
            val pairs = key.windowed(2)
            val near = ordered.subList(first, ordered.size).asSequence().takeWhile { it.start <= old.end + 0.5 }
                .filter { it.end >= old.start - 0.5 }
                .map { it.text.filter { c -> c.isLetterOrDigit() }.lowercase() }
            if (near.any { candidate -> pairs.count { it in candidate } * 2 >= pairs.size }) continue
            reviewed += Line("previous:$index", null, "previous:$index", old.start, old.end,
                check + text, partial = false, preliminary = false)
        }
    }
    return reviewed.sortedBy { it.start }
}

// 标点断句可能随目标说话人变化。只在完整句边界匹配，保留前缀中的否定词。
private fun duplicateStart(text: String, phrase: String): Int? {
    var cursor = text.lastIndex
    for (letter in phrase.reversed()) {
        while (cursor >= 0 && !text[cursor].isLetterOrDigit()) cursor--
        if (cursor < 0 || !text[cursor].equals(letter, ignoreCase = true)) return null
        cursor--
    }
    val prefix = text.substring(0, cursor + 1).trimEnd()
    return prefix.length.takeIf { prefix.isEmpty() || prefix.last() in sentenceEnds }
}

private fun reviewWindow(window: List<Line>, check: String): List<Line> {
    if (window.size == 1) return window
    val lines = window.toMutableList()
    for ((index, line) in window.withIndex()) {
        if (lines[index] != line || line.speakerId == null) continue
        val phrase = line.text.filter { it.isLetterOrDigit() }
        if (phrase.length < 6) continue
        for ((otherIndex, other) in lines.withIndex()) {
            if (other.speakerId == null || other.speakerId == line.speakerId) continue
            val cut = duplicateStart(other.text, phrase) ?: continue
            lines[otherIndex] = other.copy(text = other.text.take(cut))
            lines[index] = line.copy(speakerId = null, text = check + line.text)
        }
    }
    return lines.filter { it.text.isNotBlank() }
}

private val sentenceEnds = setOf('。', '！', '？', '.', '!', '?')
