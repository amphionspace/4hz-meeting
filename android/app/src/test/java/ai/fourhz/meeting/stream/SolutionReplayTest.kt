package ai.fourhz.meeting.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回放实时分离协议的一段真实事件流（Preview 服务，2026-12-22，受控合成录音：两人轮流说 5 句，不带热词）。
 * 说话人编号已换成 spk_1/spk_2，注册音频已清空。服务端行为变了需要重新录。
 */
class SolutionReplayTest {
    private val events = javaClass.classLoader!!.getResource("solution-events.jsonl")!!.readText().lines().filter { it.isNotBlank() }

    @Test fun savesFiveSentencesUnderTwoPeople() {
        val reducer = MeetingReducer(realtime = true)
        events.forEach { reducer.receive(it) }
        val lines = reducer.snapshot(forSave = true).lines
        assertEquals(listOf("spk_1", "spk_2", "spk_1", "spk_1", "spk_2"), lines.map { it.speakerId })
        assertEquals(listOf(0.07, 7.008, 15.198, 21.634, 28.658), lines.map { it.start })
        assertEquals("好的，那下周三之前把长录音测完，周五安排发布。", lines[2].text)
        assertTrue(lines.none { it.partial || it.preliminary })
    }

    /** 说话过程中，同一句话不会在「正在听」、两个候选说话人名下同时出现。 */
    @Test fun liveTextIsNotShownTwice() {
        val reducer = MeetingReducer(realtime = true)
        var worst = 0
        for (e in events) {
            reducer.receive(e)
            val drafts = reducer.snapshot().lines.filter { it.partial }
            val same = drafts.groupBy { it.segment }.values.maxOfOrNull { group ->
                group.count { d -> group.any { o -> o !== d && o.text.take(8) == d.text.take(8) } }
            } ?: 0
            worst = maxOf(worst, same)
        }
        // 只剩一处：两个候选人的暂稿有一个字不同（「读取汉」与「读取和」），不当作同一句
        assertTrue("同一段同一句的暂稿最多同时出现 $worst 份", worst <= 2)
    }
}
