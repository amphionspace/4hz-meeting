import Foundation

/// 界面实际使用的语言（开发语言简体中文，另有英文）。界面文字走 String(localized:)；
/// 发给大模型的内容（内置模板、提示词）和写进数据的标记按这里二选一，单测可以显式指定语言。
enum AppLanguage: Equatable {
    case zh, en

    /// 系统按 App 支持的语言选出来的那一个：英文时用英文，其余一律中文。
    static var current: AppLanguage { Bundle.main.preferredLocalizations.first?.hasPrefix("en") == true ? .en : .zh }

    /// 按语言二选一。
    func pick<T>(_ zh: T, _ en: T) -> T { self == .en ? en : zh }

    /// 格式化日期用的区域：中文固定 zh_CN（和原来一致），英文用英文 + 系统地区。
    var locale: Locale {
        self == .en ? Locale(languageCode: Locale.LanguageCode("en"), languageRegion: Locale.current.region) : Locale(identifier: "zh_CN")
    }
}

/// 说话人默认名。存储里的默认名是中文标记「说话人N」（界面靠它判断还没起名，不改写已存数据），
/// 显示时按界面语言换成「说话人 N / Speaker N」；用户起的名字原样显示。与 Android 的 Speakers 一致。
enum SpeakerNames {
    /// 没认出是谁说的原文在存储和比较里用的名字。
    static let unassignedMarker = "未确认说话人"

    /// 「说话人N」「说话人 N」里的编号；不是默认名时为 nil。
    static func defaultNumber(_ name: String) -> Int? {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard n.hasPrefix("说话人") else { return nil }
        let rest = n.dropFirst(3).trimmingCharacters(in: .whitespaces)
        guard !rest.isEmpty, rest.allSatisfy(\.isASCII), let v = Int(rest), v >= 0 else { return nil }
        return v
    }

    /// 界面上显示的名字。中文下和原来的文字一字不差（保留原来有没有空格）。
    static func display(_ name: String) -> String {
        let n = name.trimmingCharacters(in: .whitespaces)
        if n == unassignedMarker { return String(localized: "未确认说话人") }
        guard let v = defaultNumber(n) else { return name }
        return n.dropFirst(3).first == " " ? String(localized: "说话人 \(v)") : String(localized: "说话人\(v)")
    }

    /// 发给大模型的名字：英文时把默认名换成英文，用户起的名字和中文原样。
    static func prompt(_ name: String, _ lang: AppLanguage) -> String {
        if lang == .zh { return name }
        let n = name.trimmingCharacters(in: .whitespaces)
        if n == unassignedMarker { return "Unconfirmed speaker" }
        return defaultNumber(n).map { "Speaker \($0)" } ?? name
    }
}
