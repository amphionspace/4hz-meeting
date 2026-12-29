import Foundation

/// 一个说话人。[label] 是本场按第一次出现的顺序编的号（服务端编号不透明，不能拿来排序或显示）。
struct Speaker: Equatable, Identifiable {
    let id: String
    let label: Int
    let enrolled: Bool
    let progress: Double
    let name: String?

    /// 存储和比较用的名字：没起名时是中文标记「说话人N」，界面显示时经 SpeakerNames.display 按语言换掉。
    var displayName: String {
        if let name, !name.trimmingCharacters(in: .whitespaces).isEmpty { return name }
        return "说话人\(label)"
    }
}

/// 转写区的一行。speakerId 为空的是还没分人的实时文字（「正在听…」）。
struct Line: Equatable, Identifiable {
    var key: String
    var speakerId: String?
    /// 段号：服务端给的不透明字符串（如 "seg-12"），只用来对应同一段的结果，不能拿来排序。
    var segment: String
    var start: Double
    var end: Double
    var text: String
    /// 还会变（中间结果），用次要色显示。
    var partial: Bool
    /// 这一段这个人的识别失败了（不是没说话）。
    var failed: Bool = false

    var id: String { key }
}

struct Enrollment { let speakerId: String; let version: String; let audioBase64: String; let speech: Double }

/// 会话里需要告诉用户的事，同一原因只出现一次。
enum Notice: Hashable { case serviceError, speakerLimit }

struct MeetingSnapshot: Equatable {
    var sessionId: String?
    var readySeconds: Double
    var speakers: [Speaker]
    var lines: [Line]
    /// stop 之后还在等的识别段数，nil 表示没在等。
    var pendingTargets: Int?
    var notices: Set<Notice>
    var done: Bool
    /// 服务端识别网关中途关闭：之后的音频不会再处理。
    var gatewayClosed: Bool
}

/// 已识别文字的数量（字母、数字、汉字），用来过滤「。」「嗯」这类碎片。
func meaningful(_ s: String) -> Int { s.reduce(0) { $0 + (isWordChar($1) ? 1 : 0) } }

func isWordChar(_ c: Character) -> Bool { c.isLetter || c.isNumber }

private let maxTime = Double.greatestFiniteMagnitude

/// 把实时分离协议（Solution 服务）的事件折叠成界面状态，规则与 Android 版 MeetingReducer（实时协议部分）一致：
/// 行以「说话人:段号」为键、按开始时间排序；定稿替换同段的中间结果；speakers 每次是完整列表；merge 并到保留的人。
/// 纯逻辑，录好的事件流可以直接回放测试。
final class MeetingReducer {
    private var pending = Set<String>()
    private var provisional = Ordered<String, Line>()
    private var rawDrafts: [String: [Line]] = [:]
    private var confirmedDrafts: [String: [String: String]] = [:]
    private var reviewBySegment = Ordered<String, [ReviewTurn]>()
    private var openingTurns = Ordered<String, Line>()
    private var sessionId: String?
    private var readySeconds: Double
    private var roster = Ordered<String, Speaker>()
    private var labels: [String: Int] = [:]
    private var nextLabel = 1
    private var mergedInto: [String: String] = [:]
    private var rows = Ordered<String, Line>()
    /// 段第一次出现的顺序：同一开始时间的行按它排。
    private var order: [String: Int] = [:]
    private var segmentStarts: [String: [String: Double]] = [:]
    private var pendingTargets: Int?
    private var notices = Set<Notice>()
    private var done = false
    private var gatewayClosed = false
    /// 已经结束（收到 segment）的段；之后迟到的 partial 不再显示。
    private var ended = Set<String>()
    /// 已收到定稿（含空定稿撤回）的「说话人:段号」。之后迟到的暂稿不再显示。
    private var finished = Set<String>()
    /// 同一段几个候选说话人的同一句暂稿，会中显示在谁名下（选定后保持，见 oneDraft）。
    private var draftOwner: [String: String] = [:]
    private(set) var enrollments = Ordered<String, Enrollment>()
    private(set) var profiles: [Any]?

    /// 待核对句子前的标记，写进句子文字，按生成时的界面语言。
    let reviewMark: String

    init(readySeconds: Double = 2.0, lang: AppLanguage = .current) {
        self.readySeconds = readySeconds
        reviewMark = lang.pick("【待核对】", "[Check] ")
    }

    private func canon(_ id: String) -> String {
        var current = id
        for _ in 0..<16 { guard let next = mergedInto[current] else { return current }; current = next }
        return current
    }

    private func label(_ id: String) -> Int {
        if let l = labels[id] { return l }
        labels[id] = nextLabel; nextLabel += 1
        return labels[id]!
    }

    /// 当前状态。原则：已经识别出的文字一个字都不丢。
    func snapshot(forSave: Bool = false) -> MeetingSnapshot {
        var out: [Line] = []
        let settled = done || forSave
        lazy var lastKnown = lastKnownTime()
        for (segment, group) in rows.values.orderedGroups(by: { $0.segment }) {
            var owned = group.filter { $0.speakerId != nil && !$0.key.hasPrefix("plain:") && !$0.key.hasPrefix("live:") }
                .map { row -> Line in var r = row; r.start = spokeAt(row); return r }
            if !settled { owned = oneDraft(segment, owned) }
            out += owned
            let plain = group.first { $0.key.hasPrefix("plain:") }
            let live = group.first { $0.key.hasPrefix("live:") }
            guard let source = plain ?? live else { continue }
            let rest = source.text
            if meaningful(rest) < 1 { continue }
            var start = owned.isEmpty ? (plain?.start ?? source.start) : owned.map(\.start).max()! + 0.001
            var end = source.end
            if settled && start == maxTime { start = lastKnown }
            if settled && end == maxTime { end = start }
            out.append(Line(key: "plain:\(segment)", speakerId: nil, segment: segment, start: start, end: end,
                             text: rest.trimmingCharacters(in: .whitespacesAndNewlines), partial: source.partial))
        }
        if settled {
            out = out.orderedGroups(by: { $0.segment }).flatMap { segment, lines -> [Line] in
                guard var turns = reviewBySegment[segment], turns.count >= 2 else { return lines }
                let original = turns[0].speaker
                for i in turns.indices { turns[i].speaker = turns[i].speaker.map(canon) }
                let withdrawn = [original, turns[0].speaker].compactMap { $0 }.contains { finished.contains("\($0):\(segment)") }
                return reconcileTurns(turns, lines: lines, mark: reviewMark, firstFinished: withdrawn)
            }
            out += reviewLines(out)
        }
        let sorted = out.stableSorted { a, b in
            if a.start != b.start { return a.start < b.start }
            let oa = order[a.segment] ?? .max, ob = order[b.segment] ?? .max
            if oa != ob { return oa < ob }
            let la = a.speakerId.flatMap { labels[$0] } ?? .max, lb = b.speakerId.flatMap { labels[$0] } ?? .max
            return la < lb
        }
        return MeetingSnapshot(sessionId: sessionId, readySeconds: readySeconds, speakers: roster.values, lines: sorted,
                               pendingTargets: pendingTargets, notices: notices, done: done, gatewayClosed: gatewayClosed)
    }

    /// 这个人在这一段里真正开口的时间：按人转写带的是整段起止，用这段轮次里这个人最早的一轮。
    private func spokeAt(_ row: Line) -> Double {
        guard let id = row.speakerId else { return row.start }
        return segmentStarts[row.segment]?[id] ?? row.start
    }

    /// 同一段几个候选说话人名下内容相同（或一句是另一句的开头）的暂稿只显示一份；只用于会中显示。
    private func oneDraft(_ segment: String, _ lines: [Line]) -> [Line] {
        let drafts = lines.filter { $0.partial && meaningful($0.text) > 0 }
        if drafts.count < 2 {
            if drafts.count == 1, let id = drafts[0].speakerId, draftOwner[segment] == nil { draftOwner[segment] = id }
            return lines
        }
        func norm(_ t: String) -> String { String(t.filter(isWordChar)).lowercased() }
        func same(_ x: Line, _ y: Line) -> Bool { let p = norm(x.text), q = norm(y.text); return p.hasPrefix(q) || q.hasPrefix(p) }
        let spoke = segmentStarts[segment] ?? [:]
        let shown = draftOwner[segment]
        let draftKeys = Set(drafts.map(\.key))
        var out = lines.filter { !draftKeys.contains($0.key) }
        var left = drafts
        while let first = left.first {
            let cluster = left.filter { same($0, first) }
            let clusterKeys = Set(cluster.map(\.key))
            left.removeAll { clusterKeys.contains($0.key) }
            func rank(_ l: Line) -> (Int, Int, Int) {
                (spoke[l.speakerId ?? ""] != nil ? 0 : 1, l.speakerId == shown ? 0 : 1, l.speakerId.flatMap { labels[$0] } ?? .max)
            }
            let owner = cluster.min { rank($0) < rank($1) }!
            if let id = owner.speakerId, cluster.count > 1 || draftOwner[segment] == nil { draftOwner[segment] = id }
            var shownLine = owner
            shownLine.text = cluster.max { norm($0.text).count < norm($1.text).count }!.text
            out.append(shownLine)
        }
        return out
    }

    private func lastKnownTime() -> Double {
        rows.values.flatMap { [$0.start, $0.end] }.filter { $0.isFinite && $0 != maxTime }.max() ?? 0
    }

    /// 相邻两段连续给出同一句完整暂稿、最后都为空：收尾时保留并标注待核对。
    private func reviewLines(_ finals: [Line]) -> [Line] {
        var result: [Line] = []
        for (_, copies) in provisional.values.orderedGroups(by: { $0.text }) {
            let sorted = copies.stableSorted { $0.start < $1.start }
            for (a, b) in zip(sorted, sorted.dropFirst()) {
                if a.segment == b.segment || b.start - a.start > 2.0 { continue }
                if result.contains(where: { $0.text == reviewMark + a.text && $0.start <= b.end && $0.end >= a.start }) { continue }
                let nearby = finals.filter { $0.end >= a.start - 1 && $0.start <= b.end + 1 }
                if nearby.contains(where: { $0.segment == a.segment || $0.segment == b.segment }) { continue }
                if nearby.contains(where: { Coverage.remainder(a.text, [$0.text]).trimmingCharacters(in: .whitespaces).isEmpty }) { continue }
                var line = a
                line.key = "review:\(a.segment)"; line.speakerId = nil; line.partial = false
                line.text = reviewMark + a.text; line.end = max(a.end, b.end)
                result.append(line)
            }
        }
        let groups = Dictionary(grouping: finals, by: \.segment)
        for (segment, turns) in reviewBySegment.entries {
            let lines = groups[segment] ?? []
            if lines.contains(where: { $0.speakerId == nil }) { continue }
            for (index, turn) in turns.enumerated() {
                guard let original = turn.speaker else { continue }
                let id = canon(original)
                guard finished.contains("\(original):\(segment)") || finished.contains("\(id):\(segment)") else { continue }
                let text: String
                if let own = lines.first(where: { $0.speakerId == id }) {
                    guard !own.failed, !own.partial, let draft = turn.text,
                          let tail = missingTail(draft, final: own.text) else { continue }
                    text = tail
                } else {
                    let opening = index == 0 ? openingTurns[segment]?.text : nil
                    guard let draft = opening ?? turn.text else { continue }
                    text = draft
                }
                let nearby = (finals + result).filter { $0.end >= turn.start - 1 && $0.start <= turn.end + 1 }
                    .map { withoutReviewMark($0.text) }
                let key = normalizedSpeech(text)
                if nearby.contains(where: { normalizedSpeech($0).contains(key) }) { continue }
                if meaningful(text) >= 4 && Coverage.remainder(text, nearby).trimmingCharacters(in: .whitespaces).isEmpty { continue }
                result.append(Line(key: "review:turn:\(segment):\(index)", speakerId: nil, segment: segment,
                                   start: turn.start, end: turn.end, text: reviewMark + text, partial: false))
            }
        }
        return result
    }

    /// 累积原文只能直接定位首轮。保留与 Android 一致的时间窗和文字一致性条件。
    private func rememberOpening(_ segment: String, _ turns: [JSON], _ drafts: [Line]) {
        guard let first = turns.first else { return }
        let speaker = first.str("speaker_id")
        let start = first.double("start")
        let end = first.double("end")
        let next = turns.dropFirst().first?.double("start") ?? .infinity
        guard !speaker.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, speaker != "null",
              start.isFinite, end.isFinite, end - start >= 2, next >= end else { return }
        let inTurn = drafts.filter { $0.end > start && $0.end <= min(end + 0.25, next) }
        guard let last = inTurn.last, end - last.end <= 1.5, meaningful(last.text) >= 8 else { return }
        func norm(_ text: String) -> String { String(text.filter(isWordChar)).lowercased() }
        let text = norm(last.text)
        var selected = last
        var confirmed = inTurn.dropLast().contains { norm($0.text).prefix(6) == text.prefix(6) }
        // 换人后首个暂稿有时会修正句首，或补齐经后续断句确认的句尾。
        if let candidate = drafts.first(where: { $0.end > last.end && $0.end <= end + 1.2 }) {
            let updated = norm(candidate.text)
            let corrected = (8...text.count).contains(updated.count) && updated.suffix(6) == text.suffix(6)
            var completed = false
            if let tail = updated.range(of: String(text.suffix(8)), options: .backwards),
               updated[..<tail.upperBound].count <= text.count, (1...4).contains(updated[tail.upperBound...].count),
               let punctuation = candidate.text.last, "。！？.!?".contains(punctuation) {
                completed = drafts.contains { $0.end > candidate.end && $0.text.hasPrefix(candidate.text) }
            }
            if corrected || completed {
                selected = candidate
                confirmed = true
            }
        }
        guard confirmed else { return }
        selected.speakerId = speaker
        selected.start = start
        selected.end = end
        selected.partial = false
        openingTurns[segment] = selected
    }

    /// 实时协议的事件类型换成内部类型；未归属定稿已经由服务端扣除了逐人文字。
    private func mapType(_ event: JSON, _ type: String, _ segment: String, _ speaker: String?) -> String {
        if type == "transcript" || type == "transcript_failure" || type == "segment" { rows.removeValue(forKey: "live:\(segment)") }
        if let speaker {
            let k = "\(speaker)|\(segment)"
            switch type {
            case "transcript_pending": pending.insert(k)
            case "transcript_failure", "transcript": if event.bool("final", true) { pending.remove(k) }
            default: break
            }
            pendingTargets = pending.isEmpty ? nil : pending.count
        }
        switch type {
        case "transcript":
            let final = event.bool("final")
            if speaker == nil || !event.bool("enrollment_used") { return final ? "plain_transcript" : "plain_transcript_partial" }
            return final ? "transcript" : "transcript_partial"
        case "transcript_failure": return "target_failure"
        default: return type
        }
    }

    /// 处理一条服务端事件（JSON 文本帧）。返回 false 表示这条事件不改变界面。
    @discardableResult func receive(_ raw: String) -> Bool {
        guard let event = Json.parse(raw) else { return false }
        return receive(event)
    }

    @discardableResult func receive(_ event: JSON) -> Bool {
        let incoming = event.str("type")
        let segment = event.str("segment_id")
        let rawSpeaker = event.str("speaker_id")
        let speaker = rawSpeaker.isEmpty || rawSpeaker == "null" ? nil : canon(rawSpeaker)
        let type = mapType(event, incoming, segment, speaker)
        let key = "\(speaker ?? "null"):\(segment)"
        if !segment.isEmpty, order[segment] == nil { order[segment] = order.count }
        switch type {
        case "ready":
            let id = event.str("session_id"); sessionId = id.isEmpty ? nil : id
            let seconds = event.double("reference_ready_seconds")
            if seconds > 0 { readySeconds = seconds }
        case "speakers":
            var next = Ordered<String, Speaker>()
            for case let s as JSON in event.array("speakers") ?? [] {
                guard let id = s["id"] as? String else { continue }
                let name = s.str("name")
                let speech = s.double("speech", 0)
                next[id] = Speaker(id: id, label: label(id), enrolled: s.object("enroll") != nil,
                                   progress: speech.isNaN ? 0 : speech,
                                   name: name.trimmingCharacters(in: .whitespaces).isEmpty || name == "null" ? nil : name)
            }
            roster = next
        case "merge":
            let keep = event.str("keep")
            let gone: [String] = (event.array("gone")?.compactMap { $0 as? String }) ?? [event.str("gone")]
            for g in gone { receive(["type": "speaker_merge", "from_speaker": g, "into_speaker": keep]) }
        case "speaker_merge":
            let from = event.str("from_speaker"), into = event.str("into_speaker")
            if from.isEmpty || into.isEmpty || from == into { return false }
            mergedInto[from] = into
            let moved = rows.values.filter { $0.speakerId == from }
            for row in moved { rows.removeValue(forKey: row.key) }
            for row in moved {
                let k = "\(into):\(row.segment)"
                if let existing = rows[k] {
                    if existing.partial && !row.partial {
                        var r = row; r.key = k; r.speakerId = into; rows[k] = r
                    } else if !row.partial && !row.text.trimmingCharacters(in: .whitespaces).isEmpty && existing.text != row.text {
                        var r = existing
                        r.text = [existing, row].stableSorted { $0.start < $1.start }.map(\.text).joined(separator: " ")
                        r.start = min(existing.start, row.start); r.end = max(existing.end, row.end); r.failed = false
                        rows[k] = r
                    }
                } else {
                    var r = row; r.key = k; r.speakerId = into; rows[k] = r
                }
            }
            roster.removeValue(forKey: from)
            if let e = enrollments.removeValue(forKey: from), enrollments[into] == nil {
                enrollments[into] = Enrollment(speakerId: into, version: e.version, audioBase64: e.audioBase64, speech: e.speech)
            }
        case "enrollment":
            let audio = event.str("wav_b64")
            if let speaker, !audio.isEmpty {
                enrollments[speaker] = Enrollment(speakerId: speaker, version: event.str("version"), audioBase64: audio, speech: event.double("speech", 0))
            }
            return false
        case "profiles":
            profiles = event.array("profiles"); return false
        case "plain_transcript", "plain_transcript_partial":
            let k = "plain:\(segment)"
            let partial = type == "plain_transcript_partial"
            let text = event.str("text")
            if partial && rows[k]?.partial == false { return false }
            if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return partial ? false : rows.removeValue(forKey: k) != nil }
            rows.removeValue(forKey: "live:\(segment)")
            let s = event.double("start", 0)
            rows[k] = Line(key: k, speakerId: nil, segment: segment, start: s, end: event.double("end", s), text: text, partial: partial)
        case "partial":
            let text = event.str("text")
            if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || rows.contains("plain:\(segment)") { return false }
            if ended.contains(segment) { return false }
            let prev = rows["live:\(segment)"]
            let line = Line(key: "live:\(segment)", speakerId: nil, segment: segment,
                            start: event.double("start", prev?.start ?? maxTime), end: event.double("end", maxTime), text: text, partial: true)
            if line.end.isFinite && line.end != maxTime && meaningful(text) >= 2 {
                rawDrafts[segment, default: []].append(line)
            }
            if rows.values.contains(where: { $0.segment == segment && $0.speakerId != nil && !$0.text.trimmingCharacters(in: .whitespaces).isEmpty }) { return false }
            rows[line.key] = line
        case "segment":
            guard ended.insert(segment).inserted else { return false }
            let turns = (event.array("turns") ?? []).compactMap { $0 as? JSON }
            let drafts = rawDrafts.removeValue(forKey: segment) ?? []
            let confirmed = confirmedDrafts.removeValue(forKey: segment) ?? [:]
            reviewBySegment[segment] = reviewTurns(turns, drafts: drafts, confirmed: confirmed)
            rememberOpening(segment, turns, drafts.filter { meaningful($0.text) >= 6 })
            for t in turns {
                let who = t.str("speaker_id")
                if who.isEmpty || who == "null" { continue }
                let id = canon(who)
                if segmentStarts[segment]?[id] == nil { segmentStarts[segment, default: [:]][id] = t.double("start", 0) }
            }
            return true
        case "transcript", "transcript_partial":
            guard let speaker else { return false }
            let partial = type == "transcript_partial"
            let text = event.str("text")
            if partial && finished.contains(key) { return false }
            if !partial { finished.insert(key) }
            if partial && rows[key]?.partial == false { return false }
            if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return rows.removeValue(forKey: key) != nil }
            let start = event.has("start") ? event.double("start") : rows[key]?.start
            let s = start ?? 0
            let line = Line(key: key, speakerId: speaker, segment: segment, start: s, end: event.double("end", s), text: text, partial: partial)
            if partial, !ended.contains(segment), let previous = rows[key], previous.end < line.end,
               meaningful(text) >= 3, let last = text.trimmingCharacters(in: .whitespaces).last,
               "。！？.!?".contains(last), normalizedSpeech(previous.text) == normalizedSpeech(text),
               confirmedDrafts[segment]?[speaker] == nil {
                confirmedDrafts[segment, default: [:]][speaker] = normalizedSpeech(text)
            }
            rows[key] = line
            if partial && meaningful(text) >= 4, let last = text.last, "。！？.!?".contains(last) { provisional[key] = line }
        case "transcript_edit":
            guard var row = rows[key] else { return false }
            row.text = event.str("text"); rows[key] = row
        case "target_failure":
            guard speaker != nil, rows[key]?.partial != false else { return false }
            finished.insert(key)
            let s = event.double("start", 0)
            rows[key] = Line(key: key, speakerId: speaker, segment: segment, start: s, end: event.double("end", s), text: "", partial: false, failed: true)
        case "transcript_pending": return true
        case "speaker_command_error": notices.insert(.serviceError)
        case "target_progress": pendingTargets = event.int("pending", 0)
        case "speaker_limit": if !notices.insert(.speakerLimit).inserted { return false }
        case "error":
            if event.str("code") == "gateway_closed" || event.bool("fatal") { gatewayClosed = true }
            notices.insert(.serviceError)
        case "done":
            done = true
            pendingTargets = nil
            for (k, row) in rows.entries where row.speakerId == nil && row.partial {
                var r = row; r.partial = false; rows[k] = r
            }
        default: return false
        }
        return true
    }

    /// 没认出是谁说的整段原文，界面显示用这个名字（按界面语言）。存储里的标记见 SpeakerNames.unassignedMarker。
    static var unassigned: String { String(localized: "未确认说话人") }

    static func clock(_ seconds: Double) -> String {
        if !seconds.isFinite || seconds >= 100 * 3600 { return "--:--" }
        let total = Int(max(0, seconds))
        return total >= 3600 ? String(format: "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60)
                             : String(format: "%02d:%02d", total / 60, total % 60)
    }
}
