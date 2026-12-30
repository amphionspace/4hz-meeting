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

    @discardableResult static func write(_ account: String, _ value: String) -> Bool {
        let base: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
        if value.isEmpty {
            let status = SecItemDelete(base as CFDictionary)
            return status == errSecSuccess || status == errSecItemNotFound
        }
        var add = base
        add[kSecValueData as String] = Data(value.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let status = SecItemAdd(add as CFDictionary, nil)
        if status == errSecDuplicateItem {
            return SecItemUpdate(base as CFDictionary, [kSecValueData as String: Data(value.utf8)] as CFDictionary) == errSecSuccess
        }
        return status == errSecSuccess
    }

    static func deleteAll() {
        SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service] as CFDictionary)
    }
}

/// 用户设置。转写 Key 和各大模型的 Key 在钥匙串里，其余在 UserDefaults。
@Observable final class Settings {
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let keyPrefix: String

    init(defaults: UserDefaults = .standard, keyPrefix: String = "",
         cnDefault: String = StreamEndpoint.production, globalDefault: String? = StreamEndpoint.global, locale: Locale = .current) {
        self.defaults = defaults
        self.keyPrefix = keyPrefix
        self.cnDefault = cnDefault
        self.globalDefault = globalDefault
        Self.migrateRegion(defaults, keyPrefix, cnDefault: cnDefault, globalDefault: globalDefault, locale: locale)
        let r = Region(rawValue: defaults.string(forKey: "region") ?? "") ?? .cn
        // 旧地区仅参与迁移。上架版始终使用当前构建指定的海外账号空间。
        let current = globalDefault == nil ? (r == .global ? Region.cn : r) : Region.global
        region = current
        customUrl = defaults.string(forKey: "custom_url") ?? ""
        let savedSession = Keychain.read(keyPrefix + "global_session")
        globalSession = try? JSONDecoder().decode(PortalSession.self, from: Data(savedSession.utf8))
        keys = Dictionary(uniqueKeysWithValues: Region.allCases.map { ($0, Keychain.read(keyPrefix + "api_key_" + $0.rawValue)) })
        voiceSelection = (defaults.dictionary(forKey: "voice_selection_" + current.rawValue) as? [String: String]) ?? [:]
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

    @ObservationIgnored private let cnDefault: String
    @ObservationIgnored private let globalDefault: String?
    private var keys: [Region: String]

    /// 构建是否提供海外服务（只有正式环境有）。
    var hasGlobal: Bool { globalDefault != nil }
    /// 当前服务地区。切换只换用哪套地址和 Key，另一个地区的 Key、识别名单都保留。
    private(set) var region: Region {
        didSet {
            defaults.set(region.rawValue, forKey: "region")
            voiceSelection = (defaults.dictionary(forKey: "voice_selection_" + region.rawValue) as? [String: String]) ?? [:]
        }
    }
    /// 自定义（自建或其他环境）地址；没填过时为空。
    private(set) var customUrl: String

    func urlOf(_ r: Region) -> String {
        switch r {
        case .cn: cnDefault
        case .global: globalDefault ?? cnDefault
        case .custom: customUrl.isEmpty ? cnDefault : customUrl
        }
    }
    func keyOf(_ r: Region) -> String { keys[r] ?? "" }
    func configured(_ r: Region) -> Bool { !keyOf(r).isEmpty && (r != .custom || !customUrl.isEmpty) }

    var streamUrl: String { urlOf(region) }
    var apiKey: String { keyOf(region) }
    var globalManaged: Bool { defaults.bool(forKey: "global_managed") }
    // 首页在未登录时只读取会话。钥匙串写入成功后要同步通知所有观察者。
    private(set) var globalSession: PortalSession?

    func saveGlobalSession(_ session: PortalSession) throws {
        let data = try JSONEncoder().encode(session)
        if globalSession?.email != session.email {
            try signOutGlobal()
            if !keyOf(.global).isEmpty {
                guard Keychain.write(keyPrefix + "api_key_global", "") else { throw PortalFailure.save }
                keys[.global] = ""
                voiceSelection = [:]
            }
        }
        guard Keychain.write(keyPrefix + "global_session", String(decoding: data, as: UTF8.self)) else { throw PortalFailure.save }
        globalSession = session
    }

    func signOutGlobal() throws {
        if globalManaged || globalSession != nil {
            guard Keychain.write(keyPrefix + "api_key_global", "") else { throw PortalFailure.save }
            keys[.global] = ""
            defaults.removeObject(forKey: "voice_selection_global")
            if region == .global { voiceSelection = [:] }
            defaults.removeObject(forKey: "global_managed")
        }
        Keychain.write(keyPrefix + "global_pending", "")
        guard Keychain.write(keyPrefix + "global_session", "") else { throw PortalFailure.save }
        globalSession = nil
    }
    var configured: Bool { configured(region) }
    var supportsVoices: Bool { StreamEndpoint.voiceRoot(streamUrl) != nil }

    /// 测试通过后保存某个地区的连接并切换到它。换了 Key 或地址时，这个地区的识别名单清空（声纹编号只在同一个账号下有效）。
    @discardableResult func saveConnection(region r: Region, url: String, key: String, managed: Bool = false) -> Bool {
        let u = url.trimmingCharacters(in: .whitespacesAndNewlines), k = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let changed = k != keyOf(r) || (r == .custom && u != customUrl)
        guard Keychain.write(keyPrefix + "api_key_" + r.rawValue, k) else { return false }
        keys[r] = k
        if r == .global {
            defaults.set(managed, forKey: "global_managed")
            Keychain.write(keyPrefix + "global_pending", "")
            if !managed {
                Keychain.write(keyPrefix + "global_session", "")
                globalSession = nil
            }
        }
        if r == .custom { customUrl = u; defaults.set(u, forKey: "custom_url") }
        if changed { defaults.removeObject(forKey: "voice_selection_" + r.rawValue) }
        if region == r { voiceSelection = changed ? [:] : voiceSelection } else { region = r }
        return true
    }

    /// 清空所有地区的连接。
    func clearConnection() {
        try? signOutGlobal()
        for r in Region.allCases {
            Keychain.write(keyPrefix + "api_key_" + r.rawValue, "")
            defaults.removeObject(forKey: "voice_selection_" + r.rawValue)
        }
        keys = [:]; customUrl = ""; defaults.removeObject(forKey: "custom_url")
        voiceSelection = [:]
    }

    /// 老版本（0.5.0）只有一组地址和 Key：按地址归到对应地区，Key 挪过去，识别名单跟着走。只做一次。
    private static func migrateRegion(_ d: UserDefaults, _ prefix: String, cnDefault: String, globalDefault: String?, locale: Locale) {
        if d.string(forKey: "region") != nil { return }
        let saved = d.string(forKey: "stream_url")
        let key = Keychain.read(prefix + "api_key")
        let override = d.bool(forKey: "stream_override")
        let r: Region
        if key.isEmpty && (saved ?? "").isEmpty {
            r = Region.initial(language: locale.language.languageCode?.identifier ?? "", region: locale.region?.identifier, hasGlobal: globalDefault != nil)
        } else {
            r = Region.legacy(saved: saved, override: override, cnDefault: cnDefault, globalDefault: globalDefault)
        }
        // 老版本里 Key 只在「存的地址 = 实际使用的地址」时有效；随环境迁走的旧官方地址的 Key 本来就不再使用，不搬过来
        let keyValid = r != .cn || (saved ?? "").isEmpty || saved == cnDefault
        if !key.isEmpty && keyValid { Keychain.write(prefix + "api_key_" + r.rawValue, key) }
        if r == .custom, let saved, !saved.isEmpty { d.set(saved, forKey: "custom_url") }
        if keyValid, let sel = d.dictionary(forKey: "voice_selection") { d.set(sel, forKey: "voice_selection_" + r.rawValue) }
        Keychain.write(prefix + "api_key", "")
        for k in ["stream_url", "stream_override", "voice_selection"] { d.removeObject(forKey: k) }
        d.set(r.rawValue, forKey: "region")
    }

    /// 识别名单：开会和导入时比对的声纹（编号 → 姓名），最多 8 人。保存在本机，每场都用；切换服务或凭据即清空。
    var voiceSelection: [String: String] { didSet { defaults.set(voiceSelection, forKey: "voice_selection_" + region.rawValue) } }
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
        globalSession = nil
        keys = [:]; customUrl = ""; region = .global
        voiceSelection = [:]; models = []; customTemplates = []; hotwords = []
        summaryAuto = false; storedModelId = nil; nameRegisters = false
        defaults.removeObject(forKey: "region")
    }
}
