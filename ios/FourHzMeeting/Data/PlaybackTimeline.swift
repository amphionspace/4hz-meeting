import Foundation

/// Preserve saved indices for search results and speaker edits.
struct PlaybackTimeline {
    private struct Window: Hashable {
        let start: Double
        let end: Double
    }

    let lines: [SavedLine]
    let order: [Int]
    let shared: Set<Int>
    let recovered: Set<Int>

    init(_ source: [SavedLine], reference: [SavedLine] = []) {
        var adjusted = source
        var groups = Set<Int>()
        var restored = Set<Int>()
        let old = reference.filter { $0.end > $0.start }.sorted { $0.start < $1.start }
        let windows = Dictionary(grouping: source.indices) {
            Window(start: source[$0].start, end: source[$0].end)
        }
        var first = 0
        for window in windows.keys.sorted(by: { $0.start < $1.start }) {
            guard let indices = windows[window], indices.count > 1, window.end > window.start else { continue }
            while first < old.count && old[first].end <= window.start { first += 1 }
            let nearby = old[first...].prefix { $0.start < window.end }.filter { $0.end > window.start }
            var anchors: [(index: Int, start: Double, end: Double)] = []
            for index in indices {
                let text = Self.key(source[index].text)
                let matches = nearby.filter { Self.matches(text, Self.key($0.text)) }
                if let begin = matches.first?.start, let end = matches.map(\.end).max() {
                    anchors.append((index, max(begin, window.start), min(end, window.end)))
                }
            }
            guard Set(anchors.map(\.start)).count == indices.count else {
                groups.formUnion(indices)
                continue
            }
            anchors.sort { $0.start < $1.start }
            for (offset, turn) in anchors.enumerated() {
                let next = offset + 1 < anchors.count ? anchors[offset + 1].start : window.end
                adjusted[turn.index].start = turn.start
                adjusted[turn.index].end = min(next, turn.end)
                restored.insert(turn.index)
            }
        }
        lines = adjusted
        order = source.indices.sorted { adjusted[$0].start < adjusted[$1].start }
        shared = groups
        recovered = restored
    }

    private static func key(_ text: String) -> String {
        text.filter { $0.isLetter || $0.isNumber }.lowercased()
    }

    private static func matches(_ text: String, _ candidate: String) -> Bool {
        let length = min(text.count, candidate.count)
        guard length >= 4 else { return false }
        let chars = Array(candidate)
        var hits = 0
        for i in 0...(chars.count - 4) {
            if text.contains(String(chars[i..<(i + 4)])) {
                hits += 1
                if hits * 2 >= length - 3 { return true }
                if i + 7 <= chars.count && text.contains(String(chars[i..<(i + 7)])) { return true }
            }
        }
        return false
    }

    func active(at time: Double, selected: Int?) -> Int? {
        if let selected, lines.indices.contains(selected),
           lines[selected].start <= time, time < lines[selected].end { return selected }
        var lo = 0, hi = order.count
        while lo < hi {
            let mid = (lo + hi) / 2
            if lines[order[mid]].start <= time { lo = mid + 1 } else { hi = mid }
        }
        guard lo > 0 else { return nil }
        let start = lines[order[lo - 1]].start
        var first = lo - 1
        while first > 0 && lines[order[first - 1]].start == start { first -= 1 }
        return order[first..<lo].first { lines[$0].end <= start || time < lines[$0].end }
    }

    func highlighted(_ index: Int, active: Int?, selected: Int?) -> Bool {
        guard let active else { return false }
        if active == index { return true }
        return active != selected && shared.contains(index) && shared.contains(active)
            && lines[index].start == lines[active].start && lines[index].end == lines[active].end
    }

    func segment(_ index: Int, duration: Double) -> TranscriptSearch.Segment? {
        let line = lines[index]
        guard let padded = TranscriptSearch.segment(line, duration: duration) else { return nil }
        guard recovered.contains(index) || shared.contains(index) else { return padded }
        return .init(start: line.start, end: min(line.end, padded.end))
    }
}

extension MeetingStore {
    func playbackTimeline(_ meeting: Meeting) -> PlaybackTimeline {
        let initial = PlaybackTimeline(meeting.lines)
        guard meeting.imported, !initial.shared.isEmpty else { return initial }
        let url = audio(meeting.id)
        guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size > 44 else { return initial }
        let fm = FileManager.default
        for id in (try? fm.contentsOfDirectory(atPath: root.path)) ?? [] where id != meeting.id {
            if Task.isCancelled { break }
            let other = audio(id)
            guard (try? other.resourceValues(forKeys: [.fileSizeKey]).fileSize) == size,
                  let previous = load(id), !previous.lines.isEmpty,
                  Set(previous.lines.map(\.start)).count == previous.lines.count,
                  fm.contentsEqual(atPath: url.path, andPath: other.path) else { continue }
            return PlaybackTimeline(meeting.lines, reference: previous.lines)
        }
        return initial
    }
}
