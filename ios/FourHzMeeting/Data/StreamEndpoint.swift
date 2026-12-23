import Foundation

/// 转写服务地址：默认值来自构建配置（Info.plist 的 MeetingStreamURL），与 Android 的 meeting.ENV 对应。
enum StreamEndpoint {
    static let path = "/v1/multi-speaker-separation/realtime"
    private static let voiceRoots: [String: String] = [
        "wss://solution.preview.fourhz.cn\(path)": "https://api.preview.fourhz.cn/v1/",
        "wss://solution.test.fourhz.cn\(path)": "https://api.test.fourhz.cn/v1/",
        "wss://solution.fourhz.cn\(path)": "https://api.fourhz.cn/v1/",
    ]
    static let production = "wss://solution.fourhz.cn\(path)"

    static var buildDefault: String {
        let value = Bundle.main.object(forInfoDictionaryKey: "MeetingStreamURL") as? String ?? ""
        return value.hasPrefix("wss://") && !value.contains("$(") ? value : production
    }

    static func voiceRoot(_ streamUrl: String) -> String? { voiceRoots[streamUrl] }

    static func resolve(_ saved: String?, default fallback: String, explicit: Bool = false) -> String {
        guard let saved, !saved.trimmingCharacters(in: .whitespaces).isEmpty else { return fallback }
        if explicit && voiceRoots[saved] != nil { return saved }
        if voiceRoots[saved] != nil { return fallback }
        return saved
    }

    /// 只接受实时协议的 wss 地址（iOS 版只实现了实时分离协议）。
    static func allowed(_ url: String) -> Bool {
        guard let u = URLComponents(string: url), u.scheme == "wss", let host = u.host, !host.isEmpty,
              u.user == nil, u.fragment == nil else { return false }
        return realtime(url)
    }

    static func realtime(_ url: String) -> Bool {
        guard let u = URLComponents(string: url) else { return false }
        var p = u.path
        while p.hasSuffix("/") { p.removeLast() }
        return p.hasSuffix(path)
    }
}
