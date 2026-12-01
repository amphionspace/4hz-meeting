package ai.fourhz.meeting.stream

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回放真实服务对「三人抢话」录音（overlap.wav，111 秒，3 人，多处抢话）推送的全部事件，按回归测试的打分方法
 * （score.py）检查最终界面：每句标准答案在且只在一个人名下、同一个人始终是同一个说话人、没有两个人被并成一个。
 * 事件录自 2026-12-01 的线上服务；服务端行为变了需要重新录（见 android/README.md）。
 */
class OverlapReplayTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()
    private fun norm(s: String) = s.replace(Regex("[\\s，。、？！,.?!：:]"), "")

    /** 与 Python difflib.SequenceMatcher.ratio 同口径的近似：2 × 最长公共子序列 / 总长。 */
    private fun sim(a: String, b: String): Double {
        val x = norm(a); val y = norm(b)
        if (x.isEmpty() && y.isEmpty()) return 1.0
        val dp = Array(x.length + 1) { IntArray(y.length + 1) }
        for (i in 1..x.length) for (j in 1..y.length) dp[i][j] = if (x[i - 1] == y[j - 1]) dp[i - 1][j - 1] + 1 else maxOf(dp[i - 1][j], dp[i][j - 1])
        return 2.0 * dp[x.length][y.length] / (x.length + y.length)
    }

    @Test fun overlapMeetingEndsClean() {
        val reducer = MeetingReducer()
        resource("overlap-events.jsonl").lineSequence().filter { it.isNotBlank() }.forEach { reducer.receive(it) }
        val snap = reducer.snapshot(forSave = true)
        assertTrue(snap.done)
        assertEquals("3 人全部注册", 3, snap.speakers.count { it.enrolled })

        val ref = JSONObject(resource("overlap-ref.json")).getJSONArray("turns")
        val lines = snap.lines.filter { it.speakerId != null && !it.partial && it.text.isNotBlank() }
        var hit = 0
        var multi = 0
        val mapping = HashMap<String, MutableList<String>>()
        for (i in 0 until ref.length()) {
            val turn = ref.getJSONObject(i)
            val text = turn.getString("text")
            val best = lines.maxByOrNull { sim(text, it.text) } ?: continue
            if (sim(text, best.text) >= 0.6) { hit++; mapping.getOrPut(turn.getString("speaker")) { mutableListOf() }.add(best.speakerId!!) }
            if (lines.filter { sim(text, it.text) >= 0.6 }.map { it.speakerId }.toSet().size > 1) multi++
        }
        val purity = mapping.values.sumOf { v -> v.groupingBy { it }.eachCount().values.max() }.toDouble() / mapping.values.sumOf { it.size }
        val owners = mapping.mapValues { (_, v) -> v.groupingBy { it }.eachCount().maxBy { it.value }.key }
        println("归人 $hit/${ref.length()}，同句多人 $multi，归属一致率 $purity，对应 $owners")
        // 网页版在同一录音上的基线：24/30 归人、一致率 1.0、同句多人 0（短插话「嗯嗯」「明天见」会漏）。
        assertTrue("归人句数 $hit 低于网页版基线 24", hit >= 24)
        assertEquals("同一句话不能出现在两个人名下", 0, multi)
        assertEquals("同一个人始终归到同一个说话人", 1.0, purity, 0.0)
        assertEquals("不同的人不能被并成一个", owners.size, owners.values.toSet().size)
        // 定稿后不应残留「正在听」的临时行
        assertTrue(snap.lines.none { it.key.startsWith("live:") })
    }
}
