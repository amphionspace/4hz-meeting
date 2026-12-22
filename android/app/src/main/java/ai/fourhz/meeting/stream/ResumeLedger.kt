package ai.fourhz.meeting.stream

/**
 * 断线续接（实时协议 v2）的记账，只有状态、不碰网络，便于单测。
 * - 音频按 seq 从 1 连续编号；服务端 audio_ack 之前一直留着，重连后只补发 seq 大于已确认的部分。缓存有上限，满了就不再收
 *   （不能跳号，也不能补假静音），由调用方停止转写并标记不完整。
 * - 应用事件带 event_seq：只应用比已应用的大的，重连后服务端回放的旧事件（包括重放的 ready）跳过。
 */
internal class ResumeLedger(private val maxBytes: Long = MAX_BYTES) {
    private val unacked = ArrayDeque<Pair<Long, ByteArray>>()
    private var bytes = 0L

    /** 最后一帧的 seq；还没有音频时为 0。 */
    var lastSeq = 0L
        private set
    var acked = 0L
        private set
    var lastEvent = 0L
        private set

    val allAcked get() = unacked.isEmpty()
    val pendingBytes get() = bytes

    /** 收下一帧，返回它的 seq；缓存满了返回 null。 */
    fun add(pcm: ByteArray): Long? {
        if (bytes + pcm.size > maxBytes) return null
        lastSeq++
        unacked.addLast(lastSeq to pcm)
        bytes += pcm.size
        return lastSeq
    }

    fun ack(seq: Long) {
        if (seq <= acked) return
        acked = minOf(seq, lastSeq)
        while (unacked.isNotEmpty() && unacked.first().first <= acked) bytes -= unacked.removeFirst().second.size
    }

    /** seq 大于 [sent] 的第一帧（下一帧该发的）。 */
    fun after(sent: Long): Pair<Long, ByteArray>? = unacked.firstOrNull { it.first > sent }

    /** 这个事件是否该应用；没有 event_seq 的（旧协议）都应用。 */
    fun accept(eventSeq: Long?): Boolean {
        if (eventSeq == null) return true
        if (eventSeq <= lastEvent) return false
        lastEvent = eventSeq
        return true
    }

    companion object {
        /** 约 5 分钟音频，和服务端的续接窗口一样长。 */
        const val MAX_BYTES = 1_500L * 6_400
    }
}
