import Foundation
import Observation
import Security

/// 密钥只存在钥匙串里（仅本机、不随备份迁移），不写进 UserDefaults 和日志。
enum Keychain {
    private static let service = "ai.fourhz.meeting"

    static func read(_ account: String) -> String {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                    kSecAttrAccount as String: account, kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne]
        var out: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    static func write(_ account: String, _ value: String) {
        let base: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
        SecItemDelete(base as CFDictionary)
        if value.isEmpty { return }
        var add = base
        add[kSecValueData as String] = Data(value.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(add as CFDictionary, nil)
    }

    static func deleteAll() {
        SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service] as CFDictionary)
    }
}

/// 用户设置。转写 Key 和各大模型的 Key 在钥匙串里，其余在 UserDefaults。
@Observable final class Settings {
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let keyPrefix: String

    init(defaults: UserDefaults = .standard, keyPrefix: String = "") {
        self.defaults = defaults
        self.keyPrefix = keyPrefix
        savedUrl = defaults.string(forKey: "stream_url")
        streamOverride = defaults.bool(forKey: "stream_override")
        storedKey = Keychain.read(keyPrefix + "api_key")
        voiceSelection = (defaults.dictionary(forKey: "voice_selection") as? [String: String]) ?? [:]
        nameRegisters = defaults.bool(forKey: "name_registers")
        let ready = defaults.double(forKey: "ready_seconds")
        readySeconds = ready > 0 ? ready : 2
        privacyAccepted = defaults.bool(forKey: "privacy_accepted")
        hotwords = defaults.stringArray(forKey: "hotwords") ?? []
        keepScreenOn = defaults.object(forKey: "keep_screen_on") as? Bool ?? true
        summaryAuto = defaults.bool(forKey: "summary_auto")
        summaryTemplateId = defaults.string(forKey: "summary_template") ?? Templates.builtIn[0].id
        storedModelId = defaults.string(forKey: "summary_model")
        customTemplates = Templates.custom(defaults.array(forKey: "summary_templates") as? [JSON] ?? [])
        models = Self.readModels(defaults, keyPrefix)
    }

    // MARK: 转写服务

    private var savedUrl: String?
    private var streamOverride: Bool
    private var storedKey: String

    var streamUrl: String { StreamEndpoint.resolve(savedUrl, default: StreamEndpoint.buildDefault, explicit: streamOverride) }
    /// 密钥属于保存它时的服务地址；地址变了（如构建换了环境）就当作没配置。
    var apiKey: String { savedUrl == streamUrl ? storedKey : "" }
    var configured: Bool { !apiKey.isEmpty }
    var supportsVoices: Bool { StreamEndpoint.voiceRoot(streamUrl) != nil }

    func saveConnection(url: String, key: String) {
        let u = url.trimmingCharacters(in: .whitespacesAndNewlines), k = key.trimmingCharacters(in: .whitespacesAndNewlines)
        if u != savedUrl || k != apiKey { voiceSelection = [:] }
        savedUrl = u; streamOverride = u != StreamEndpoint.buildDefault; storedKey = k
        defaults.set(u, forKey: "stream_url"); defaults.set(streamOverride, forKey: "stream_override")
        Keychain.write(keyPrefix + "api_key", k)
    }

    func clearConnection() {
        voiceSelection = [:]
        savedUrl = nil; streamOverride = false; storedKey = ""
        defaults.removeObject(forKey: "stream_url"); defaults.removeObject(forKey: "stream_override")
        Keychain.write(keyPrefix + "api_key", "")
    }

    /// 识别名单：开会和导入时比对的声纹（编号 → 姓名），最多 8 人。保存在本机，每场都用；切换服务或凭据即清空。
    var voiceSelection: [String: String] { didSet { defaults.set(voiceSelection, forKey: "voice_selection") } }
    /// 给说话人改名时是否同时存入声纹库（记住上次的选择，默认不勾）。
    var nameRegisters: Bool { didSet { defaults.set(nameRegisters, forKey: "name_registers") } }
    /// 注册门槛（秒），以服务端 ready 里给的为准。
    var readySeconds: Double { didSet { defaults.set(readySeconds, forKey: "ready_seconds") } }
    var privacyAccepted: Bool { didSet { defaults.set(privacyAccepted, forKey: "privacy_accepted") } }
    /// 全局热词，最多 30 个。
    var hotwords: [String] {
        didSet {
            var seen = Set<String>()
            let clean = hotwords.map { String($0.trimmingCharacters(in: .whitespaces).prefix(30)) }.filter { !$0.isEmpty && seen.insert($0).inserted }.prefix(30)
            if Array(clean) != hotwords { hotwords = Array(clean); return }
            defaults.set(hotwords, forKey: "hotwords")
        }
    }
    var keepScreenOn: Bool { didSet { defaults.set(keepScreenOn, forKey: "keep_screen_on") } }

    // MARK: 会议总结

    var summaryAuto: Bool { didSet { defaults.set(summaryAuto, forKey: "summary_auto") } }
    var summaryTemplateId: String { didSet { defaults.set(summaryTemplateId, forKey: "summary_template") } }
    private var storedModelId: String? { didSet { defaults.set(storedModelId, forKey: "summary_model") } }
    var summaryModelId: String {
        get { storedModelId ?? models.first?.id ?? "" }
        set { storedModelId = newValue }
    }
    var customTemplates: [SummaryTemplate] { didSet { defaults.set(Templates.toJson(customTemplates), forKey: "summary_templates") } }
    var templates: [SummaryTemplate] { Templates.builtIn + customTemplates }

    /// 大模型列表（OpenAI 兼容接口），每个的 Key 单独存在钥匙串里。
    var models: [LlmModel] {
        didSet {
            let list = models.map { $0.safe() }
            defaults.set(list.map { ["id": $0.id, "name": $0.name, "base_url": $0.baseUrl, "model": $0.model, "provider": $0.provider] }, forKey: "llm_models")
            for m in list { Keychain.write(keyPrefix + "llm_key_" + m.id, m.key) }
            for old in oldValue where !list.contains(where: { $0.id == old.id }) { Keychain.write(keyPrefix + "llm_key_" + old.id, "") }
        }
    }

    private static func readModels(_ d: UserDefaults, _ prefix: String) -> [LlmModel] {
        (d.array(forKey: "llm_models") as? [[String: String]] ?? []).compactMap { o in
            guard let id = o["id"] else { return nil }
            return LlmModel(id: id, name: o["name"] ?? "", baseUrl: o["base_url"] ?? "", model: o["model"] ?? "",
                            key: Keychain.read(prefix + "llm_key_" + id), provider: o["provider"] ?? Providers.custom).safe()
        }
    }

    /// 清空本机数据时一起清掉设置和钥匙串。
    func reset() {
        for k in defaults.dictionaryRepresentation().keys { defaults.removeObject(forKey: k) }
        Keychain.deleteAll()
        savedUrl = nil; streamOverride = false; storedKey = ""
        voiceSelection = [:]; models = []; customTemplates = []; hotwords = []
        summaryAuto = false; storedModelId = nil; nameRegisters = false
    }
}
