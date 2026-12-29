import XCTest
@testable import FourHzMeeting

final class PlaybackTimelineTests: XCTestCase {
    private func row(_ text: String, _ start: Double, _ end: Double) -> SavedLine {
        SavedLine(speakerId: "a", start: start, end: end, text: text)
    }

    func testSharedWindowSelectionAndBoundary() {
        let timeline = PlaybackTimeline([row("第一位", 0, 20), row("第二位", 0, 20), row("下一段", 20, 40)])
        let active = timeline.active(at: 19, selected: nil)
        XCTAssertTrue(timeline.highlighted(1, active: active, selected: nil))
        XCTAssertFalse(timeline.highlighted(0, active: 1, selected: 1))
        XCTAssertEqual(timeline.active(at: 20, selected: 1), 2)
        XCTAssertNil(timeline.active(at: 40, selected: nil))
    }

    func testRecoveredTurnStopsBeforeNextSpeakerAndKeepsOriginalIndex() {
        let lines = [row("切换到下一位", 140, 146), row("请核对 SDK 版本", 140, 146)]
        let old = [row("请核对SDK版本", 139, 146), row("切换到下一位", 142, 146)]
        let timeline = PlaybackTimeline(lines, reference: old)
        XCTAssertEqual(timeline.order, [1, 0])
        XCTAssertEqual(timeline.segment(1, duration: 146), .init(start: 140, end: 142))
        XCTAssertEqual(timeline.active(at: 142, selected: 1), 0)
    }

    func testUncertainMatchesPreserveGroup() {
        let source = [row("同段内容不确定", 20, 40), row("另一条", 20, 40)]
        let timeline = PlaybackTimeline(source, reference: [row("同段内容不确定", 22, 28)])
        XCTAssertEqual(timeline.lines, source)
        XCTAssertEqual(timeline.shared, [0, 1])
    }
}
