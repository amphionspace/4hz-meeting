import Foundation

/// 会中按识别名单认人：服务端给的注册音频逐步变长，只提交足够长的片段，未命中时等更长的样本再试；
/// 会后对还没比对过的人从录音里切样本再比一次。
final class VoiceMatcher: @unchecked Sendable {
    private let api: Voiceprints
    private let selected: [String: String]
    private let report: (String, String?, Bool) -> Void
    private let lock = NSLock()
    private var jobs: [String: Task<Void, Never>] = [:]
    private var lengths: [String: Int] = [:]
    private var matched = Set<String>()
    private var finishing = false

    init(api: Voiceprints, selected: [String: String], report: @escaping (String, String?, Bool) -> Void) {
        self.api = api; self.selected = selected; self.report = report
    }

    func offer(_ id: String, _ encoded: String) {
        lock.lock(); defer { lock.unlock() }
        if finishing || matched.contains(id) || encoded.isEmpty { return }
        guard let sample = VoiceSample.reference(encoded, minSeconds: 3) else { return }
        let length = lengths[id] ?? 0
        if length > 0 && sample.count < length + 32000 { return }
        lengths[id] = sample.count
        let previous = jobs[id]
        jobs[id] = Task { [weak self] in
            await previous?.value
            guard let self, !self.lock.withLock({ self.matched.contains(id) }) else { return }
            await self.identify(id, sample)
        }
    }

    private func identify(_ id: String, _ sample: Data) async {
        do {
            let name = try await api.identify(sample, candidates: selected)
            if Task.isCancelled { return }
            if name != nil { _ = lock.withLock { matched.insert(id) } }
            report(id, name, false)
        } catch {
            if !Task.isCancelled { report(id, nil, true) }
        }
    }

    /// 会后补比对，最多等 8 秒。[offset]：录音文件比服务时间多出的开头秒数。
    func finish(audio: URL, snapshot: MeetingSnapshot, skip: Bool, offset: Double) {
        if skip { cancelAll(); return }
        let pending: [Task<Void, Never>] = lock.withLock {
            finishing = true
            let lines = snapshot.lines.filter { !$0.failed && !$0.partial }
                .map { SavedLine(speakerId: $0.speakerId ?? "", start: $0.start + offset, end: $0.end + offset, text: $0.text) }
            for sp in snapshot.speakers where jobs[sp.id] == nil {
                jobs[sp.id] = Task { [weak self] in
                    guard let sample = VoiceSample.meeting(audio: audio, lines: lines, speaker: sp.id, minSeconds: 3) else { return }
                    await self?.identify(sp.id, sample)
                }
            }
            return Array(jobs.values)
        }
        let group = DispatchGroup()
        group.enter()
        Task { for t in pending { await t.value }; group.leave() }
        _ = group.wait(timeout: .now() + 8)
        cancelAll()
    }

    private func cancelAll() { lock.withLock { jobs.values.forEach { $0.cancel() } } }
}
