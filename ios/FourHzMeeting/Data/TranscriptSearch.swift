import Foundation

/// 转写文字搜索，以及「一句话 → 录音里的一段」定位。纯函数，界面只负责展示。
/// 匹配规则：忽略大小写和全角/半角，查询前后的空白去掉；按字面连续匹配，不分词。区间按字符（Character）计。
enum TranscriptSearch {
    struct Hit: Equatable { let line: Int; let ranges: [Range<Int>] }
    struct MeetingHits { let meeting: Meeting; let hits: [Hit] }
    struct Segment: Equatable { let start: Double; let end: Double }

    /// 单句播放前后各留一点，避免切掉句首句尾的字。
    static let padSeconds = 0.3
    /// 结束时间缺失或不可信（等于开始）时，至少播这么长。
    static let minSeconds = 1.5

    private static func fold(_ c: Character) -> Character {
        var s = String(c)
        if let u = c.unicodeScalars.first, c.unicodeScalars.count == 1 {
            if (0xFF01...0xFF5E).contains(u.value) { s = String(UnicodeScalar(u.value - 0xFEE0)!) }
            else if u.value == 0x3000 { s = " " }
        }
        return s.lowercased().first ?? c
    }

    /// [text] 里所有不重叠的 [query] 位置。查询为空时没有命中。
    static func ranges(_ text: String, _ query: String) -> [Range<Int>] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).map(fold)
        let t = text.map(fold)
        if q.isEmpty || t.count < q.count { return [] }
        var out: [Range<Int>] = []
        var i = 0
        while i <= t.count - q.count {
            var k = 0
            while k < q.count && t[i + k] == q[k] { k += 1 }
            if k == q.count { out.append(i..<(i + q.count)); i += q.count } else { i += 1 }
        }
        return out
    }

    static func find(_ lines: [SavedLine], _ query: String) -> [Hit] {
        lines.enumerated().compactMap { i, l in
            let r = ranges(l.text, query)
            return r.isEmpty ? nil : Hit(line: i, ranges: r)
        }
    }

    static func search(_ meetings: [Meeting], _ query: String) -> [MeetingHits] {
        if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return [] }
        return meetings.compactMap { m in
            let hits = find(m.lines, query)
            return hits.isEmpty ? nil : MeetingHits(meeting: m, hits: hits)
        }
    }

    /// 这句话在录音里的一段（含前后余量，并限制在录音长度内）。时间不可用时返回 nil。[duration] 不知道时传 0。
    static func segment(_ line: SavedLine, duration: Double) -> Segment? {
        let start = line.start
        if !start.isFinite || start < 0 || (duration > 0 && start >= duration) { return nil }
        let end = line.end.isFinite && line.end > start ? line.end : start + minSeconds
        let from = max(0, start - padSeconds)
        var to = max(end, start + minSeconds) + padSeconds
        if duration > 0 { to = min(to, duration) }
        return Segment(start: from, end: to)
    }

    /// 搜索结果里展示的一小段原文：命中处前后各留 [context] 个字，截断处加省略号。
    static func snippet(_ text: String, _ hit: Range<Int>, context: Int = 16) -> (String, Range<Int>) {
        let chars = Array(text)
        var from = max(0, hit.lowerBound - context)
        var to = min(chars.count, hit.upperBound + context)
        // 英文等用空格分词的文字不从单词中间截断：往命中处收到最近的空格
        func inWord(_ i: Int) -> Bool { i > 0 && i < chars.count && chars[i - 1].isLetter && chars[i].isLetter && chars[i].isASCII }
        if inWord(from), let s = chars[from..<hit.lowerBound].firstIndex(where: { $0 == " " }) { from = s + 1 }
        if inWord(to), let s = chars[hit.upperBound..<to].lastIndex(where: { $0 == " " }) { to = s }
        let head = from > 0 ? "…" : ""
        let tail = to < chars.count ? "…" : ""
        let shift = head.count - from
        return (head + String(chars[from..<to]) + tail, (hit.lowerBound + shift)..<(hit.upperBound + shift))
    }
}
