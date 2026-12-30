import Foundation

private let sentenceEnds = "。！？.!?"
private let breaks = sentenceEnds + "，；,;"

func normalizedSpeech(_ text: String) -> String {
    text.filter(isWordChar).lowercased()
}

func withoutReviewMark(_ text: String) -> String {
    for mark in ["【待核对】", "[Check]"] where text.hasPrefix(mark) {
        return text.dropFirst(mark.count).trimmingCharacters(in: .whitespacesAndNewlines)
    }
    return text
}

private struct Window: Hashable {
    let start: Double
    let end: Double
}

// Only a complete sentence from another speaker in this exact window can be a duplicate.
private func removingSuffix(_ phrase: String, from text: String) -> String? {
    var prefix = text[...]
    for character in phrase.reversed() {
        while let tail = prefix.last, !isWordChar(tail) { prefix.removeLast() }
        guard let tail = prefix.popLast(), tail.lowercased() == character.lowercased() else { return nil }
    }
    while prefix.last?.isWhitespace == true { prefix.removeLast() }
    if let tail = prefix.last, !sentenceEnds.contains(tail) { return nil }
    return String(prefix)
}

func reviewImport(_ fresh: [Line], previous: [SavedLine], lang: AppLanguage = .current) -> [Line] {
    let mark = lang.pick("【待核对】", "[Check] ")
    var reviewed = fresh
    let windows = Dictionary(grouping: fresh.indices) { Window(start: fresh[$0].start, end: fresh[$0].end) }
    for indices in windows.values where indices.count > 1 {
        for i in indices {
            guard reviewed[i] == fresh[i], let speaker = fresh[i].speakerId else { continue }
            let phrase = fresh[i].text.filter(isWordChar)
            guard phrase.count >= 6 else { continue }
            for j in indices {
                guard let other = reviewed[j].speakerId, other != speaker,
                      let prefix = removingSuffix(phrase, from: reviewed[j].text) else { continue }
                reviewed[j].text = prefix
                reviewed[i].speakerId = nil
                reviewed[i].text = mark + fresh[i].text
            }
        }
    }
    reviewed.removeAll { $0.text.isEmpty }
    guard !previous.isEmpty else { return reviewed }

    // Only use short, timed phrases from the original meeting. Ignore partial rewrites.
    let ordered = fresh.sorted { $0.start < $1.start }
    let keys = ordered.map { normalizedSpeech($0.text) }
    var first = 0
    for (index, old) in previous.sorted(by: { $0.start < $1.start }).enumerated() {
        guard (0.1...8).contains(old.end - old.start) else { continue }
        let text = withoutReviewMark(old.text).trimmingCharacters(in: .whitespacesAndNewlines)
        let key = normalizedSpeech(text)
        guard key.count >= 3, !key.allSatisfy(\.isASCII) || text.contains(where: \.isWhitespace) else { continue }
        while first < ordered.count && ordered[first].end < old.start - 0.5 { first += 1 }
        let pairs = zip(key, key.dropFirst()).map { String([$0, $1]) }
        let nearby = ordered.indices.dropFirst(first).prefix { ordered[$0].start <= old.end + 0.5 }
        if nearby.contains(where: { i in
            ordered[i].end >= old.start - 0.5 && pairs.filter { keys[i].contains($0) }.count * 2 >= pairs.count
        }) { continue }
        let id = "previous:\(index)"
        reviewed.append(Line(key: id, speakerId: nil, segment: id, start: old.start, end: old.end,
                             text: mark + text, partial: false))
    }
    return reviewed.stableSorted { $0.start < $1.start }
}

private func cutAfter(_ text: String, prefix: String) -> String.Index? {
    guard normalizedSpeech(text).hasPrefix(prefix) else { return nil }
    return text.indices.lazy.filter { isWordChar(text[$0]) }.dropFirst(prefix.count).first
}

func missingTail(_ draft: String, final: String) -> String? {
    let prefix = normalizedSpeech(final)
    guard prefix.count >= 3, let cut = cutAfter(draft, prefix: prefix) else { return nil }
    let tail = String(draft[cut...])
    return meaningful(tail) >= 3 ? tail : nil
}

struct ReviewTurn {
    var speaker: String?
    let start: Double
    let end: Double
    var text: String?
    var boundary: String?
    var plainBoundary: String?
}

func reviewTurns(_ list: [JSON], drafts: [Line], confirmed: [String: String]) -> [ReviewTurn] {
    var turns: [ReviewTurn] = []
    for item in list {
        let start = item.double("start"), end = item.double("end")
        guard start.isFinite, end.isFinite, start >= (turns.last?.start ?? 0), end > start else { return [] }
        let id = item.str("speaker_id")
        turns.append(ReviewTurn(speaker: id.isEmpty || id == "null" ? nil : id, start: start, end: end))
    }
    let ends = turns.indices.map { i -> Line? in
        let turn = turns[i]
        let next = i + 1 < turns.count ? turns[i + 1].start : Double.infinity
        return drafts.last { $0.end > turn.start && $0.end <= min(turn.end + 0.25, next) && turn.end - $0.end <= 0.8 }
    }
    for i in turns.indices {
        let turn = turns[i]
        let next = i + 1 < turns.count ? turns[i + 1].start : Double.infinity
        if (i > 0 && turns[i-1].end > turn.start) || next < turn.end { continue }
        let repeated = turn.speaker.flatMap { confirmed[$0] }
        if let last = ends[i] {
            var text: String?
            if i == 0 {
                text = last.text
            } else if let previous = ends[i-1], let cut = cutAfter(last.text, prefix: normalizedSpeech(previous.text)),
                      let punctuation = last.text[..<cut].trimmingCharacters(in: .whitespaces).last, breaks.contains(punctuation) {
                text = String(last.text[cut...])
            }
            let full = normalizedSpeech(last.text)
            if let text, meaningful(text) >= 3, repeated == normalizedSpeech(text) || drafts.contains(where: {
                $0.end != last.end && $0.end > turn.start && normalizedSpeech($0.text).hasPrefix(full)
            }) {
                turns[i].text = text
            }
        }
        if i == 0 && turns.count > 1 {
            if let text = turns[i].text {
                turns[i].boundary = normalizedSpeech(text)
            } else if let repeated, drafts.contains(where: { normalizedSpeech($0.text).hasPrefix(repeated) }) {
                turns[i].boundary = repeated
            }
            let draft = drafts.last {
                $0.end >= turn.end - 0.3 && $0.end <= min(turn.end + 0.8, next + 0.35) &&
                $0.text.trimmingCharacters(in: .whitespaces).last.map(sentenceEnds.contains) == true && meaningful($0.text) >= 3
            }
            turns[i].plainBoundary = draft.map { normalizedSpeech($0.text) }
        }
    }
    return turns
}

// Derive a reviewed snapshot without changing the source rows used by later edits and merges.
func reconcileTurns(_ turns: [ReviewTurn], lines: [Line], mark: String, firstFinished: Bool) -> [Line] {
    guard turns.count >= 2, !lines.contains(where: { $0.partial || $0.failed }) else { return lines }
    let first = turns[0], second = turns[1]
    let plain = lines.firstIndex { $0.speakerId == nil }
    var result = lines
    if zip(turns, turns.dropFirst()).contains(where: { $0.end > $1.start }) {
        if let plain, lines.count > 1 {
            result[plain].text = mark + lines[plain].text
            let unknown = turns.filter { $0.speaker == nil }
            if unknown.count == 1 {
                result[plain].start = unknown[0].start
                result[plain].end = unknown[0].end
            }
        }
        return result
    }
    if first.speaker != nil && first.speaker == second.speaker { return lines }
    let unassigned = plain != nil && lines.count == 1 && turns.count == 2
    let index: Int
    if unassigned {
        index = 0
    } else {
        guard firstFinished, let who = first.speaker, second.speaker != nil, plain == nil,
              !lines.contains(where: { $0.speakerId == who }),
              let target = lines.firstIndex(where: { $0.speakerId == second.speaker }) else { return lines }
        index = target
    }
    var before = lines[index]
    guard let prefix = (unassigned ? first.plainBoundary : nil) ?? first.boundary,
          let cut = cutAfter(before.text, prefix: prefix) else { return lines }
    let leading = before.text[..<cut].trimmingCharacters(in: .whitespaces)
    let rest = String(before.text[cut...])
    guard let punctuation = leading.last, breaks.contains(punctuation), meaningful(rest) >= 2 else { return lines }
    before.key = "review:split:\(before.segment)"
    before.speakerId = nil
    before.text = unassigned ? leading : mark + leading
    before.start = first.start
    before.end = first.end
    result[index].text = rest
    result[index].start = second.start
    result[index].end = second.end
    result.insert(before, at: index)
    return result
}
