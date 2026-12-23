import Foundation

/// 断线续接（实时协议 v2）的记账，只有状态、不碰网络，便于单测。
/// - 音频按 seq 从 1 连续编号；服务端 audio_ack 之前一直留着，重连后只补发 seq 大于已确认的部分。缓存有上限，满了就不再收
///   （不能跳号，也不能补假静音），由调用方停止转写并标记不完整。
/// - 应用事件带 event_seq：只应用比已应用的大的，重连后服务端回放的旧事件（包括重放的 ready）跳过。
struct ResumeLedger {
    /// 约 5 分钟音频，和服务端的续接窗口一样长。
    static let maxBytesDefault = 1_500 * 6_400

    private let maxBytes: Int
    private var unacked: [(seq: Int64, pcm: Data)] = []
    private(set) var pendingBytes = 0
    /// 最后一帧的 seq；还没有音频时为 0。
    private(set) var lastSeq: Int64 = 0
    private(set) var acked: Int64 = 0
    private(set) var lastEvent: Int64 = 0

    init(maxBytes: Int = ResumeLedger.maxBytesDefault) { self.maxBytes = maxBytes }

    var allAcked: Bool { unacked.isEmpty }

    /// 收下一帧，返回它的 seq；缓存满了返回 nil。
    mutating func add(_ pcm: Data) -> Int64? {
        if pendingBytes + pcm.count > maxBytes { return nil }
        lastSeq += 1
        unacked.append((lastSeq, pcm))
        pendingBytes += pcm.count
        return lastSeq
    }

    mutating func ack(_ seq: Int64) {
        if seq <= acked { return }
        acked = min(seq, lastSeq)
        while let first = unacked.first, first.seq <= acked {
            pendingBytes -= first.pcm.count
            unacked.removeFirst()
        }
    }

    /// seq 大于 [sent] 的第一帧（下一帧该发的）。
    func after(_ sent: Int64) -> (seq: Int64, pcm: Data)? { unacked.first { $0.seq > sent } }

    /// 这个事件是否该应用；没有 event_seq 的都应用。
    mutating func accept(_ eventSeq: Int64?) -> Bool {
        guard let eventSeq else { return true }
        if eventSeq <= lastEvent { return false }
        lastEvent = eventSeq
        return true
    }
}
