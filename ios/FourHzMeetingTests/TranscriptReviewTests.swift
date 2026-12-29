import XCTest
@testable import FourHzMeeting

final class TranscriptReviewTests: XCTestCase {
    private func line(_ id: String, _ text: String, at start: Double = 0) -> Line {
        Line(key: id, speakerId: id, segment: id, start: start, end: start + 20, text: text, partial: false)
    }

    func testOnlyMissingShortPhrasesAreAdded() {
        let old = [
            SavedLine(speakerId: "old", start: 1, end: 2, text: "We can start."),
            SavedLine(speakerId: "old", start: 3, end: 5, text: "【待核对】Hold the shipment."),
            SavedLine(speakerId: "old", start: 6, end: 20, text: "Long window")
        ]
        let result = reviewImport([line("a", "We can start!")], previous: old, lang: .en)
        XCTAssertEqual(result.map(\.text), ["We can start!", "[Check] Hold the shipment."])
        XCTAssertEqual(result.last?.start, 3)
        XCTAssertNil(result.last?.speakerId)
    }

    func testConflictDoesNotEraseASeparateWindowOrNegation() {
        let phrase = "对对对，下午客户多。"
        let rows = [line("a", "谁回答？对对对。下午客户多。"), line("b", phrase), line("c", phrase, at: 20)]
        let result = reviewImport(rows, previous: [], lang: .zh)
        XCTAssertEqual(result.map(\.text), ["谁回答？", "【待核对】" + phrase, phrase])
        XCTAssertNil(result[1].speakerId)
        let distinct = [line("a", "不建议增加采购预算。"), line("b", "建议增加采购预算。"),
                        line("a", "好的。"), line("b", "好的。")]
        XCTAssertEqual(reviewImport(distinct, previous: []), distinct)
    }

    func testMiddleTurnRestoredOnlyAfterWithdrawal() {
        let r = MeetingReducer(lang: .zh)
        for (time, text) in [(1.8, "确认预算。"), (3.2, "确认预算。周五之前给结果"), (4.0, "确认预算。周五之前给结果。")] {
            r.receive(["type":"partial", "segment_id":"s", "start":0, "end":time, "text":text])
        }
        r.receive(["type":"segment", "segment_id":"s", "turns":[
            ["speaker_id":"a","start":0,"end":1.9], ["speaker_id":"b","start":2.1,"end":4.1]
        ]])
        func final(_ speaker: String, _ text: String) {
            r.receive(["type":"transcript", "segment_id":"s", "speaker_id":speaker, "enrollment_used":true,
                       "final":true, "start":0, "end":4.1, "text":text])
        }
        final("a", "确认预算。")
        final("b", "")
        XCTAssertEqual(r.snapshot().lines.count, 1)
        let saved = r.snapshot(forSave: true).lines
        XCTAssertEqual(saved.map(\.text), ["确认预算。", "【待核对】周五之前给结果。"])
        XCTAssertEqual(saved.last?.start, 2.1)
        final("b", "周五之前给结果。")
        XCTAssertEqual(r.snapshot(forSave: true).lines.map(\.speakerId), ["a","b"])
    }

    func testSplitRequiresSeparateTurnsAndEvidence() {
        var turns = [ReviewTurn(speaker: "a", start: 0, end: 1.5, boundary: "先核对一下"),
                     ReviewTurn(speaker: "b", start: 1.8, end: 4)]
        let rows = [line("b", "先核对一下，收到，我去找财务。")]
        let result = reconcileTurns(turns, lines: rows, mark: "【待核对】", firstFinished: true)
        XCTAssertEqual(result.map(\.text), ["【待核对】先核对一下，", "收到，我去找财务。"])
        XCTAssertNil(result[0].speakerId)
        XCTAssertEqual(result[1].start, 1.8)
        turns[1].speaker = "a"
        XCTAssertEqual(reconcileTurns(turns, lines: rows, mark: "", firstFinished: true), rows)
        XCTAssertEqual(missingTail("下周之前务必暂停发货。", final: "下周之前。"), "务必暂停发货。")
        XCTAssertNil(missingTail("下周之前务必暂停发货。", final: "下周之前正常发货。"))
    }

    func testSummaryDoesNotJoinUnconfirmedSpeakers() {
        let m = Meeting(id: "s", title: "", createdAt: Date(), durationSeconds: 10, status: .complete,
                        reason: nil, imported: true, speakers: [], lines: [
                            SavedLine(speakerId: "", start: 0, end: 1, text: "【待核对】Hold shipment."),
                            SavedLine(speakerId: "", start: 2, end: 4, text: "Call the buyer.")])
        let text = SummaryPrompt.transcript(m, lang: .en)
        XCTAssertTrue(text.contains("[Check] Hold shipment.\n"))
        XCTAssertTrue(SummaryPrompt.system(.en).contains("[Check]"))
    }
}
