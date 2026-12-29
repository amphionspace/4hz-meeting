package ai.fourhz.meeting.data

/** Indices always refer to the saved transcript, including cross-meeting search hits. */
internal class PlaybackTimeline(lines: List<SavedLine>, reference: List<SavedLine> = emptyList()) {
    val order: List<Int>
    val timed: List<SavedLine>
    val shared: Set<Int>

    init {
        val windows = lines.indices.groupBy { lines[it].start to lines[it].end }
        val adjusted = lines.toMutableList()
        val grouped = mutableSetOf<Int>()
        val old = reference.filter { it.end > it.start && it.text.isNotBlank() }.sortedBy { it.start }
        var first = 0
        for ((range, indices) in windows.entries.sortedBy { it.key.first }) {
            val (start, end) = range
            if (indices.size < 2 || end <= start) continue
            while (first < old.size && old[first].end <= start) first++
            val nearby = old.subList(first, old.size).takeWhile { it.start < end }.filter { it.end > start }
            val matches = indices.map { i -> match(lines[i], nearby) }
            // Only reorder when every speaker has a distinct time anchor in the same recording.
            if (matches.any { it == null } || matches.map { it?.start }.distinct().size != indices.size) {
                grouped.addAll(indices)
            } else {
                // 旧稿可能把相邻发言并入同一行。恢复出的时间段只延续到下一条的起点。
                val turns = indices.zip(matches.filterNotNull()).sortedBy { it.second.start }
                turns.forEachIndexed { n, (index, turn) ->
                    val until = turns.getOrNull(n + 1)?.second?.start ?: end
                    adjusted[index] = turn.copy(end = minOf(turn.end, until))
                }
            }
        }
        timed = adjusted
        order = timed.indices.sortedBy { timed[it].start }
        shared = grouped
    }

    fun active(seconds: Double, selected: Int?): Int? {
        if (selected != null && selected in timed.indices) {
            val row = timed[selected]
            if (seconds >= row.start && seconds < row.end) return selected
        }
        var left = 0
        var right = order.size
        while (left < right) {
            val mid = (left + right) / 2
            if (timed[order[mid]].start <= seconds) left = mid + 1 else right = mid
        }
        var i = left - 1
        if (i < 0) return null
        val start = timed[order[i]].start
        while (i > 0 && timed[order[i - 1]].start == start) i--
        while (i < left) {
            val index = order[i++]
            val row = timed[index]
            if (row.end <= start || seconds < row.end) return index
        }
        return null
    }

    // 同窗内缺少逐句时间。顺播标出整个时段，点按则只标出用户选择的行。
    fun highlighted(index: Int, active: Int?, selected: Int?): Boolean {
        if (active == null) return false
        if (index == active) return true
        if (active == selected || active !in shared || index !in shared) return false
        return timed[index].start == timed[active].start && timed[index].end == timed[active].end
    }

    private fun match(line: SavedLine, nearby: List<SavedLine>): SavedLine? {
        if (nearby.isEmpty()) return null
        val text = line.text.filter(Char::isLetterOrDigit).lowercase()
        val anchors = nearby.filter { old ->
            val key = old.text.filter(Char::isLetterOrDigit).lowercase()
            val length = minOf(text.length, key.length)
            // 窗口边界可能截掉前后半句。连续长片段仍可定位同一份录音中的发言。
            length >= 4 && (key.windowed(4).count { it in text } * 2 >= length - 3 ||
                key.windowed(7).any { it in text })
        }
        val first = anchors.firstOrNull() ?: return null
        return line.copy(start = maxOf(line.start, first.start), end = minOf(line.end, anchors.maxOf { it.end }))
    }
}
