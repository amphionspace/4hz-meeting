import Foundation

struct VoiceError: Error, LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

enum VoiceSample {
    /// 每段注册样本的长度：6 秒 16 kHz PCM16。
    static let clipBytes = 192_000
    static let minBytes = 160_000

    private static func u32(_ d: Data, _ at: Int) -> Int { d.withUnsafeBytes { Int(UInt32(littleEndian: $0.loadUnaligned(fromByteOffset: at, as: UInt32.self))) } }
    private static func u16(_ d: Data, _ at: Int) -> Int { d.withUnsafeBytes { Int(UInt16(littleEndian: $0.loadUnaligned(fromByteOffset: at, as: UInt16.self))) } }

    /// 解析服务返回的单声道 PCM16 WAV（可能含附加块或使用 48 kHz）；不到 [minSeconds] 秒返回 nil，最多取 10 秒。
    static func reference(_ encoded: String, minSeconds: Int) -> Data? {
        guard let bytes = Data(base64Encoded: encoded), bytes.count >= 12,
              u32(bytes, 0) == 0x46464952, u32(bytes, 8) == 0x45564157 else { return nil }
        var pos = 12
        var rate = 0
        while bytes.count - pos >= 8 {
            let type = u32(bytes, pos), size = u32(bytes, pos + 4)
            let start = pos + 8
            if size > bytes.count - start { return nil }
            if type == 0x20746d66 { // fmt
                if size < 16 || u16(bytes, start) != 1 || u16(bytes, start + 2) != 1 { return nil }
                rate = u32(bytes, start + 4)
                if !(8000...192000).contains(rate) || u16(bytes, start + 14) != 16 { return nil }
            } else if type == 0x61746164 { // data
                if rate == 0 || size < minSeconds * rate * 2 { return nil }
                let n = min(size, 20 * rate)
                return Wav.header(dataBytes: n, rate: rate) + bytes.subdata(in: start..<(start + n))
            }
            pos = start + size + size % 2
        }
        return nil
    }

    /// 从会议录音里取属于这个人的片段，跳过和别人重叠的时间。
    static func meeting(audio: URL, lines: [SavedLine], speaker: String, minSeconds: Int = 5, maxSeconds: Int = 10) -> Data? {
        guard !speaker.isEmpty, let handle = try? FileHandle(forReadingFrom: audio) else { return nil }
        defer { try? handle.close() }
        let header = audio.pathExtension == "pcm" ? 0 : 44
        let total = Int((try? handle.seekToEnd()) ?? 0) - header
        let sorted = lines.stableSorted { $0.start < $1.start }
        let limit = maxSeconds * 32000
        var pcm = Data()
        var end = 0
        for line in sorted {
            if line.speakerId != speaker || line.end <= line.start { continue }
            if sorted.contains(where: { $0.speakerId != speaker && $0.start < line.end && $0.end > line.start }) { continue }
            let start = max(end, Int(line.start * 16000) * 2)
            end = min(total, Int(line.end * 16000) * 2)
            if end <= start { end = start; continue }
            let length = min(end - start, limit - pcm.count)
            try? handle.seek(toOffset: UInt64(header + start))
            pcm.append(handle.readData(ofLength: length))
            if pcm.count >= limit { break }
        }
        if pcm.count < minSeconds * 32000 { return nil }
        return Wav.wrap(pcm)
    }

    /// 将本应用的 16 kHz WAV 拆成互不重叠的 5–6 秒片段（最多 3 段）。
    static func split(_ wav: Data) -> [Data] {
        let count = min(3, max(0, (wav.count - 44) / minBytes))
        if count == 0 { return [] }
        let size = min(clipBytes, (wav.count - 44) / count / 2 * 2)
        return (0..<count).map { i in
            let start = 44 + i * size
            return Wav.header(dataBytes: size) + wav.subdata(in: start..<(start + size))
        }
    }

    /// 0–1 的音量（按 -60 dB 到 0 dB 线性映射），给录音电平条用。
    static func level(_ frame: Data) -> Float {
        let count = frame.count / 2
        if count == 0 { return 0 }
        var sum = 0.0
        frame.withUnsafeBytes { raw in
            for i in 0..<count { let v = Double(Int16(littleEndian: raw.loadUnaligned(fromByteOffset: i * 2, as: Int16.self))); sum += v * v }
        }
        let rms = (sum / Double(count)).squareRoot() / 32768
        let db = 20 * log10(max(rms, 1e-6))
        return Float(min(1, max(0, (db + 60) / 60)))
    }

    /// 把录到的 PCM 切成 6 秒一段；末尾不足 6 秒但够 5 秒的也算一段。
    static func clips(_ pcm: Data) -> [Data] {
        var out: [Data] = []
        var start = 0
        while pcm.count - start >= minBytes {
            let size = min(clipBytes, (pcm.count - start) / 2 * 2)
            out.append(Wav.header(dataBytes: size) + pcm.subdata(in: start..<(start + size)))
            start += size
        }
        return out
    }

    /// 注册录音的控制：界面改 paused 暂停 / 继续，finish 提前结束并保留已录的整段。
    final class Control: @unchecked Sendable {
        private let lock = NSLock()
        private var _paused = false, _finish = false, _cancel = false
        var paused: Bool { get { lock.withLock { _paused } } set { lock.withLock { _paused = newValue } } }
        var finish: Bool { get { lock.withLock { _finish } } set { lock.withLock { _finish = newValue } } }
        var cancel: Bool { get { lock.withLock { _cancel } } set { lock.withLock { _cancel = newValue } } }
    }

    /// 用麦克风录 [need] 段（每段 6 秒），连续录、可暂停。暂停时照常读麦克风但不保存。
    /// [onFrame] 收到已录秒数和当前音量。放弃时返回空；少于 5 秒就结束时抛错。
    static func record(_ source: AudioSource, need: Int, control: Control, onFrame: (Double, Float) -> Void) throws -> [Data] {
        defer { source.close() }
        var pcm = Data()
        let limit = need * clipBytes
        while !control.cancel && !control.finish && pcm.count < limit {
            let frame = source.read()
            if frame.isEmpty { break }
            if !control.paused { pcm.append(frame.prefix(limit - pcm.count)) }
            onFrame(Double(pcm.count) / 32000, control.paused ? 0 : level(frame))
        }
        if control.cancel { return [] }
        let result = clips(pcm)
        if result.isEmpty { throw VoiceError(String(localized: "录到的不到 5 秒，这段没有保存，请再录一次")) }
        return result
    }

    /// 从导入的音频里取注册样本：最多 18 秒，切成 3 段。
    static func read(_ source: AudioSource) throws -> [Data] {
        defer { source.close() }
        var pcm = Data()
        let limit = 576_000
        while pcm.count < limit {
            let frame = source.read()
            if frame.isEmpty { break }
            pcm.append(frame.prefix(limit - pcm.count))
        }
        if pcm.count < minBytes { throw VoiceError(String(localized: "有效录音不足 5 秒，请重新录制或选择其他音频")) }
        return split(Wav.wrap(pcm))
    }
}
