package ai.fourhz.meeting.service

import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.stream.Line
import ai.fourhz.meeting.stream.meaningful

/** 同窗两人的文字若共享一整句，单列一次留待回听，不凭列表顺序决定属于谁。 */
internal fun reviewImport(fresh: List<Line>, previous: List<SavedLine>): List<Line> {
    val check = Lang.pick("【待核对】", "[Check] ")
    val reviewed = mutableListOf<Line>()
    for (window in fresh.groupBy { it.start to it.end }.values) {
        val lines = window.toMutableList()
        for ((index, line) in window.withIndex()) {
            val phrase = line.text.trim()
            if (meaningful(phrase) < 6 || lines[index].text.isBlank()) continue
            val other = lines.indexOfFirst {
                it.speakerId != line.speakerId && it.text.endsWith(phrase) &&
                    (it.text == phrase || it.text.dropLast(phrase.length).trimEnd().lastOrNull() in sentenceEnds)
            }
            if (other < 0) continue
            lines[other] = lines[other].copy(text = lines[other].text.dropLast(phrase.length).trimEnd())
            lines[index] = line.copy(speakerId = null, text = check + phrase)
        }
        reviewed += lines.filter { it.text.isNotBlank() }
    }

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
                .map { it.text.filter { c -> c.isLetterOrDigit() }.lowercase() }
            if (near.any { candidate -> pairs.count { it in candidate } * 2 >= pairs.size }) continue
            reviewed += Line("previous:$index", null, "previous:$index", old.start, old.end,
                check + text, partial = false, preliminary = false)
        }
    }
    return reviewed.sortedBy { it.start }
}

private val sentenceEnds = setOf('。', '！', '？', '.', '!', '?')
