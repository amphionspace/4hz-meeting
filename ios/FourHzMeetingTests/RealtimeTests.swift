import XCTest
@testable import FourHzMeeting

final class RealtimeTests: XCTestCase {
    private var reducer = MeetingReducer()
    override func setUp() { reducer = MeetingReducer() }
    private func t(_ json: String) { reducer.receive(json) }
    private func texts(_ save: Bool = true) -> [String] { reducer.snapshot(forSave: save).lines.map(\.text) }

    func testRecoversOpeningWithDelayedEndingUntilCorrected() {
        t(#"{"type":"partial","segment_id":"x","start":0,"end":3.2,"text":"上次之后就联系不上了，这件事得先。"}"#)
        t(#"{"type":"partial","segment_id":"x","start":0,"end":4.4,"text":"之后就联系不上了，这件事得先说清楚。"}"#)
        t(#"{"type":"partial","segment_id":"x","start":0,"end":5.6,"text":"之后就联系不上了，这件事得先说清楚。好的，我明白。"}"#)
        t(#"{"type":"segment","segment_id":"x","turns":[{"speaker_id":"a","start":0,"end":3.8},{"speaker_id":"b","start":4.2,"end":6}]}"#)
        t(#"{"type":"transcript","segment_id":"x","speaker_id":"a","enrollment_used":true,"final":true,"text":""}"#)
        t(#"{"type":"transcript","segment_id":"x","speaker_id":"b","enrollment_used":true,"final":true,"text":"好的，我明白。","start":0,"end":6}"#)
        XCTAssertEqual(texts(false), ["好的，我明白。"])
        XCTAssertEqual(texts(), [reducer.reviewMark + "之后就联系不上了，这件事得先说清楚。", "好的，我明白。"])
        XCTAssertNil(reducer.snapshot(forSave: true).lines.first?.speakerId)
        t(#"{"type":"transcript","segment_id":"x","speaker_id":"a","enrollment_used":true,"final":true,"text":"这件事得先说清楚。","start":0,"end":6}"#)
        XCTAssertEqual(texts(), ["这件事得先说清楚。", "好的，我明白。"])
    }

    func testRecoversOnlyUncoveredEmptyTurn() {
        t(#"{"type":"partial","segment_id":"x","start":0,"end":2,"text":"请大家核对一下"}"#)
        t(#"{"type":"partial","segment_id":"x","start":0,"end":4,"text":"请大家核对一下交付时间。"}"#)
        t(#"{"type":"segment","segment_id":"x","turns":[{"speaker_id":"a","start":0.3,"end":4}]}"#)
        XCTAssertTrue(texts().isEmpty)
        t(#"{"type":"transcript","segment_id":"x","speaker_id":"a","enrollment_used":true,"final":true,"text":""}"#)
        XCTAssertEqual(texts(), [reducer.reviewMark + "请大家核对一下交付时间。"])
        XCTAssertEqual(reducer.snapshot(forSave: true).lines.first?.start, 0.3)
        t(#"{"type":"transcript","segment_id":"y","speaker_id":"b","enrollment_used":true,"final":true,"start":4,"end":6,"text":"请大家核对一下交付时间。"}"#)
        XCTAssertEqual(texts(), ["请大家核对一下交付时间。"])
    }

    func testKeepsShortResidualUntilExplicitWithdrawal() {
        t(#"{"type":"transcript","segment_id":"x","speaker_id":null,"text":"OK","final":true,"enrollment_used":false}"#)
        t(#"{"type":"transcript","segment_id":"x","speaker_id":"a","text":"我来做","final":true,"enrollment_used":true}"#)
        XCTAssertEqual(texts(), ["我来做", "OK"])
        t(#"{"type":"transcript","segment_id":"x","speaker_id":null,"text":"","final":true,"enrollment_used":false}"#)
        XCTAssertEqual(texts(), ["我来做"])
    }

    func testFinalReplacesTemporaryAndEmptyFinalClearsRow() {
        t(#"{"type":"partial","segment_id":42,"text":"会"}"#)
        t(#"{"type":"transcript","speaker_id":"a","segment_id":42,"text":"会议","final":false,"enrollment_used":true}"#)
        XCTAssertTrue(reducer.snapshot().lines.count == 1 && reducer.snapshot().lines[0].partial)
        t(#"{"type":"transcript","speaker_id":"a","segment_id":42,"text":"","final":true,"enrollment_used":true}"#)
        XCTAssertTrue(reducer.snapshot(forSave: true).lines.isEmpty)
    }

    func testMergesHistory() {
        t(#"{"type":"speakers","speakers":[{"id":"a","speech":3,"enroll":{}},{"id":"b"}]}"#)
        t(#"{"type":"transcript","speaker_id":"b","segment_id":"s","text":"你好","final":true,"enrollment_used":true}"#)
        t(#"{"type":"merge","gone":["b"],"keep":"a"}"#)
        let r = reducer.snapshot(forSave: true)
        XCTAssertEqual(r.speakers.map(\.id), ["a"])
        XCTAssertEqual(r.lines.map(\.speakerId), ["a"])
    }

    func testPendingAndFailureKeepOtherSpeakers() {
        t(#"{"type":"transcript_pending","segment_id":"z","speaker_id":"a"}"#)
        XCTAssertEqual(reducer.snapshot().pendingTargets, 1)
        t(#"{"type":"transcript","segment_id":"z","speaker_id":"b","enrollment_used":false,"text":"好","final":true}"#)
        t(#"{"type":"transcript_failure","segment_id":"z","speaker_id":"a","final":true}"#)
        XCTAssertNil(reducer.snapshot().pendingTargets)
        XCTAssertNil(reducer.snapshot(forSave: true).lines.first { $0.text == "好" }!.speakerId)
    }

    func testKeepsRepeatedCompleteDraftOnlyWhenNoFinalCoversIt() {
        for id in 1...2 {
            t(#"{"type":"transcript","segment_id":"\#(id)","speaker_id":"a","start":\#(id),"end":4,"text":"设备检查完了。","final":false,"enrollment_used":true}"#)
            t(#"{"type":"transcript","segment_id":"\#(id)","speaker_id":"a","start":\#(id),"end":4,"text":"","final":true,"enrollment_used":true}"#)
        }
        XCTAssertTrue(reducer.snapshot().lines.isEmpty)
        XCTAssertEqual(texts(), ["【待核对】设备检查完了。"])
        t(#"{"type":"transcript","segment_id":"2","speaker_id":"a","start":2,"end":4,"text":"设备检查完成了。","final":true,"enrollment_used":true}"#)
        XCTAssertEqual(texts(), ["设备检查完成了。"])
    }

    func testDraftDedupeIsDisplayOnly() {
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"好的。","final":false,"enrollment_used":true}"#)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"b","text":"好的，我来做","final":false,"enrollment_used":true}"#)
        XCTAssertEqual(reducer.snapshot().lines.count, 1)
        XCTAssertEqual(reducer.snapshot(forSave: true).lines.count, 2)
    }

    func testLatePartialAfterSegmentEndIsNotShownTwice() {
        t(#"{"type":"partial","segment_id":"s1","start":1,"text":"大家好"}"#)
        t(#"{"type":"segment","segment_id":"s1","turns":[{"speaker_id":"a","start":1,"end":2,"text":"大家好"}]}"#)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","start":1,"end":2,"text":"大家好。","final":true,"enrollment_used":true}"#)
        t(#"{"type":"partial","segment_id":"s1","start":1,"text":"大家好"}"#)
        t(#"{"type":"done"}"#)
        XCTAssertEqual(texts(), ["大家好。"])
    }

    func testFailureWithNothingHeardStillMarksFailed() {
        t(#"{"type":"transcript_failure","segment_id":"s1","speaker_id":"a","start":1,"end":2,"final":true}"#)
        XCTAssertTrue(reducer.snapshot().lines.first!.failed)
    }

    func testLateDraftAfterWithdrawalStaysGone() {
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"嗯","final":false,"enrollment_used":true}"#)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"","final":true,"enrollment_used":true}"#)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"嗯","final":false,"enrollment_used":true}"#)
        XCTAssertTrue(reducer.snapshot().lines.isEmpty)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"嗯，好的","final":true,"enrollment_used":true}"#)
        XCTAssertEqual(texts(false), ["嗯，好的"])
    }

    func testSameDraftUnderTwoCandidatesShowsOnce() {
        t(#"{"type":"speakers","speakers":[{"id":"a","speech":3,"enroll":{}},{"id":"b","speech":3,"enroll":{}}]}"#)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"好的，那下周三","final":false,"enrollment_used":true}"#)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"b","text":"好的，那下周三之前","final":false,"enrollment_used":true}"#)
        XCTAssertEqual(reducer.snapshot().lines.map { "\($0.speakerId!):\($0.text)" }, ["a:好的，那下周三之前"])
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"b","text":"好的，那下周三之前把","final":false,"enrollment_used":true}"#)
        XCTAssertEqual(reducer.snapshot().lines.map(\.speakerId), ["a"])
        t(#"{"type":"segment","segment_id":"s1","turns":[{"speaker_id":"a","start":1,"end":3}]}"#)
        XCTAssertEqual(reducer.snapshot().lines.map(\.speakerId), ["a"])
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"好的，那下周三之前。","final":true,"enrollment_used":true}"#)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"b","text":"","final":true,"enrollment_used":true}"#)
        XCTAssertEqual(texts(), ["好的，那下周三之前。"])
    }

    func testPartialYieldsToSpeakerText() {
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","text":"测试这边已经完成了","final":false,"enrollment_used":true}"#)
        t(#"{"type":"partial","segment_id":"s1","text":"测试这边已经完成了列表读取"}"#)
        XCTAssertEqual(reducer.snapshot().lines.map(\.speakerId), ["a"])
    }

    func testFailureWithdrawsDraft() {
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","start":4,"end":6,"text":"预算再看","final":false,"enrollment_used":true}"#)
        t(#"{"type":"transcript_failure","segment_id":"s1","speaker_id":"a","start":4,"end":6,"final":true}"#)
        t(#"{"type":"transcript","segment_id":"s1","speaker_id":"a","start":4,"end":6,"text":"预算再看一下","final":false,"enrollment_used":true}"#)
        let line = reducer.snapshot().lines.first!
        XCTAssertTrue(line.failed); XCTAssertEqual(line.text, "")
    }

    func testMergeKeepsTheKeptNumber() {
        t(#"{"type":"speakers","speakers":[{"id":"a","speech":3,"enroll":{}},{"id":"b","speech":3,"enroll":{}},{"id":"c","speech":3,"enroll":{}}]}"#)
        t(#"{"type":"merge","gone":["a"],"keep":"c"}"#)
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: reducer.snapshot().speakers.map { ($0.id, $0.label) }), ["b": 2, "c": 3])
    }

    // 回放 Preview 服务的真实事件流（与 Android 的 SolutionReplayTest 同一份）
    private func events() throws -> [String] {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "solution-events", withExtension: "jsonl"))
        return try String(contentsOf: url, encoding: .utf8).split(separator: "\n").map(String.init).filter { !$0.isEmpty }
    }

    func testReplaySavesFiveSentencesUnderTwoPeople() throws {
        for e in try events() { reducer.receive(e) }
        let lines = reducer.snapshot(forSave: true).lines
        XCTAssertEqual(lines.map(\.speakerId), ["spk_1", "spk_2", "spk_1", "spk_1", "spk_2"])
        XCTAssertEqual(lines.map(\.start), [0.07, 7.008, 15.198, 21.634, 28.658])
        XCTAssertEqual(lines[2].text, "好的，那下周三之前把长录音测完，周五安排发布。")
        XCTAssertTrue(lines.allSatisfy { !$0.partial })
    }

    func testReplayLiveTextIsNotShownTwice() throws {
        func norm(_ t: String) -> String { String(t.filter(isWordChar)) }
        var flips: [String: [String]] = [:]
        for e in try events() {
            reducer.receive(e)
            let drafts = reducer.snapshot().lines.filter(\.partial)
            for (segment, group) in drafts.orderedGroups(by: { $0.segment }) {
                for x in group { for y in group where y.key != x.key {
                    let p = norm(x.text), q = norm(y.text)
                    XCTAssertFalse(p.hasPrefix(q) || q.hasPrefix(p), "同时出现：\(x.text) / \(y.text)")
                } }
                let who = group.compactMap(\.speakerId).sorted().joined(separator: "+")
                if flips[segment]?.last != who { flips[segment, default: []].append(who) }
            }
        }
        for seq in flips.values {
            let owners = seq.filter { !$0.isEmpty && !$0.contains("+") }.reduce(into: [String]()) { if $0.last != $1 { $0.append($1) } }
            XCTAssertLessThanOrEqual(owners.count, 2, "暂稿归属来回跳：\(flips)")
        }
    }
}
