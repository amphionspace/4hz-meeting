import Observation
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

    func testHomeObservesLoginBeforeKeyBindingAndSignOut() throws {
        let settings = make()
        defer { settings.clearConnection() }
        let account = PortalSession(email: "existing@example.invalid", token: "fixture")
        let signedIn = expectation(description: "登录后刷新首页注册提示")
        withObservationTracking {
            XCTAssertNil(settings.globalSession)
        } onChange: {
            signedIn.fulfill()
        }
        try settings.saveGlobalSession(account)
        wait(for: [signedIn], timeout: 1)
        XCTAssertEqual(settings.globalSession, account)
        XCTAssertFalse(settings.configured)

        XCTAssertTrue(settings.saveConnection(region: .global, url: global, key: "app-key", managed: true))
        let restored = make()
        XCTAssertEqual(restored.globalSession, account)
        XCTAssertEqual(restored.apiKey, "app-key")
        let signedOut = expectation(description: "退出后恢复注册入口")
        withObservationTracking {
            XCTAssertEqual(restored.globalSession, account)
        } onChange: {
            signedOut.fulfill()
        }
        try restored.signOutGlobal()
        wait(for: [signedOut], timeout: 1)
        XCTAssertNil(restored.globalSession)
        XCTAssertFalse(restored.configured)
    }

    func testPortalSessionSwitchClearsOnlyManagedGlobalKey() throws {
        let settings = make()
        defer { settings.clearConnection() }
        settings.saveConnection(region: .cn, url: cn, key: "mainland")
        settings.saveConnection(region: .global, url: global, key: "manual")
        let account = PortalSession(email: "one@example.invalid", token: "test-session")
        try settings.saveGlobalSession(account)
        try settings.signOutGlobal()
        XCTAssertTrue(settings.apiKey.isEmpty)
        try settings.saveGlobalSession(account)
        settings.saveConnection(region: .global, url: global, key: "managed", managed: true)
        XCTAssertEqual(make().globalSession, account)
        try settings.saveGlobalSession(PortalSession(email: "two@example.invalid", token: "test-session-2"))
        XCTAssertTrue(settings.keyOf(.global).isEmpty)
        XCTAssertEqual(settings.keyOf(.cn), "mainland")
        settings.clearConnection()
        XCTAssertNil(make().globalSession)
    }

    func testMeetingSetupChecksIdentityAndKey() throws {
        let session = PortalSession(email: "me@example.com", token: "fixture")
        var data: JSON = ["email": session.email, "key_id": 7, "raw_key": "fixture", "currency": "USD",
                          "balance": 0, "offer": ["state": "claimed", "name": "Welcome"]]
        let setup = try GlobalPortal.parseSetup(data, session: session)
        XCTAssertEqual(setup.state, "claimed")
        XCTAssertEqual(setup.balance, "USD 0")
        data["email"] = "other@example.com"
        XCTAssertThrowsError(try GlobalPortal.parseSetup(data, session: session))
        data["email"] = session.email
        data["raw_key"] = ""
        XCTAssertThrowsError(try GlobalPortal.parseSetup(data, session: session))
    }

    func testStoreUsesGlobalForEveryLocale() {
        XCTAssertEqual(make(locale: "zh_CN").region, .global)
        defaults.removePersistentDomain(forName: suite)
        XCTAssertEqual(make(locale: "en_US").region, .global)
        defaults.removePersistentDomain(forName: suite)
        XCTAssertEqual(make(locale: "en_CN").region, .global)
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
        XCTAssertEqual(again.region, .global)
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
        XCTAssertEqual(s.region, .global)
        XCTAssertTrue(s.apiKey.isEmpty)
        XCTAssertEqual(s.keyOf(.cn), "old")
        XCTAssertTrue(s.voiceSelection.isEmpty)
        XCTAssertNil(defaults.string(forKey: "stream_url"))
        XCTAssertEqual(Keychain.read(prefix + "api_key"), "")
    }

    func testLegacyOtherOfficialEnvDropsKey() {
        defaults.set("wss://solution.preview.fourhz.cn/v1/multi-speaker-separation/realtime", forKey: "stream_url")
        Keychain.write(prefix + "api_key", "old")
        let s = make()
        XCTAssertEqual(s.region, .global)
        XCTAssertFalse(s.configured)
    }

    func testLegacyCustomAddressKeepsKey() {
        let u = "wss://asr.example.com/v1/multi-speaker-separation/realtime"
        defaults.set(u, forKey: "stream_url")
        defaults.set(true, forKey: "stream_override")
        Keychain.write(prefix + "api_key", "old")
        let s = make()
        XCTAssertEqual(s.region, .global)
        XCTAssertEqual(s.keyOf(.custom), "old")
        XCTAssertTrue(s.apiKey.isEmpty)
    }

    func testBuildWithoutGlobalFallsBackToMainland() {
        let s = make()
        s.saveConnection(region: .global, url: global, key: "g")
        XCTAssertEqual(make(global: nil).region, .cn)
    }
}
