import Foundation

/// 会议转写状态。
enum MeetingStatus: String { case complete = "COMPLETE", incomplete = "INCOMPLETE", audioOnly = "AUDIO_ONLY" }

/// 转写不完整的原因，详情页按它说明。
enum IncompleteReason: String {
    case network = "NETWORK", service = "SERVICE", notWaited = "NOT_WAITED", stoppedImport = "STOPPED_IMPORT"
    case cancelPending = "CANCEL_PENDING"
    case interrupted = "INTERRUPTED", notConnected = "NOT_CONNECTED", background = "BACKGROUND"
}

struct SavedSpeaker: Equatable, Identifiable {
    let id: String; let label: Int; var name: String
    /// 名字为空时（旧数据或外部导入）按编号显示，不出现空白头像。存的默认名「说话人N」按界面语言显示，不改写存储。
    var display: String { name.trimmingCharacters(in: .whitespaces).isEmpty ? String(localized: "说话人 \(label)") : SpeakerNames.display(name) }
}
struct SavedLine: Equatable { var speakerId: String; var start: Double; var end: Double; var text: String }

struct Meeting: Identifiable, Equatable {
    let id: String
    var title: String
    var createdAt: Date
    var durationSeconds: Double
    var status: MeetingStatus
    var reason: IncompleteReason?
    var imported: Bool
    var speakers: [SavedSpeaker]
    var lines: [SavedLine]

    func speakerName(_ id: String) -> String { speakers.first { $0.id == id }?.display ?? MeetingReducer.unassigned }
    /// 存储里的名字（默认名保持「说话人N」标记），整理发给大模型的文字时用；名字为空时按编号，找不到时为「未确认说话人」。
    func rawSpeakerName(_ id: String) -> String {
        guard let s = speakers.first(where: { $0.id == id }) else { return SpeakerNames.unassignedMarker }
        return s.name.trimmingCharacters(in: .whitespaces).isEmpty ? "说话人 \(s.label)" : s.name
    }
    func label(_ id: String) -> Int? { speakers.first { $0.id == id }?.label }
}

/// 会议保存在应用沙盒：meetings/<id>/meeting.json + audio.wav（与 Android 同样的布局）。
/// 录音过程中写 audio.pcm（每帧落盘），结束时补上 WAV 头改名为 audio.wav；App 被杀后下次启动用 recoverInterrupted 找回。
final class MeetingStore {
    let root: URL
    private let fm = FileManager.default
    private let lock = NSLock()

    init(root: URL? = nil) {
        let base = root ?? fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("meetings", isDirectory: true)
        self.root = base
        try? fm.createDirectory(at: base, withIntermediateDirectories: true)
        // 会议录音不进 iCloud 备份（体积大，且包含他人的声音）
        var values = URLResourceValues(); values.isExcludedFromBackup = true
        var url = base; try? url.setResourceValues(values)
    }

    func dir(_ id: String) -> URL { root.appendingPathComponent(id, isDirectory: true) }
    func audio(_ id: String) -> URL { dir(id).appendingPathComponent("audio.wav") }
    func pcm(_ id: String) -> URL { dir(id).appendingPathComponent("audio.pcm") }

    func list() -> [Meeting] {
        let ids = (try? fm.contentsOfDirectory(atPath: root.path)) ?? []
        return ids.compactMap(load).sorted { $0.createdAt > $1.createdAt }
    }

    func load(_ id: String) -> Meeting? {
        guard let data = try? Data(contentsOf: dir(id).appendingPathComponent("meeting.json")),
              let j = (try? JSONSerialization.jsonObject(with: data)) as? JSON else { return nil }
        return Self.parse(j)
    }

    func save(_ meeting: Meeting) throws {
        let d = dir(meeting.id)
        try fm.createDirectory(at: d, withIntermediateDirectories: true)
        let data = try JSONSerialization.data(withJSONObject: Self.toJson(meeting))
        try data.write(to: d.appendingPathComponent("meeting.json"), options: .atomic)
    }

    func delete(_ id: String) { try? fm.removeItem(at: dir(id)) }

    /// 会议存下的各说话人注册音频（speakers.json 里的 enrollments）：编号 → base64 wav。
    func enrollments(_ id: String) -> [String: String] {
        guard let data = try? Data(contentsOf: dir(id).appendingPathComponent("speakers.json")),
              let j = (try? JSONSerialization.jsonObject(with: data)) as? JSON, let e = j.object("enrollments") else { return [:] }
        var out: [String: String] = [:]
        for (k, v) in e { if let a = (v as? JSON)?.str("audio"), !a.isEmpty { out[k] = a } }
        return out
    }

    // MARK: 总结单独存在 summaries.json：后台生成总结时不会和详情页改会议内容互相覆盖。

    func summaries(_ id: String) -> [MeetingSummary] {
        guard let data = try? Data(contentsOf: dir(id).appendingPathComponent("summaries.json")),
              let a = (try? JSONSerialization.jsonObject(with: data)) as? [JSON] else { return [] }
        return a.compactMap(MeetingSummary.parse).sorted { $0.createdAt > $1.createdAt }
    }

    func addSummary(_ id: String, _ summary: MeetingSummary) throws {
        lock.lock(); defer { lock.unlock() }
        try writeSummaries(id, summaries(id) + [summary])
    }

    func deleteSummary(_ id: String, _ summaryId: String) throws {
        lock.lock(); defer { lock.unlock() }
        try writeSummaries(id, summaries(id).filter { $0.id != summaryId })
    }

    private func writeSummaries(_ id: String, _ list: [MeetingSummary]) throws {
        guard fm.fileExists(atPath: dir(id).path) else { return }
        let data = try JSONSerialization.data(withJSONObject: list.map { $0.json })
        try data.write(to: dir(id).appendingPathComponent("summaries.json"), options: .atomic)
    }

    /// 把录音时写的 audio.pcm 补上 WAV 头，改名为 audio.wav。返回时长（秒）。
    @discardableResult func finishAudio(_ id: String) -> Double {
        let pcmURL = pcm(id), wavURL = audio(id)
        guard fm.fileExists(atPath: pcmURL.path) else {
            let size = (try? fm.attributesOfItem(atPath: wavURL.path)[.size] as? Int) ?? 44
            return Double(max(0, size - 44)) / 32000
        }
        let size = (try? fm.attributesOfItem(atPath: pcmURL.path)[.size] as? Int) ?? 0
        fm.createFile(atPath: wavURL.path, contents: Wav.header(dataBytes: size))
        if let out = try? FileHandle(forWritingTo: wavURL), let input = try? FileHandle(forReadingFrom: pcmURL) {
            out.seekToEndOfFile()
            while true {
                let chunk = input.readData(ofLength: 1 << 20)
                if chunk.isEmpty { break }
                out.write(chunk)
            }
            try? out.close(); try? input.close()
        }
        try? fm.removeItem(at: pcmURL)
        return Double(size) / 32000
    }

    /// 上次 App 意外退出时留下的录音：补成会议（转写不完整），返回找回的会议。
    func recoverInterrupted() -> [Meeting] {
        let ids = (try? fm.contentsOfDirectory(atPath: root.path)) ?? []
        return ids.compactMap { id -> Meeting? in
            guard fm.fileExists(atPath: pcm(id).path) else { return nil }
            let existing = load(id)
            let modified = (try? fm.attributesOfItem(atPath: dir(id).path)[.modificationDate] as? Date) ?? Date()
            let duration = finishAudio(id)
            if duration < 1 && existing == nil { try? fm.removeItem(at: dir(id)); return nil }
            var m = existing ?? Meeting(id: id, title: Self.defaultTitle(modified), createdAt: modified, durationSeconds: duration,
                                        status: .incomplete, reason: .interrupted, imported: false, speakers: [], lines: [])
            m.durationSeconds = duration
            m.status = existing?.lines.isEmpty == false ? .incomplete : .audioOnly
            m.reason = .interrupted
            try? save(m)
            return m
        }
    }

    func clearAll() {
        for id in (try? fm.contentsOfDirectory(atPath: root.path)) ?? [] { try? fm.removeItem(at: dir(id)) }
    }

    /// 默认会议标题，按新建时的界面语言：「12月23日 14:05 的会议」/「Meeting, Dec 23 14:05」。已存的标题不改。
    static func defaultTitle(_ time: Date) -> String {
        let lang = AppLanguage.current
        let f = DateFormatter(); f.locale = lang.locale
        if lang == .en { f.setLocalizedDateFormatFromTemplate("MMMd HH:mm") } else { f.dateFormat = "M月d日 HH:mm" }
        let date = f.string(from: time)
        return String(localized: "\(date) 的会议")
    }

    static func toJson(_ m: Meeting) -> JSON {
        [
            "id": m.id, "title": m.title, "created_at": Int64(m.createdAt.timeIntervalSince1970 * 1000), "duration": m.durationSeconds,
            "status": m.status.rawValue, "reason": m.reason?.rawValue ?? NSNull(), "imported": m.imported,
            "speakers": m.speakers.map { ["id": $0.id, "label": $0.label, "name": $0.name] as JSON },
            "lines": m.lines.map { ["speaker": $0.speakerId, "start": $0.start, "end": $0.end, "text": $0.text] as JSON },
        ]
    }

    static func parse(_ j: JSON) -> Meeting? {
        guard let id = j["id"] as? String, let title = j["title"] as? String,
              let status = MeetingStatus(rawValue: j.str("status")) else { return nil }
        let speakers = (j.array("speakers") ?? []).compactMap { $0 as? JSON }.compactMap { s -> SavedSpeaker? in
            guard let sid = s["id"] as? String else { return nil }
            return SavedSpeaker(id: sid, label: s.int("label", 0), name: s.str("name"))
        }
        let lines = (j.array("lines") ?? []).compactMap { $0 as? JSON }.map {
            SavedLine(speakerId: $0.str("speaker"), start: $0.double("start", 0), end: $0.double("end", 0), text: $0.str("text"))
        }
        return Meeting(id: id, title: title, createdAt: Date(timeIntervalSince1970: j.double("created_at", 0) / 1000),
                       durationSeconds: j.double("duration", 0), status: status, reason: IncompleteReason(rawValue: j.str("reason")),
                       imported: j.bool("imported"), speakers: speakers, lines: lines)
    }
}

/// 16 kHz 单声道 PCM16 WAV。
enum Wav {
    static func header(dataBytes: Int, rate: Int = 16000) -> Data {
        var d = Data()
        func u32(_ v: Int) { var x = UInt32(truncatingIfNeeded: v).littleEndian; d.append(Data(bytes: &x, count: 4)) }
        func u16(_ v: Int) { var x = UInt16(truncatingIfNeeded: v).littleEndian; d.append(Data(bytes: &x, count: 2)) }
        d.append(contentsOf: Array("RIFF".utf8)); u32(36 + dataBytes); d.append(contentsOf: Array("WAVE".utf8))
        d.append(contentsOf: Array("fmt ".utf8)); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
        d.append(contentsOf: Array("data".utf8)); u32(dataBytes)
        return d
    }

    static func wrap(_ pcm: Data, rate: Int = 16000) -> Data { header(dataBytes: pcm.count, rate: rate) + pcm }
}
