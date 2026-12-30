import Foundation

/// 逐字比对：[text] 里没有被 [covered] 覆盖的部分（与 Android 版 Coverage 一致）。
/// 用最长公共子序列对齐（忽略标点和空格），认领了 85% 以上视为全部认领；剩下的连续片段至少 3 个字才保留。
enum Coverage {
    private static func lower(_ c: Character) -> Character { String(c).lowercased().first ?? c }

    static func remainder(_ text: String, _ covered: [String]) -> String {
        let chars = Array(text)
        let idx = chars.indices.filter { isWordChar(chars[$0]) }
        let a = idx.map { lower(chars[$0]) }
        if a.isEmpty { return "" }
        let claims = covered.map { Array($0.filter(isWordChar).map(lower)) }.filter { !$0.isEmpty }
        if claims.isEmpty { return text }
        var matched = [Bool](repeating: false, count: a.count)
        var claimOf = [Int](repeating: -1, count: a.count)
        var claimAt = [Int](repeating: -1, count: a.count)
        var claimUsed = claims.map { [Bool](repeating: false, count: $0.count) }
        for (ci, b) in claims.enumerated() {
            let open = a.indices.filter { !matched[$0] }
            if open.isEmpty { break }
            if open.count * b.count > 4_000_000 {
                if b.count >= open.count { open.forEach { matched[$0] = true } }
                continue
            }
            var dp = [[Int]](repeating: [Int](repeating: 0, count: b.count + 1), count: open.count + 1)
            for i in stride(from: open.count - 1, through: 0, by: -1) {
                for j in stride(from: b.count - 1, through: 0, by: -1) {
                    dp[i][j] = a[open[i]] == b[j] ? dp[i + 1][j + 1] + 1 : max(dp[i + 1][j], dp[i][j + 1])
                }
            }
            var i = 0, j = 0
            while i < open.count && j < b.count {
                if a[open[i]] == b[j] {
                    matched[open[i]] = true; claimOf[open[i]] = ci; claimAt[open[i]] = j; claimUsed[ci][j] = true
                    i += 1; j += 1
                } else if dp[i + 1][j] >= dp[i][j + 1] { i += 1 } else { j += 1 }
            }
        }
        if Double(matched.filter { $0 }.count) >= Double(a.count) * 0.85 { return "" }
        var runs: [String] = []
        var k = 0
        func sentenceBreak(_ from: Int, _ to: Int) -> Bool {
            chars[(idx[from] + 1)..<idx[to]].contains { "。！？!?；;\n".contains($0) }
        }
        while k < a.count {
            if matched[k] { k += 1; continue }
            var e = k
            while e + 1 < a.count && !matched[e + 1] { e += 1 }
            let leftJoined = k > 0 && !sentenceBreak(k - 1, k)
            let rightJoined = e + 1 < a.count && !sentenceBreak(e, e + 1)
            if e - k + 1 >= 3 && !substituted(k, e, claimOf, claimAt, claimUsed, leftJoined, rightJoined) {
                var to = idx[e] + 1
                while to < chars.count && !isWordChar(chars[to]) && !chars[to].isWhitespace && (e + 1 >= a.count || to < idx[e + 1]) { to += 1 }
                runs.append(String(chars[idx[k]..<to]).trimmingCharacters(in: .whitespacesAndNewlines))
            }
            k = e + 1
        }
        return runs.reduce(0) { $0 + meaningful($1) } >= 4 ? runs.joined(separator: "…") : ""
    }

    /// 原文 [k..e] 没对上，但紧挨着它的字被某一句认领，而那一句在对应位置也有差不多长没对上的字：同一处声音两次识别换了字。
    private static func substituted(_ k: Int, _ e: Int, _ claimOf: [Int], _ claimAt: [Int], _ used: [[Bool]], _ leftJoined: Bool, _ rightJoined: Bool) -> Bool {
        let r = e - k + 1
        if r > 8 { return false }
        func close(_ g: Int) -> Bool { g > 0 && abs(g - r) <= 1 }
        if leftJoined && claimOf[k - 1] >= 0 {
            let u = used[claimOf[k - 1]]
            var j = claimAt[k - 1] + 1, g = 0
            while j < u.count && !u[j] { g += 1; j += 1 }
            if close(g) { return true }
        }
        if rightJoined && claimOf[e + 1] >= 0 {
            let u = used[claimOf[e + 1]]
            var j = claimAt[e + 1] - 1, g = 0
            while j >= 0 && !u[j] { g += 1; j -= 1 }
            if close(g) { return true }
        }
        return false
    }
}
