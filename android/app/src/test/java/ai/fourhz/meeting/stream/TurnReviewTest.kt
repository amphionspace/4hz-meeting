package ai.fourhz.meeting.stream

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TurnReviewTest {
    private val reducer = MeetingReducer(realtime = true)

    private fun event(type: String) = JSONObject().put("type", type).put("segment_id", "s").put("start", 0)

    private fun raw(end: Double, text: String) {
        reducer.receive(event("partial").put("end", end).put("text", text))
    }

    private fun turn(id: String?, start: Double, end: Double) =
        JSONObject().put("speaker_id", id).put("start", start).put("end", end)

    private fun segment(vararg turns: JSONObject) {
        reducer.receive(event("segment").put("turns", JSONArray(turns.toList())))
    }

    private fun transcript(id: String?, text: String, end: Double = 8.0, final: Boolean = true) {
        reducer.receive(event("transcript").put("end", end).put("speaker_id", id)
            .put("enrollment_used", id != null).put("final", final).put("text", text))
    }

    private fun saved() = reducer.snapshot(forSave = true).lines

    @Test fun shortTurnWithTwoMatchingDraftsIsKeptOnlyAtSave() {
        raw(1.0, "暂停发货")
        raw(1.6, "暂停发货。")
        segment(turn("a", 0.0, 1.7))
        transcript("a", "")
        assertTrue(reducer.snapshot().lines.isEmpty())
        assertEquals("【待核对】暂停发货。", saved().single().text)
        assertNull(saved().single().speakerId)
        transcript("a", "暂停发货。")
        assertEquals("暂停发货。", saved().single().text)
    }

    @Test fun isolatesLaterTurnFromCumulativeDrafts() {
        raw(1.8, "确认预算。")
        raw(3.2, "确认预算。周五之前给结果")
        raw(4.0, "确认预算。周五之前给结果。")
        raw(5.7, "确认预算。周五之前给结果。收到。")
        segment(turn("a", 0.0, 1.9), turn("b", 2.1, 4.1), turn("c", 4.4, 6.0))
        transcript("a", "确认预算。")
        transcript("b", "")
        transcript("c", "收到。")
        assertEquals(listOf("确认预算。", "【待核对】周五之前给结果。", "收到。"), saved().map { it.text })
        assertEquals(2.1, saved()[1].start, 0.001)
    }

    @Test fun truncatedFinalOnlyAddsMissingTail() {
        raw(2.8, "下周之前务必暂停发货。")
        raw(3.7, "下周之前务必暂停发货。")
        segment(turn("a", 0.0, 4.0))
        transcript("a", "下周之前。")
        assertEquals(listOf("下周之前。", "【待核对】务必暂停发货。"), saved().map { it.text })
        transcript("a", "下周之前务必正常发货。")
        assertEquals(1, saved().size)
    }

    @Test fun movesConfirmedPrefixOutOfFollowingAnswerWithoutGuessingSpeaker() {
        raw(1.2, "先核对一下。")
        raw(2.8, "先核对一下。收到，我去找财务。")
        segment(turn("a", 0.0, 1.5), turn("b", 1.8, 4.0))
        transcript("a", "")
        transcript("b", "先核对一下，收到，我去找财务。")
        assertEquals(listOf("【待核对】先核对一下，", "收到，我去找财务。"), saved().map { it.text })
        assertNull(saved().first().speakerId)
        assertEquals("b", saved().last().speakerId)
        assertEquals(1.8, saved().last().start, 0.001)
        assertEquals(saved(), saved())
        transcript("b", "收到，我去找财务。")
        transcript("a", "先核对一下。")
        assertEquals(listOf("a", "b"), saved().map { it.speakerId })
    }

    @Test fun draftEndingAfterSwitchNeedsIndependentConfirmation() {
        repeat(2) { transcript("a", "拿到之后一起看。", 3.0 + it, false) }
        raw(3.2, "拿到之后一起看，收到我来安排。")
        repeat(2) { transcript("a", "拿到之后一起看，收到我来安排。", 5.0 + it, false) }
        segment(turn("a", 0.0, 1.5), turn("b", 1.8, 4.8))
        transcript("a", "")
        transcript("b", "拿到之后一起看，收到我来安排。")
        assertEquals(listOf("【待核对】拿到之后一起看，", "收到我来安排。"), saved().map { it.text })
    }

    @Test fun uncertainOverlapIsFlaggedWithoutGeneratingASecondAnswer() {
        segment(turn("a", 0.0, 5.0), turn(null, 3.8, 6.0))
        transcript("a", "要不要加一台设备？")
        transcript(null, "不要加一台设备，设备我们。")
        assertEquals(listOf("要不要加一台设备？", "【待核对】不要加一台设备，设备我们。"), saved().map { it.text })
        assertEquals(3.8, saved().last().start, 0.001)
    }

    @Test fun separatesUnassignedTurnsWithConfirmedPunctuation() {
        raw(1.5, "开始吧。")
        raw(2.6, "开始吧，我先说。")
        segment(turn(null, 0.7, 1.7), turn(null, 2.1, 3.6))
        transcript(null, "开始吧，我先说两句。")
        assertEquals(listOf("开始吧，", "我先说两句。"), saved().map { it.text })
        assertTrue(saved().all { it.speakerId == null })
        assertEquals(2.1, saved().last().start, 0.001)
    }

    @Test fun noGuessForIsolatedDraftOrOverlappingSpeech() {
        raw(1.4, "暂停发货。")
        segment(turn("a", 0.0, 1.6), turn("b", 1.5, 4.0))
        transcript("a", "")
        transcript("b", "收到。")
        assertEquals("收到。", saved().single().text)
    }

    @Test fun mergedSpeakersDoNotSplitAgain() {
        raw(1.1, "确认预算。")
        raw(2.8, "确认预算。收到。")
        segment(turn("a", 0.0, 1.2), turn("b", 1.5, 3.0))
        transcript("a", "")
        transcript("b", "确认预算，收到。")
        reducer.receive("""{"type":"merge","gone":["a"],"keep":"b"}""")
        assertEquals("确认预算，收到。", saved().single().text)
        assertEquals("b", saved().single().speakerId)
    }

    @Test fun aSingleDraftCannotRestoreAWithdrawnShortSentence() {
        raw(1.1, "暂停发货。")
        segment(turn("a", 0.0, 1.3))
        transcript("a", "")
        assertTrue(saved().isEmpty())
    }

    @Test fun repeatedSegmentAndFailedTargetDoNotReintroduceText() {
        raw(1.0, "暂停发货。")
        raw(1.3, "暂停发货。")
        repeat(2) { segment(turn("a", 0.0, 1.4)) }
        transcript("a", "")
        assertEquals("【待核对】暂停发货。", saved().single().text)
        reducer.receive(event("transcript_failure").put("speaker_id", "a").put("end", 1.4))
        assertTrue(saved().single().failed)
    }
}
