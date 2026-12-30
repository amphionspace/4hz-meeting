import AVFoundation
import Foundation

/// 100 ms 的 16 kHz 单声道 PCM16。
let frameBytes = 3200

enum AudioFailure: Error { case micUnavailable, micDenied, unreadable, tooLong, tooShort }

/// 音频来源：每次读出最多一帧（100 ms）16 kHz 单声道 PCM16；返回 0 表示结束。
protocol AudioSource: AnyObject {
    /// 导入文件的总时长；麦克风为 nil。
    var totalSeconds: Double? { get }
    func read() -> Data
    func close()
}

/// 16 kHz 单声道 Int16 的目标格式。
let speechFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16000, channels: 1, interleaved: true)!

/// 麦克风：AVAudioEngine 的输入按硬件格式送来，这里换成 16 kHz 单声道，攒成 100 ms 一帧。
/// 来电、Siri 等打断后自动恢复；换耳机等导致的格式变化会重新接上。
final class MicSource: AudioSource {
    let totalSeconds: Double? = nil
    private let engine = AVAudioEngine()
    private let cond = NSCondition()
    private var buffer = Data()
    private var closed = false
    private var converter: AVAudioConverter?
    private var observers: [NSObjectProtocol] = []
    /// 收音设备名和变化提示（断开、切回），给界面显示。
    var onRoute: ((String, String?) -> Void)?

    init() throws {
        let session = AVAudioSession.sharedInstance()
        guard AVAudioApplication.shared.recordPermission == .granted else { throw AudioFailure.micDenied }
        do {
            try session.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetoothHFP])
            try session.setActive(true)
        } catch { throw AudioFailure.micUnavailable }
        try start()
        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: nil) { [weak self] note in
            guard let self, let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  AVAudioSession.InterruptionType(rawValue: raw) == .ended else { return }
            try? AVAudioSession.sharedInstance().setActive(true)
            try? self.restart()
        })
        observers.append(center.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: nil) { [weak self] _ in
            try? self?.restart()
        })
        observers.append(center.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: nil) { [weak self] note in
            guard let self else { return }
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init)
            let notice: String? = reason == .oldDeviceUnavailable ? String(localized: "收音设备断开了，已换回「\(self.inputName)」") : nil
            self.onRoute?(self.inputName, notice)
        })
    }

    /// 内置麦克风统一叫「手机麦克风」（系统给的名字随机型和模拟器变化）；外接设备用系统名字。
    var inputName: String {
        guard let port = AVAudioSession.sharedInstance().currentRoute.inputs.first, port.portType != .builtInMic else { return String(localized: "手机麦克风") }
        return port.portName
    }

    private func start() throws {
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        guard format.sampleRate > 0, format.channelCount > 0 else { throw AudioFailure.micUnavailable }
        converter = AVAudioConverter(from: format, to: speechFormat)
        input.installTap(onBus: 0, bufferSize: 4096, format: format) { [weak self] buf, _ in self?.convert(buf) }
        engine.prepare()
        do { try engine.start() } catch { input.removeTap(onBus: 0); throw AudioFailure.micUnavailable }
    }

    private func restart() throws {
        cond.lock(); let done = closed; cond.unlock()
        if done { return }
        engine.stop()
        engine.inputNode.removeTap(onBus: 0)
        try start()
    }

    private func convert(_ buf: AVAudioPCMBuffer) {
        guard let converter else { return }
        let capacity = AVAudioFrameCount(Double(buf.frameLength) * 16000 / buf.format.sampleRate) + 32
        guard let out = AVAudioPCMBuffer(pcmFormat: speechFormat, frameCapacity: capacity) else { return }
        var fed = false
        var error: NSError?
        converter.convert(to: out, error: &error) { _, status in
            if fed { status.pointee = .noDataNow; return nil }
            fed = true; status.pointee = .haveData; return buf
        }
        guard error == nil, out.frameLength > 0, let p = out.int16ChannelData else { return }
        let data = Data(bytes: p[0], count: Int(out.frameLength) * 2)
        cond.lock(); buffer.append(data); cond.signal(); cond.unlock()
    }

    func read() -> Data {
        cond.lock(); defer { cond.unlock() }
        while buffer.count < frameBytes && !closed { cond.wait(until: Date().addingTimeInterval(0.5)) }
        if closed && buffer.count < frameBytes { return Data() }
        let frame = buffer.prefix(frameBytes)
        buffer.removeFirst(frameBytes)
        return Data(frame)
    }

    func close() {
        cond.lock(); closed = true; cond.broadcast(); cond.unlock()
        observers.forEach(NotificationCenter.default.removeObserver)
        observers = []
        engine.stop()
        engine.inputNode.removeTap(onBus: 0)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

/// 导入的音频文件（wav、m4a、mp3、aac、caf…），边读边换成 16 kHz 单声道。
final class FileSource: AudioSource {
    let totalSeconds: Double?
    private let file: AVAudioFile
    private let converter: AVAudioConverter
    private var pending = Data()
    private var ended = false

    static let maxSeconds = 4.0 * 3600

    init(url: URL) throws {
        do { file = try AVAudioFile(forReading: url) } catch { throw AudioFailure.unreadable }
        let seconds = Double(file.length) / file.processingFormat.sampleRate
        if seconds > Self.maxSeconds { throw AudioFailure.tooLong }
        if seconds < 1 { throw AudioFailure.tooShort }
        totalSeconds = seconds
        guard let c = AVAudioConverter(from: file.processingFormat, to: speechFormat) else { throw AudioFailure.unreadable }
        converter = c
    }

    func read() -> Data {
        while pending.count < frameBytes && !ended { decodeMore() }
        let n = min(frameBytes, pending.count)
        if n == 0 { return Data() }
        let frame = pending.prefix(n)
        pending.removeFirst(n)
        return Data(frame)
    }

    private func decodeMore() {
        guard let out = AVAudioPCMBuffer(pcmFormat: speechFormat, frameCapacity: 16000) else { ended = true; return }
        var error: NSError?
        let format = file.processingFormat
        let status = converter.convert(to: out, error: &error) { [file] count, status in
            guard let buf = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: count) else { status.pointee = .endOfStream; return nil }
            do { try file.read(into: buf, frameCount: count) } catch { status.pointee = .endOfStream; return nil }
            if buf.frameLength == 0 { status.pointee = .endOfStream; return nil }
            status.pointee = .haveData
            return buf
        }
        if out.frameLength > 0, let p = out.int16ChannelData { pending.append(Data(bytes: p[0], count: Int(out.frameLength) * 2)) }
        if error != nil || status == .endOfStream || status == .error || out.frameLength == 0 { ended = true }
    }

    func close() {}
}
