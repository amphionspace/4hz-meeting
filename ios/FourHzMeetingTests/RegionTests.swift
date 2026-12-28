import XCTest
@testable import FourHzMeeting

/// 服务地区：每个地区各存一份 Key 和识别名单；老版本的一组地址和 Key 迁到对应地区。
final class RegionTests: XCTestCase {
    private let cn = StreamEndpoint.production
    private let global = StreamEndpoint.global
    private var suite = ""
    private var prefix = ""
    private var defaults: UserDefaults!

    override func setUp() {
        suite = "region-test-\(UUID().uuidString)"
        prefix = "test-\(UUID().uuidString)-"
        defaults = UserDefaults(suiteName: suite)!
    }

    override func tearDown() {
        for r in Region.allCases { Keychain.write(prefix + "api_key_" + r.rawValue, "") }
        Keychain.write(prefix + "api_key", "")
        defaults.removePersistentDomain(forName: suite)
    }

    private func make(global g: String? = StreamEndpoint.global, locale: String = "zh_CN") -> Settings {
        Settings(defaults: defaults, keyPrefix: prefix, cnDefault: cn, globalDefault: g, locale: Locale(identifier: locale))
    }

    func testPortalSessionSwitchClearsOnlyManagedGlobalKey() throws {
        let settings = make()
        defer { settings.clearConnection() }
        settings.saveConnection(region: .cn, url: cn, key: "mainland")
        settings.saveConnection(region: .global, url: global, key: "manual")
        let account = PortalSession(email: "one@example.invalid", token: "test-session")
        try settings.saveGlobalSession(account)
        try settings.signOutGlobal()
        XCTAssertEqual(settings.apiKey, "manual")
        try settings.saveGlobalSession(account)
        try settings.savePendingKey("pending")
        XCTAssertEqual(make().pendingGlobalKey, "pending")
        settings.saveConnection(region: .global, url: global, key: "managed", managed: true)
        XCTAssertTrue(settings.pendingGlobalKey.isEmpty)
        XCTAssertEqual(make().globalSession, account)
        try settings.saveGlobalSession(PortalSession(email: "two@example.invalid", token: "test-session-2"))
        XCTAssertTrue(settings.keyOf(.global).isEmpty)
        XCTAssertEqual(settings.keyOf(.cn), "mainland")
        settings.clearConnection()
        XCTAssertNil(make().globalSession)
    }

    func testMeetingKeyCreationAndReuse() async throws {
        var keys: [JSON] = [["key_name": "personal"]]
        var creates = 0
        func resolve() async throws -> String {
            try await GlobalPortal.resolveKey { path, body in
                if let body {
                    XCTAssertEqual(body.str("key_name"), "4Hz Meeting")
                    keys.append(["id": 9, "key_name": "4Hz Meeting", "has_secret": true])
                    creates += 1
                } else if path == "user/api-keys" {
                    return ["keys": keys, "limit": 2]
                } else {
                    XCTAssertEqual(path, "user/api-keys/9/secret")
                }
                return ["raw_key": "fixture"]
            }
        }
        let first = try await resolve()
        let second = try await resolve()
        XCTAssertEqual(first, "fixture")
        XCTAssertEqual(first, second)
        XCTAssertEqual(creates, 1)
    }

    func testFirstInstallPicksRegionFromLocale() {
        XCTAssertEqual(make(locale: "zh_CN").region, .cn)
        defaults.removePersistentDomain(forName: suite)
        XCTAssertEqual(make(locale: "en_US").region, .global)
        defaults.removePersistentDomain(forName: suite)
        XCTAssertEqual(make(locale: "en_CN").region, .cn)
        defaults.removePersistentDomain(forName: suite)
        XCTAssertEqual(make(global: nil, locale: "en_US").region, .cn)
    }

    func testKeysAreKeptPerRegion() {
        let s = make()
        s.saveConnection(region: .cn, url: cn, key: "k-cn")
        s.voiceSelection = ["v1": "张三"]
        s.saveConnection(region: .global, url: global, key: "k-global")
        XCTAssertEqual(s.region, .global)
        XCTAssertEqual(s.streamUrl, global)
        XCTAssertEqual(s.apiKey, "k-global")
        XCTAssertTrue(s.voiceSelection.isEmpty)
        XCTAssertTrue(s.supportsVoices)
        s.saveConnection(region: .cn, url: cn, key: "k-cn")
        XCTAssertEqual(s.apiKey, "k-cn")
        XCTAssertEqual(s.voiceSelection, ["v1": "张三"])
        let again = make()
        XCTAssertEqual(again.region, .cn)
        XCTAssertEqual(again.keyOf(.global), "k-global")
    }

    func testChangingKeyClearsThatRegionsSelection() {
        let s = make()
        s.saveConnection(region: .cn, url: cn, key: "a")
        s.voiceSelection = ["v1": "张三"]
        s.saveConnection(region: .cn, url: cn, key: "b")
        XCTAssertTrue(s.voiceSelection.isEmpty)
    }

    func testCustomAddress() {
        let s = make()
        XCTAssertFalse(s.configured(.custom))
        let u = "wss://asr.example.com/v1/multi-speaker-separation/realtime"
        s.saveConnection(region: .custom, url: u, key: "k")
        XCTAssertEqual(s.streamUrl, u)
        XCTAssertTrue(s.configured)
        XCTAssertFalse(s.supportsVoices)
        s.clearConnection()
        XCTAssertFalse(s.configured)
        XCTAssertEqual(s.customUrl, "")
    }

    func testLegacyDefaultMigratesToMainland() {
        defaults.set(cn, forKey: "stream_url")
        defaults.set(["v1": "张三"], forKey: "voice_selection")
        Keychain.write(prefix + "api_key", "old")
        let s = make(locale: "en_US")
        XCTAssertEqual(s.region, .cn)
        XCTAssertEqual(s.apiKey, "old")
        XCTAssertEqual(s.voiceSelection, ["v1": "张三"])
        XCTAssertNil(defaults.string(forKey: "stream_url"))
        XCTAssertEqual(Keychain.read(prefix + "api_key"), "")
    }

    func testLegacyOtherOfficialEnvDropsKey() {
        defaults.set("wss://solution.preview.fourhz.cn/v1/multi-speaker-separation/realtime", forKey: "stream_url")
        Keychain.write(prefix + "api_key", "old")
        let s = make()
        XCTAssertEqual(s.region, .cn)
        XCTAssertFalse(s.configured)
    }

    func testLegacyCustomAddressKeepsKey() {
        let u = "wss://asr.example.com/v1/multi-speaker-separation/realtime"
        defaults.set(u, forKey: "stream_url")
        defaults.set(true, forKey: "stream_override")
        Keychain.write(prefix + "api_key", "old")
        let s = make()
        XCTAssertEqual(s.region, .custom)
        XCTAssertEqual(s.streamUrl, u)
        XCTAssertEqual(s.apiKey, "old")
    }

    func testBuildWithoutGlobalFallsBackToMainland() {
        let s = make()
        s.saveConnection(region: .global, url: global, key: "g")
        XCTAssertEqual(make(global: nil).region, .cn)
    }
}
