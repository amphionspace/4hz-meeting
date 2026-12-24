import Foundation

/// 服务地区：中国大陆（fourhz.cn）和海外（fourhz.ai）是两套独立的服务，Key 和声纹库互不通用，
/// 所以每个地区各存一份 Key 和识别名单。`custom` 是自建或其他环境的地址，同样单独存 Key。与 Android 的 Region 一致。
enum Region: String, CaseIterable, Identifiable {
    case cn, global, custom

    var id: String { rawValue }

    var name: String {
        switch self {
        case .cn: String(localized: "中国大陆")
        case .global: String(localized: "海外")
        case .custom: String(localized: "自建服务")
        }
    }

    /// 老版本只有一组 stream_url / api_key：没改过地址或用的是构建默认地址的归到中国大陆，其余归到自定义。
    static func legacy(saved: String?, override: Bool, cnDefault: String, globalDefault: String?) -> Region {
        guard let saved, !saved.trimmingCharacters(in: .whitespaces).isEmpty, saved != cnDefault else { return .cn }
        if let globalDefault, saved == globalDefault { return .global }
        // 没明确改过、只是旧的官方地址，会随构建环境迁到默认地址
        if !override && saved.hasPrefix("wss://solution.") && saved.contains(".fourhz.cn/") { return .cn }
        return .custom
    }

    /// 第一次安装：系统是中文或地区在中国大陆时默认中国大陆，否则默认海外；构建不提供海外时一律中国大陆。
    static func initial(language: String, region: String?, hasGlobal: Bool) -> Region {
        !hasGlobal || language.hasPrefix("zh") || region == "CN" ? .cn : .global
    }
}
