import Foundation

/// 服务端事件按字典解析（不用 Codable）：字段类型和缺省值与 Android 的 org.json opt* 一致，
/// 同一份事件流在两端折叠出的结果才会相同。
typealias JSON = [String: Any]

enum Json {
    static func parse(_ text: String) -> JSON? {
        guard let data = text.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? JSON
    }

    static func string(_ object: Any) -> String {
        guard JSONSerialization.isValidJSONObject(object),
              let data = try? JSONSerialization.data(withJSONObject: object, options: [.withoutEscapingSlashes]) else { return "{}" }
        return String(decoding: data, as: UTF8.self)
    }
}

private func isBool(_ n: NSNumber) -> Bool { CFGetTypeID(n) == CFBooleanGetTypeID() }

extension Dictionary where Key == String, Value == Any {
    /// 同 optString：缺失为空串，null 为 "null"，数字和布尔转成文字。
    func str(_ key: String) -> String {
        switch self[key] {
        case nil: return ""
        case let s as String: return s
        case is NSNull: return "null"
        case let n as NSNumber: return isBool(n) ? (n.boolValue ? "true" : "false") : n.stringValue
        default: return ""
        }
    }

    /// 同 optBoolean：布尔或 "true"/"false" 文字，其他情况用缺省值。
    func bool(_ key: String, _ fallback: Bool = false) -> Bool {
        switch self[key] {
        case let n as NSNumber where isBool(n): return n.boolValue
        case let s as String where s.lowercased() == "true": return true
        case let s as String where s.lowercased() == "false": return false
        default: return fallback
        }
    }

    /// 同 optDouble：数字或数字文字，其他情况用缺省值（默认 NaN）。
    func double(_ key: String, _ fallback: Double = .nan) -> Double {
        switch self[key] {
        case let n as NSNumber where !isBool(n): return n.doubleValue
        case let s as String: return Double(s) ?? fallback
        default: return fallback
        }
    }

    func int(_ key: String, _ fallback: Int = 0) -> Int {
        let d = double(key, .nan)
        return d.isFinite ? Int(d) : fallback
    }

    func object(_ key: String) -> JSON? { self[key] as? JSON }
    func array(_ key: String) -> [Any]? { self[key] as? [Any] }
    func has(_ key: String) -> Bool { self[key] != nil }
}
