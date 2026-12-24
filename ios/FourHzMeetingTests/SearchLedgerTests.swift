import XCTest
@testable import FourHzMeeting

final class SearchLedgerTests: XCTestCase {
    func testEnglishSnippetDoesNotCutWords() {
        let text = "My part is more than half done, and I can hand it in by Friday."
        let hit = TranscriptSearch.ranges(text, "Friday")[0]
        let (s, r) = TranscriptSearch.snippet(text, hit)
        XCTAssertEqual(s, "…hand it in by Friday.")
        XCTAssertEqual(Array(s)[r].map(String.init).joined(), "Friday")
    }

    func testSearchFoldsCaseAndFullWidth() {
        XCTAssertEqual(TranscriptSearch.ranges("ＴｅｓｔFlight 和 testflight", "TESTFLIGHT"), [0..<10, 13..<23])
        XCTAssertEqual(TranscriptSearch.ranges("内测包", "  "), [])
        XCTAssertEqual(TranscriptSearch.ranges("aaaa", "aa"), [0..<2, 2..<4])
    }

    func testRangesCountCharactersNotBytes() {
        // emoji 和中文都按一个字计，高亮位置才不会错位。
        XCTAssertEqual(TranscriptSearch.ranges("👍好的，上架", "上架"), [4..<6])
    }

    func testSegmentPadsAndClamps() {
        func check(_ s: TranscriptSearch.Segment?, _ a: Double, _ b: Double, line: UInt = #line) {
            XCTAssertEqual(s?.start ?? -1, a, accuracy: 1e-9, line: line); XCTAssertEqual(s?.end ?? -1, b, accuracy: 1e-9, line: line)
        }
        let l = SavedLine(speakerId: "a", start: 10, end: 12, text: "")
        check(TranscriptSearch.segment(l, duration: 0), 9.7, 12.3)
        check(TranscriptSearch.segment(l, duration: 12.1), 9.7, 12.1)
        check(TranscriptSearch.segment(SavedLine(speakerId: "a", start: 0.1, end: 0.1, text: ""), duration: 0), 0, 1.9)
        XCTAssertNil(TranscriptSearch.segment(SavedLine(speakerId: "a", start: 30, end: 31, text: ""), duration: 20))
    }

    func testSnippetKeepsHighlightAligned() {
        let text = String(repeating: "前", count: 30) + "热词" + String(repeating: "后", count: 30)
        let (s, r) = TranscriptSearch.snippet(text, 30..<32, context: 4)
        XCTAssertEqual(s, "…前前前前热词后后后后…")
        XCTAssertEqual(Array(s)[r].map(String.init).joined(), "热词")
    }

    func testLedgerResendsOnlyUnacked() {
        var l = ResumeLedger(maxBytes: 10)
        XCTAssertEqual(l.add(Data(count: 4)), 1)
        XCTAssertEqual(l.add(Data(count: 4)), 2)
        XCTAssertNil(l.add(Data(count: 4)), "缓存满了不能跳号")
        l.ack(1)
        XCTAssertEqual(l.pendingBytes, 4)
        XCTAssertEqual(l.after(0)?.seq, 2)
        XCTAssertEqual(l.add(Data(count: 4)), 3)
        l.ack(99)
        XCTAssertEqual(l.acked, 3)
        XCTAssertTrue(l.allAcked)
    }

    func testLedgerSkipsReplayedEvents() {
        var l = ResumeLedger()
        XCTAssertTrue(l.accept(1))
        XCTAssertTrue(l.accept(2))
        XCTAssertFalse(l.accept(2))
        XCTAssertFalse(l.accept(1))
        XCTAssertTrue(l.accept(nil))
        XCTAssertTrue(l.accept(3))
    }
}
