import XCTest

/// 连真实转写服务的验收（默认跳过）：设置环境变量 TEST_RUNNER_FOURHZ_KEY_CN / TEST_RUNNER_FOURHZ_KEY_GLOBAL 后运行。
/// 依次连接中国大陆、海外服务，看声纹管理页，再导入一段录音（先放到 App 文稿目录，文件名由 TEST_RUNNER_IMPORT_FILE 给出）转写到出字。
/// Key 只从环境变量读，不写进代码和截图（输入框是密文）。
final class ServiceTests: XCTestCase {
    private var app: XCUIApplication!
    private var step = 0
    private let env = ProcessInfo.processInfo.environment

    func testRegionsVoiceprintsAndImport() throws {
        let cn = env["FOURHZ_KEY_CN"] ?? "", global = env["FOURHZ_KEY_GLOBAL"] ?? ""
        try XCTSkipIf(cn.isEmpty && global.isEmpty, "没有提供 Key，跳过真实服务验收")
        continueAfterFailure = false
        let file = env["IMPORT_FILE"] ?? ""

        if !global.isEmpty {
            connect(region: "海外", key: global)
            voiceprints("global")
            if !file.isEmpty { importAndCheck(file, "global") }
        }
        if !cn.isEmpty {
            connect(region: "中国大陆", key: cn)
            voiceprints("cn")
            if !file.isEmpty { importAndCheck(file, "cn") }
        }
    }

    /// 现场开会：TEST_RUNNER_LIVE_SECONDS 秒后结束（期间由外部对着麦克风播放录音），检查存下的会议有文字。
    func testLiveMeeting() throws {
        let seconds = UInt32(env["LIVE_SECONDS"] ?? "") ?? 0
        try XCTSkipIf(seconds == 0, "没有设置 LIVE_SECONDS，跳过现场开会验收")
        launch()
        app.buttons["开始会议"].tap()
        XCTAssertTrue(app.buttons["结束会议"].waitForExistence(timeout: 10))
        sleep(seconds / 2); shot("live-mid")
        sleep(seconds - seconds / 2); shot("live-end")
        app.buttons["结束会议"].tap()
        if app.alerts.firstMatch.waitForExistence(timeout: 3) { app.alerts.firstMatch.buttons["结束"].tap() }
        XCTAssertTrue(app.searchFields["在这场会里搜索"].waitForExistence(timeout: 60), "会议没有保存")
        sleep(2); shot("live-saved")
        XCTAssertTrue(app.buttons["只播放这一句"].firstMatch.exists, "现场开会没有出字")
    }

    /// 导入录音并转写到出字（按录音原速，90 秒的录音约 2 分钟）。
    private func importAndCheck(_ file: String, _ tag: String) {
        launch(["-importFile", file])
        let start = app.buttons["开始转写"]
        XCTAssertTrue(start.waitForExistence(timeout: 8))
        start.tap()
        sleep(15); shot("importing-\(tag)")
        let search = app.searchFields["在这场会里搜索"]
        XCTAssertTrue(search.waitForExistence(timeout: 300), "导入转写没有完成")
        sleep(2); shot("import-detail-\(tag)")
        XCTAssertTrue(app.buttons["只播放这一句"].firstMatch.exists, "导入后没有出字")
        XCTAssertFalse(app.staticTexts["转写不完整"].exists)
    }

    private func launch(_ extra: [String] = []) {
        app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-privacy_accepted", "YES"] + extra
        app.launch()
        if app.buttons["继续"].waitForExistence(timeout: 3) { app.buttons["继续"].tap(); back() }
    }

    private func connect(region: String, key: String) {
        launch(["-route", "connect"])
        XCTAssertTrue(app.navigationBars["连接转写服务"].waitForExistence(timeout: 5))
        if app.buttons["使用 4Hz 服务"].exists { app.buttons["使用 4Hz 服务"].tap() }
        app.buttons[region].firstMatch.tap()
        let field = app.secureTextFields.firstMatch
        field.tap()
        // 已保存过的 Key 先删掉再填
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 64))
        field.typeText(key)
        shot("connect-\(region)")
        app.buttons["测试并保存"].tap()
        // 连上并收到 ready 才保存，保存后返回上一页
        let title = app.navigationBars["连接转写服务"]
        let deadline = Date().addingTimeInterval(30)
        while title.exists && Date() < deadline { sleep(1) }
        if title.exists { shot("connect-failed-\(region)"); XCTFail("连接\(region)服务没有成功"); return }
        launch(["-route", "settings"])
        sleep(2)
        shot("settings-\(region)")
        let shown = NSPredicate(format: "label CONTAINS %@", region)
        XCTAssertTrue(app.descendants(matching: .any).matching(shown).firstMatch.exists, "设置页没有显示\(region)")
    }

    private func voiceprints(_ tag: String) {
        let cell = app.buttons["声纹管理"].firstMatch
        XCTAssertTrue(cell.waitForExistence(timeout: 5))
        cell.tap()
        sleep(4)
        shot("voiceprints-\(tag)")
        XCTAssertFalse(app.staticTexts["读取声纹库失败，请重试"].exists, "声纹库读取失败")
        XCTAssertFalse(app.staticTexts["当前服务不支持声纹库"].exists)
    }

    private func back() {
        let b = app.buttons["BackButton"].firstMatch
        if b.exists { b.tap() }
        sleep(1)
    }

    private func shot(_ name: String) {
        step += 1
        let file = String(format: "svc-%02d-%@", step, name)
        let png = app.screenshot().pngRepresentation
        let a = XCTAttachment(data: png, uniformTypeIdentifier: "public.png")
        a.name = file; a.lifetime = .keepAlways; add(a)
        if let dir = env["SHOT_DIR"] { try? png.write(to: URL(fileURLWithPath: dir).appendingPathComponent(file + ".png")) }
    }
}
