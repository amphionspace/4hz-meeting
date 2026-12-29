package ai.fourhz.meeting.data

/** Indices always refer to the saved transcript, including cross-meeting search hits. */
internal class PlaybackTimeline(private val timed: List<SavedLine>) {
    val order = timed.indices.sortedBy { timed[it].start }
    val shared = timed.indices.groupBy { timed[it].start to timed[it].end }
        .filter { (range, indices) -> indices.size > 1 && range.second > range.first }
        .values.flatten().toSet()

    /** 正在回听同一时段时，切换发言无需把音频倒回段首。 */
    fun seekOnTap(index: Int, playingAt: Double?): Double? {
        val line = timed[index]
        if (index in shared && playingAt != null && playingAt >= line.start && playingAt < line.end) {
            return null
        }
        return line.start
    }

    /** 单句播放的尾部余量不能带出下一句。真实重叠的发言保留自身的结束时间。 */
    fun segment(index: Int, duration: Double): TranscriptSearch.Segment? {
        val line = timed.getOrNull(index) ?: return null
        val clip = TranscriptSearch.segment(line, duration) ?: return null
        val next = order.asSequence().map { timed[it].start }.firstOrNull { it > line.start }
            ?: return clip
        if (next > clip.end) return clip
        val end = if (line.end.isFinite() && line.end > line.start) line.end else next
        return clip.copy(end = minOf(end, clip.end))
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

    // 点击只能指定回听时段。同段内没有独立时间的发言应一起标出。
    fun highlighted(index: Int, active: Int?): Boolean {
        if (active == null) return false
        if (index == active) return true
        if (active !in shared || index !in shared) return false
        return timed[index].start == timed[active].start && timed[index].end == timed[active].end
    }
}
