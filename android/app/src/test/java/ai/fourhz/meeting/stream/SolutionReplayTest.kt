package ai.fourhz.meeting.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** 说话过程中，同一句话（相同，或一句是另一句的开头）不会在「正在听」和几个候选说话人名下同时出现。 */
    @Test fun liveTextIsNotShownTwice() {
        val reducer = MeetingReducer(realtime = true)
        fun norm(t: String) = t.filter { it.isLetterOrDigit() }
        val flips = HashMap<String, MutableList<String>>()
        for (e in events) {
            reducer.receive(e)
            val drafts = reducer.snapshot().lines.filter { it.partial }
            for (group in drafts.groupBy { it.segment }.values) {
                for ((x, y) in group.flatMap { a -> group.filter { it !== a }.map { a to it } }) {
                    val (p, q) = norm(x.text) to norm(y.text)
                    assertFalse("同时出现：${x.text} / ${y.text}", p.startsWith(q) || q.startsWith(p))
                }
                val shown = flips.getOrPut(group.first().segment) { mutableListOf() }
                val who = group.mapNotNull { it.speakerId }.sorted().joinToString("+")
                if (shown.lastOrNull() != who) shown += who
            }
        }
        // 同一段的暂稿归属最多变一次（分段后改成轮次里开口的人）。两份不同的暂稿同时显示（差一个字，不算同一句）不算换人
        val owners = flips.mapValues { (_, seq) -> seq.filter { it.isNotEmpty() && "+" !in it }.fold(listOf<String>()) { acc, x -> if (acc.lastOrNull() == x) acc else acc + x } }
        assertTrue("暂稿归属来回跳：$flips", owners.values.all { it.size <= 2 })
    }
}
