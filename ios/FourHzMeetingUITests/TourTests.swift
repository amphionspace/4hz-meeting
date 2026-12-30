import XCTest

/// 模拟器验收：中英文各走一遍主要页面并截图（首次进入 → 连接 → 首页 → 详情、单句播放、会内搜索、总结 →
/// 全部搜索 → 设置各子页 → 开会、结束保存）。示例数据来自调试包的 `-seedDemo`，不连真实服务。
/// 截图作为测试附件保存；设置环境变量 TEST_RUNNER_SHOT_DIR 时同时写到该目录。
final class TourTests: XCTestCase {
    private struct L {
        let lang: String, cont: String, connectTitle: String, settings: String, search: String, start: String
        let demo: String, playLine: String, summary: String, text: String, searchIn: String, word: String
        let hotwords: String, models: String, templates: String, privacy: String, recordOnly: String, newTemplate: String, cancel: String
        let end: String, endConfirm: String, back: String
    }
    private static let zh = L(lang: "zh-Hans", cont: "注册或登录", connectTitle: "创建账号", settings: "设置", search: "搜索会议文字",
                              start: "开始会议", demo: "产品周例会", playLine: "只播放这一句", summary: "总结", text: "文字",
                              searchIn: "在这场会里搜索", word: "周五", hotwords: "热词", models: "大模型", templates: "总结模板",
                              privacy: "录音与隐私", recordOnly: "只录音", newTemplate: "新建模板", cancel: "取消", end: "结束会议", endConfirm: "结束", back: "返回")
    private static let en = L(lang: "en", cont: "Sign up or sign in", connectTitle: "Create your account", settings: "Settings",
                              search: "Search meeting text", start: "Start meeting", demo: "Weekly sync", playLine: "Play this line only",
                              summary: "Summary", text: "Text", searchIn: "Search this meeting", word: "Friday", hotwords: "Hotwords",
                              models: "AI models", templates: "Summary templates", privacy: "Recording and privacy",
                              recordOnly: "Recording only", newTemplate: "New template", cancel: "Cancel", end: "End meeting", endConfirm: "End", back: "Back")

    private var app: XCUIApplication!
    private var lang = ""
    private var step = 0

    func testTourChinese() throws { try tour(Self.zh) }
    func testTourEnglish() throws { try tour(Self.en) }

    private func tour(_ l: L) throws {
        continueAfterFailure = true
        lang = l.lang
        app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(\(l.lang))", "-AppleLocale", l.lang == "en" ? "en_US" : "zh_CN", "-seedDemo", "YES"]
        app.launch()

        // 首次进入
        if app.buttons[l.cont].waitForExistence(timeout: 5) {
            shot("welcome")
            app.buttons[l.cont].tap()
        }
        XCTAssertTrue(app.staticTexts[l.connectTitle].waitForExistence(timeout: 5))
        shot("connect")
        back()
        XCTAssertTrue(app.buttons[l.start].waitForExistence(timeout: 5))
        shot("home")

        // 未完成注册时，重新启动应回到创建账号页，仍可返回查看本机录音。
        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts[l.connectTitle].waitForExistence(timeout: 5))
        back()
        XCTAssertTrue(app.buttons[l.start].waitForExistence(timeout: 5))

        // 详情：单句播放、会内搜索、总结
        app.staticTexts[l.demo].firstMatch.tap()
        XCTAssertTrue(app.buttons[l.playLine].firstMatch.waitForExistence(timeout: 5))
        shot("detail")
        app.buttons[l.playLine].firstMatch.tap()
        sleep(1)
        shot("detail-playing")
        let field = app.searchFields.firstMatch.exists ? app.searchFields.firstMatch : app.textFields[l.searchIn]
        if field.waitForExistence(timeout: 3) {
            field.tap(); field.typeText(l.word + "\n")
            sleep(1)
            shot("detail-search")
        } else { XCTFail("没有找到会内搜索框") }
        app.buttons[l.summary].firstMatch.tap()
        sleep(1)
        shot("detail-summary")
        if let dir = ProcessInfo.processInfo.environment["SHOT_DIR"] {
            try? app.debugDescription.write(toFile: dir + "/tree.txt", atomically: true, encoding: .utf8)
        }
        back()

        // 全部会议搜索
        app.buttons[l.search].tap()
        let all = app.searchFields.firstMatch.exists ? app.searchFields.firstMatch : app.textFields.firstMatch
        XCTAssertTrue(all.waitForExistence(timeout: 5))
        all.tap(); all.typeText(l.word + "\n")
        sleep(1)
        shot("search")
        let count = l.lang == "en" ? "\(l.demo) · 1 match" : "\(l.demo) · 1 处"
        XCTAssertTrue(app.staticTexts[count].exists, "搜索结果的条数文案不对")
        back()

        // 设置及子页
        app.buttons[l.settings].tap()
        XCTAssertTrue(app.staticTexts[l.hotwords].waitForExistence(timeout: 5))
        shot("settings")
        app.swipeUp()
        shot("settings-bottom")
        app.swipeDown()
        for (name, label) in [("hotwords", l.hotwords), ("models", l.models), ("templates", l.templates)] {
            tapAny(label); sleep(1); shot(name)
            if name == "templates" {
                tapAny(l.newTemplate); sleep(1); shot("template-new")
                if app.buttons[l.cancel].exists { app.buttons[l.cancel].tap() } else { back() }
                sleep(1)
            }
            back()
        }
        app.swipeUp()
        tapAny(l.privacy); sleep(1); shot("privacy"); back()
        back()

        // 开会（未连接：只录音），结束后打开详情
        app.buttons[l.start].tap()
        if app.alerts.firstMatch.waitForExistence(timeout: 3) {
            shot("need-connect")
            app.alerts.firstMatch.buttons[l.recordOnly].tap()
        }
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        if springboard.alerts.firstMatch.waitForExistence(timeout: 4) {
            shot("mic-permission")
            springboard.alerts.firstMatch.buttons.element(boundBy: 1).tap()
        }
        let end = app.buttons[l.end]
        if end.waitForExistence(timeout: 8) {
            sleep(3)
            shot("live")
            end.tap()
            if app.alerts.firstMatch.waitForExistence(timeout: 3) { shot("end-confirm"); app.alerts.firstMatch.buttons[l.endConfirm].tap() }
            sleep(4)
            shot("saved")
        } else {
            shot("live-missing")
            XCTFail("没有进入会议页")
        }
    }

    private func tapAny(_ label: String) {
        for q in [app.buttons, app.cells, app.staticTexts] where q[label].firstMatch.exists { q[label].firstMatch.tap(); return }
        XCTFail("找不到「\(label)」")
    }

    private func back() {
        let b = app.buttons["BackButton"].firstMatch
        // 搜索框激活时返回键被收起：先关掉搜索
        for close in ["关闭", "Close"] where !b.isHittable {
            let c = app.navigationBars.buttons[close].firstMatch
            if c.exists { c.tap(); sleep(1) }
        }
        if b.exists { b.tap() } else { app.navigationBars.firstMatch.buttons.element(boundBy: 0).tap() }
        sleep(1)
    }

    private func shot(_ name: String) {
        step += 1
        let file = String(format: "%@-%02d-%@", lang, step, name)
        let png = app.screenshot().pngRepresentation
        let a = XCTAttachment(data: png, uniformTypeIdentifier: "public.png")
        a.name = file; a.lifetime = .keepAlways; add(a)
        if let dir = ProcessInfo.processInfo.environment["SHOT_DIR"] {
            try? png.write(to: URL(fileURLWithPath: dir).appendingPathComponent(file + ".png"))
        }
    }
}
