import Foundation
import Observation
import UIKit

enum Phase { case idle, live, finishing }

/// 转写这一路的状态，状态条按它显示文字（不只靠颜色）。
enum Transcribing { case connecting, on, reconnecting, pausedNetwork, serviceDown, authFailed, audioOnly }

struct LiveState {
    var phase: Phase = .idle
    var meetingId: String?
    var imported = false
    var importStage: ImportStage = .preparing
    var title = ""
    var elapsed = 0.0
    /// 导入文件的总时长。
    var total: Double?
    var transcribing: Transcribing = .connecting
    var snapshot: MeetingSnapshot?
    /// 结束后可以「不等了，先保存」。
    var canSkipWait = false
    /// 刚保存好的会议，界面跳到详情后清掉。
    var savedId: String?
    /// 没能开始的原因（麦克风被占用、文件读不出来），常驻显示直到用户关掉。
    var error: String?
    /// 用户在会中改的名字（只在本机，优先于服务端的名字）。
    var names: [String: String] = [:]
    var matchedNames: [String: String] = [:]
    var voiceError = false
    /// 实际在用的收音设备（麦克风会议才有）。
    var input: String?
    var inputNotice: String?
    /// 这场结束后要生成的总结（模板名）；nil 表示不总结。
    var summaryPlan: String?

    /// 界面显示的名字：默认名「说话人N」按界面语言显示。
    func name(_ s: Speaker) -> String { SpeakerNames.display(names[s.id] ?? matchedNames[s.id] ?? s.displayName) }
}

/// 一场会议（或一次导入）的全过程：音频来源 → 本地录音文件 + 转写服务 → 事件折叠 → 结束收尾 → 保存。
/// 同一时间只有一场，在后台线程里跑；界面只读 [state]（主线程）。
@Observable final class MeetingController: @unchecked Sendable {
    /// 主线程上的状态，给界面用。
    private(set) var state = LiveState()

    @ObservationIgnored private let settings: Settings
    @ObservationIgnored private let store: MeetingStore
    @ObservationIgnored private let lock = NSLock()
    @ObservationIgnored private var shadow = LiveState()
    @ObservationIgnored private var stopRequested = false
    @ObservationIgnored private var skipWait = false
    @ObservationIgnored private var client: StreamClient?
    @ObservationIgnored private var reducer = MeetingReducer()
    @ObservationIgnored private let reducerLock = NSLock()
    @ObservationIgnored private var recordingFile: URL?
    @ObservationIgnored private var audioOffset = 0.0
    @ObservationIgnored private var foreground = true
    /// 保存好之后调用（如自动生成总结），再通知界面跳转。
    @ObservationIgnored var onSaved: ((String, String?) -> Void)?

    init(settings: Settings, store: MeetingStore) { self.settings = settings; self.store = store }

    var busy: Bool { lock.withLock { shadow.phase != .idle } }

    private func publish(_ update: (inout LiveState) -> Void) {
        let copy: LiveState = lock.withLock { update(&shadow); return shadow }
        if Thread.isMainThread { state = copy } else { DispatchQueue.main.async { self.state = copy } }
    }

    private var current: LiveState { lock.withLock { shadow } }
    private func snapshot(forSave: Bool = false) -> MeetingSnapshot { reducerLock.withLock { reducer.snapshot(forSave: forSave) } }

    func requestStop() { lock.withLock { stopRequested = true } }
    func skipWaiting() { lock.withLock { skipWait = true } }
    func consumeSaved() { publish { $0.savedId = nil } }
    func clearError() { publish { $0.error = nil } }
    func report(_ message: String) { publish { $0.error = message } }
    func clearInputNotice() { publish { $0.inputNotice = nil } }
    func merge(from: String, into: String) { client?.merge(from: from, into: into) }
    func rename(_ speaker: String, _ name: String) {
        publish { $0.names[speaker] = String(name.trimmingCharacters(in: .whitespaces).prefix(20)) }
    }
    /// App 前后台切换：导入转写在后台不读文件（iOS 会挂起后台的 App），回来后接着推。
    func setForeground(_ active: Bool) {
        lock.withLock { foreground = active }
    }

    private var stopping: Bool { lock.withLock { stopRequested } }
    private var skipping: Bool { lock.withLock { skipWait } }
    private var isForeground: Bool { lock.withLock { foreground } }

    /// 会中给说话人注册声纹用的样本：从正在录的文件里切这个人的话，最多 18 秒切成 3 段。
    func registrationSamples(_ speaker: String) -> [Data] {
        guard let file = lock.withLock({ recordingFile }) else { return [] }
        let offset = lock.withLock { audioOffset }
        let lines = snapshot().lines.filter { !$0.failed && !$0.partial }
            .map { SavedLine(speakerId: $0.speakerId ?? "", start: $0.start + offset, end: $0.end + offset, text: $0.text) }
        return VoiceSample.meeting(audio: file, lines: lines, speaker: speaker, maxSeconds: 18).map(VoiceSample.split) ?? []
    }

    /// 开始一场会议或导入。[open] 在后台线程里调用（导入的文件在这一步打开）。
    func start(imported: Bool, title: String, summaryPlan: String?, previous: [SavedLine] = [], open: @escaping () throws -> AudioSource) {
        if busy { return }
        lock.withLock { stopRequested = false; skipWait = false }
        publish { $0 = LiveState(phase: .live, imported: imported, title: title, transcribing: settings.configured ? .connecting : .audioOnly, summaryPlan: summaryPlan) }
        // 设置在主线程上读好，后台线程不碰 Settings
        let config = Config(configured: settings.configured, url: settings.streamUrl, key: settings.apiKey, hotwords: settings.hotwords,
                            selected: settings.supportsVoices && settings.configured ? settings.voiceSelection : [:],
                            readySeconds: settings.readySeconds, voices: Voiceprints(settings: settings))
        let t = Thread { [self] in
            do {
                let source = try open()
                run(imported: imported, title: title, summaryPlan: summaryPlan, source: source, config: config, previous: previous)
            } catch {
                failed(error, imported: imported)
            }
        }
        t.name = "meeting"
        t.qualityOfService = .userInitiated
        t.start()
    }

    private func failed(_ error: Error, imported: Bool) {
        let message: String
        switch error as? AudioFailure {
        case .micDenied: message = String(localized: "没有麦克风权限。请在系统设置里允许「4Hz 会议」使用麦克风后再试")
        case .micUnavailable: message = String(localized: "麦克风正被其他应用使用，关掉它再试一次")
        case .tooLong: message = String(localized: "录音超过 4 小时，请先剪短再导入")
        case .tooShort: message = String(localized: "录音太短（不到 1 秒），换一个文件试试")
        default: message = imported ? String(localized: "这个文件读不出来，换一个试试") : String(localized: "没能开始录音，请再试一次")
        }
        client?.cancel(); client = nil
        publish { $0 = LiveState(error: message) }
    }

    private struct Config {
        let configured: Bool; let url: String; let key: String; let hotwords: [String]
        let selected: [String: String]; let readySeconds: Double; let voices: Voiceprints?
    }

    private func run(imported: Bool, title: String, summaryPlan: String?, source: AudioSource, config: Config, previous: [SavedLine]) {
        let configured = config.configured
        let streamUrl = config.url, apiKey = config.key, hotwords = config.hotwords
        let selected = config.selected
        reducerLock.withLock { reducer = MeetingReducer(readySeconds: config.readySeconds) }
        let id = UUID().uuidString
        let createdAt = Date()
        publish { $0.meetingId = id; $0.total = source.totalSeconds }
        if let mic = source as? MicSource {
            publish { $0.input = mic.inputName }
            mic.onRoute = { [weak self] label, notice in
                self?.publish { s in if s.phase == .live { s.input = label; if let notice { s.inputNotice = notice } } }
            }
        }

        let failure = Atomic<StreamFailure?>(nil)
        let audioAllowed = Atomic(false)
        let matcher: VoiceMatcher? = selected.isEmpty ? nil : config.voices.map { api in
            VoiceMatcher(api: api, selected: selected) { [weak self] speaker, name, failed in
                self?.publish { s in
                    guard s.meetingId == id else { return }
                    if failed { s.voiceError = true } else if let name { s.matchedNames[speaker] = name }
                }
            }
        }
        let stream: StreamClient? = configured && !imported ? StreamClient(url: streamUrl, key: apiKey, hotwords: hotwords, resumable: true,
            onEvent: { [weak self] event in
                guard let self else { return }
                let changed = self.reducerLock.withLock { self.reducer.receive(event) }
                if let matcher, event.str("type") == "enrollment" {
                    let speaker = event.str("speaker_id")
                    if !speaker.isEmpty { matcher.offer(speaker, event.str("wav_b64")) }
                }
                if !audioAllowed.value && event.str("type") == "ready" {
                    let ready = self.snapshot().readySeconds
                    DispatchQueue.main.async { self.settings.readySeconds = ready }
                    audioAllowed.value = true
                    self.publish { $0.transcribing = .on }
                }
                if changed {
                    let snap = self.snapshot()
                    self.publish { $0.snapshot = snap; if snap.gatewayClosed { $0.transcribing = .serviceDown } }
                }
            },
            onFailure: { [weak self] f in
                failure.value = f
                self?.publish {
                    switch f {
                    case .unauthorized: $0.transcribing = .authFailed
                    case .unreachable: $0.transcribing = audioAllowed.value ? .serviceDown : .audioOnly
                    case .closed: $0.transcribing = .serviceDown
                    }
                }
            },
            onClosed: { [weak self] in
                guard let self, !self.snapshot().done else { return }
                failure.value = .closed
                self.publish { $0.transcribing = .serviceDown }
            },
            onLink: { [weak self] lost in
                self?.publish { s in
                    if s.transcribing == .on || s.transcribing == .reconnecting { s.transcribing = lost ? .reconnecting : .on }
                }
            }) : nil
        client = stream
        stream?.connect()

        try? FileManager.default.createDirectory(at: store.dir(id), withIntermediateDirectories: true)
        let pcmURL = store.pcm(id)
        FileManager.default.createFile(atPath: pcmURL.path, contents: nil)
        let pcm = try? FileHandle(forWritingTo: pcmURL)
        lock.withLock { recordingFile = pcmURL; audioOffset = 0 }
        var pending: [Data] = [] // ready 之前只留最近 2 秒，丢掉的计入 audioOffset
        var frames = 0
        var base = Date()
        while imported || !stopping {
            let frame = source.read()
            if frame.isEmpty { break }
            pcm?.write(frame)
            frames += 1
            if let stream {
                if audioAllowed.value {
                    for p in pending { stream.sendAudio(p) }
                    pending.removeAll()
                    stream.sendAudio(frame)
                    if stream.isStalled && current.transcribing != .pausedNetwork { publish { $0.transcribing = .pausedNetwork } }
                } else {
                    // 丢最旧的而不是最新的：发出去的音频保持连续，和录音文件只差一个固定的开头
                    if pending.count >= 20 { pending.removeFirst(); lock.withLock { audioOffset += 0.1 } }
                    pending.append(frame)
                }
            }
            if !imported && frames % 2 == 0 { let e = Double(frames) * 0.1; publish { $0.elapsed = e } }
            // 调试时用文件模拟麦克风，按录音原速发送。
            if !imported && source.totalSeconds != nil {
                // 断线重连、App 在后台时先不读文件，恢复后从这里接着推
                if stream?.isReconnecting == true || !isForeground {
                    while (stream?.isReconnecting == true || !isForeground) && !stopping { Thread.sleep(forTimeInterval: 0.2) }
                }
                let due = base.addingTimeInterval(Double(frames) * 0.1)
                let wait = due.timeIntervalSinceNow
                if wait > 0 { Thread.sleep(forTimeInterval: wait) }
                else if wait < -1 { base = base.addingTimeInterval(-wait) } // 被挂起过：不一下子猛推
            }
        }
        try? pcm?.close()
        lock.withLock { recordingFile = nil }
        source.close()
        if imported {
            let duration = store.finishAudio(id)
            let draft = Meeting(id: id, title: title.isEmpty ? MeetingStore.defaultTitle(createdAt) : title,
                                createdAt: createdAt, durationSeconds: duration, status: .incomplete, reason: .interrupted,
                                imported: true, speakers: [], lines: [])
            do {
                try finishImport(draft, previous: previous, config: config, matcher: matcher, summaryPlan: summaryPlan)
            } catch {
                failed(error, imported: true)
            }
            return
        }
        let elapsed = Double(frames) * 0.1
        publish { $0.phase = .finishing; $0.elapsed = elapsed }
        let duration = store.finishAudio(id)

        // 收尾：发 stop，等 done，最多 180 秒；15 秒后允许「不等了」。
        var waited = false
        if let stream, audioAllowed.value, failure.value == nil, !snapshot().gatewayClosed, !stream.isStalled {
            stream.stop()
            let begin = Date()
            while !snapshot().done && failure.value == nil && !skipping && Date().timeIntervalSince(begin) < 180 {
                if Date().timeIntervalSince(begin) > 15 && !current.canSkipWait { publish { $0.canSkipWait = true } }
                Thread.sleep(forTimeInterval: 0.2)
            }
            waited = snapshot().done
        }
        stream?.cancel(); client = nil

        let snap = snapshot(forSave: true)
        let offset = lock.withLock { audioOffset }
        matcher?.finish(audio: store.audio(id), snapshot: snap, skip: skipping, offset: offset)
        let live = current
        let names = live.matchedNames.merging(live.names) { _, b in b }
        let speakers = snap.speakers.map { SavedSpeaker(id: $0.id, label: $0.label, name: names[$0.id].flatMap { $0.isEmpty ? nil : $0 } ?? $0.displayName) }
        // 保存所有已出字的行；没认出是谁的话记在「未确认说话人」（空编号）名下，一个字都不丢。
        let lines = snap.lines.filter { !$0.text.trimmingCharacters(in: .whitespaces).isEmpty && !$0.failed }
            .map { SavedLine(speakerId: $0.speakerId ?? "", start: $0.start + offset, end: $0.end + offset, text: $0.text) }
        let (status, reason): (MeetingStatus, IncompleteReason?) = {
            if !audioAllowed.value { return (.audioOnly, .notConnected) }
            if stream?.isStalled == true { return (.incomplete, .network) }
            if snap.gatewayClosed || failure.value != nil { return (.incomplete, .service) }
            if !waited { return (.incomplete, .notWaited) }
            return (.complete, nil)
        }()
        let meeting = Meeting(id: id, title: title.isEmpty ? MeetingStore.defaultTitle(createdAt) : title, createdAt: createdAt,
                              durationSeconds: duration, status: status, reason: reason, imported: imported, speakers: speakers, lines: lines)
        try? store.save(meeting)
        // 服务端给的注册音频原样存一份：会后注册声纹时录音里切不出样本就用它兜底。
        let raw: JSON = reducerLock.withLock {
            var e: JSON = [:]
            for (k, v) in reducer.enrollments.entries { e[k] = ["version": v.version, "speech": v.speech, "audio": v.audioBase64] }
            return ["profiles": reducer.profiles ?? [], "enrollments": e]
        }
        try? Data(Json.string(raw).utf8).write(to: store.dir(id).appendingPathComponent("speakers.json"), options: .atomic)
        DispatchQueue.main.async { [self] in
            onSaved?(id, summaryPlan)
            publish { $0 = LiveState(savedId: id) }
        }
    }
    private func finishImport(_ draft: Meeting, previous: [SavedLine], config: Config, matcher: VoiceMatcher?, summaryPlan: String?) throws {
        let id = draft.id
        let audio = store.audio(id)
        try store.save(draft)
        var meeting = draft
        let task = try RecordingTask(streamURL: config.url, key: config.key, wav: audio,
                                     stopping: { [self] in stopping },
                                     leavePending: { [self] in skipping }, stage: { [self] stage in
            publish { $0.importStage = stage }
        })
        do {
            guard !stopping else { throw RecordingFailure.cancelled }
            guard config.configured else { throw RecordingFailure.status(401) }
            guard draft.durationSeconds <= 10800 else { throw AudioFailure.tooLong }
            let result = try task.run()
            publish { $0.phase = .finishing; $0.importStage = .saving }
            var snap = result.snapshot
            snap.lines = reviewImport(snap.lines, previous: previous)
            for (speaker, sample) in result.references { matcher?.offer(speaker, sample) }
            matcher?.finish(audio: audio, snapshot: snap, skip: false, offset: 0)
            let names = current.matchedNames
            meeting.speakers = snap.speakers.map {
                SavedSpeaker(id: $0.id, label: $0.label, name: names[$0.id] ?? $0.displayName)
            }
            meeting.lines = snap.lines.map {
                SavedLine(speakerId: $0.speakerId ?? "", start: $0.start, end: $0.end, text: $0.text)
            }
            let refs = result.references.mapValues { ["audio": $0] }
            try? Data(Json.string(["enrollments": refs]).utf8).write(to: store.dir(id).appendingPathComponent("speakers.json"), options: .atomic)
            meeting.status = .complete
            meeting.reason = nil
        } catch RecordingFailure.pending {
            meeting.reason = stopping ? .cancelPending : .notWaited
        } catch RecordingFailure.cancelled {
            meeting.reason = .stoppedImport
        } catch RecordingFailure.status(401), RecordingFailure.status(403) {
            meeting.reason = .notConnected
        } catch is URLError {
            meeting.reason = .network
        } catch {
            meeting.reason = .service
        }
        try store.save(meeting)
        if meeting.status == .complete { task.completed() }
        let plan = meeting.lines.isEmpty ? nil : summaryPlan
        DispatchQueue.main.async { [self] in
            onSaved?(id, plan)
            publish { $0 = LiveState(savedId: id) }
        }
    }

}

/// 加锁的小盒子，给几个线程共用的标志。
final class Atomic<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var _value: T
    init(_ value: T) { _value = value }
    var value: T {
        get { lock.withLock { _value } }
        set { lock.withLock { _value = newValue } }
    }
}
