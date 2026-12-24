import XCTest
@testable import FourHzMeeting

/// 英文界面下，内置模板和总结提示词不能夹带中文，模板编号和中文版一致（已保存的默认模板继续有效）。与 Android 的 EnglishContentTest 对应。
final class EnglishContentTests: XCTestCase {
    /// 汉字和常见全角标点（、：「」（）等）。
    private func hasCJK(_ s: String) -> Bool {
        s.range(of: "[\\u4e00-\\u9fa5\\u3000-\\u303f\\uff00-\\uffef]", options: .regularExpression) != nil
    }

    private let meeting = Meeting(id: "m", title: "Weekly sync", createdAt: Date(timeIntervalSince1970: 1_700_000_000), durationSeconds: 3725,
                                  status: .complete, reason: nil, imported: false,
                                  speakers: [SavedSpeaker(id: "a", label: 1, name: "说话人1"), SavedSpeaker(id: "b", label: 2, name: "Alice")],
                                  lines: [SavedLine(speakerId: "a", start: 1, end: 2, text: "Let's start."),
                                          SavedLine(speakerId: "b", start: 3, end: 4, text: "OK."),
                                          SavedLine(speakerId: "x", start: 5, end: 6, text: "Hmm.")])

    func testBuiltInTemplatesKeepIdsAndAreEnglish() {
        let zh = Templates.builtIn(.zh), en = Templates.builtIn(.en)
        XCTAssertEqual(zh.map(\.id), en.map(\.id))
        XCTAssertEqual(zh.map(\.sections.count), en.map(\.sections.count))
        for t in en {
            XCTAssertTrue(t.builtIn)
            XCTAssertFalse(hasCJK(t.name + t.description + t.prompt), t.id)
        }
        XCTAssertFalse(hasCJK(SummaryPrompt.system(.en)))
    }

    func testEnglishPromptsHaveNoChinese() {
        let transcript = SummaryPrompt.transcript(meeting, lang: .en)
        XCTAssertEqual(transcript, "[00:01] Speaker 1: Let's start.\n[00:03] Alice: OK.\n[00:05] Unconfirmed speaker: Hmm.")
        XCTAssertEqual(SummaryPrompt.spoken(3725, lang: .en), "1 hour 2 minutes")
        XCTAssertEqual(SummaryPrompt.spoken(61, lang: .en), "1 minute 1 second")
        let template = Templates.builtIn(.en)[0]
        for text in [SummaryPrompt.header(meeting, glossary: ["Kubernetes"], lang: .en),
                     SummaryPrompt.final(meeting, template, transcript, condensed: true, glossary: ["Kubernetes"], lang: .en),
                     SummaryPrompt.final(meeting, template, transcript, condensed: false, lang: .en),
                     SummaryPrompt.condense(meeting, 0, 2, transcript, glossary: ["Kubernetes"], lang: .en)] {
            XCTAssertFalse(hasCJK(text), text)
        }
    }

    /// 中文提示词和原来一样：默认名原样（存储里的「说话人1」）、全角冒号。
    func testChinesePromptUnchanged() {
        XCTAssertEqual(SummaryPrompt.transcript(meeting, lang: .zh), "[00:01] 说话人1：Let's start.\n[00:03] Alice：OK.\n[00:05] 未确认说话人：Hmm.")
        XCTAssertEqual(SummaryPrompt.spoken(3725, lang: .zh), "1 小时 2 分钟")
        XCTAssertTrue(SummaryPrompt.header(meeting, lang: .zh).contains("发言人：说话人1、Alice"))
    }

    func testDefaultSpeakerNames() {
        XCTAssertEqual(SpeakerNames.defaultNumber("说话人3"), 3)
        XCTAssertEqual(SpeakerNames.defaultNumber("说话人 12"), 12)
        XCTAssertNil(SpeakerNames.defaultNumber("说话人张三"))
        XCTAssertNil(SpeakerNames.defaultNumber("Alice"))
        XCTAssertEqual(SpeakerNames.prompt("说话人 2", .en), "Speaker 2")
        XCTAssertEqual(SpeakerNames.prompt("说话人 2", .zh), "说话人 2")
        XCTAssertEqual(SpeakerNames.display("Alice"), "Alice")
    }

    func testReviewMarkFollowsLanguage() {
        XCTAssertEqual(MeetingReducer(lang: .zh).reviewMark, "【待核对】")
        XCTAssertEqual(MeetingReducer(lang: .en).reviewMark, "[Check] ")
    }
}
