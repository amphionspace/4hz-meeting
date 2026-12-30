package ai.fourhz.meeting.stream

import ai.fourhz.meeting.i18n.Lang
import org.json.JSONArray
import org.json.JSONObject

/** 一个说话人。[label] 是本场按第一次出现的顺序编的号（服务端编号不透明，不能拿来排序或显示）。 */
data class Speaker(
    val id: String,
    val label: Int,
    val enrolled: Boolean,
    val progress: Double,
    val name: String?,
) {
    fun displayName(): String = name?.takeIf { it.isNotBlank() } ?: "说话人$label"
}

/** 转写区的一行。speakerId 为空的是还没分人的实时文字（「正在听…」）。 */
data class Line(
    val key: String,
    val speakerId: String?,
    /** 段号：服务端给的不透明字符串（如 "seg-12"），只用来对应同一段的结果，不能拿来排序。 */
    val segment: String,
    val start: Double,
    val end: Double,
    val text: String,
    /** 还会变（中间结果），用次要色显示。 */
    val partial: Boolean,
    /** 未注册的人的初步分人结果。 */
    val preliminary: Boolean,
    /** 这一段这个人的识别失败了（不是没说话）。 */
    val failed: Boolean = false,
)

data class Enrollment(val speakerId: String, val version: String, val audioBase64: String, val speech: Double)

/** 会话里需要告诉用户的事，同一原因只出现一次。 */
enum class Notice { SERVICE_ERROR, SPEAKER_LIMIT }

data class MeetingSnapshot(
    val sessionId: String?,
    val readySeconds: Double,
    val speakers: List<Speaker>,
    val lines: List<Line>,
    /** stop 之后还在等的识别段数，null 表示没在等。 */
    val pendingTargets: Int?,
    val notices: Set<Notice>,
    val done: Boolean,
    /** 服务端识别网关中途关闭：之后的音频不会再处理。 */
    val gatewayClosed: Boolean,
)

/**
 * 把多人会议转写服务的事件折叠成界面状态。规则与网页版 meeting-transcriber.js 的 receive() 一致：
 * 行以「说话人:段号」为键、按 start 排序；transcript 替换同段的中间结果和初步结果；speakers 每次是完整列表，
 * 消失的编号说明已并到别人身上；done 时去掉已注册的人没有按人转写的初步结果（多是语气声、噪声）。
 * 纯 Kotlin，不依赖安卓，录好的事件流可以直接回放测试。
 */
/** 已识别文字的数量（字母、数字、汉字），用来过滤「。」「嗯」这类碎片。 */
fun meaningful(s: String) = s.count { it.isLetterOrDigit() }


/**
 * 逐字比对：[text] 里没有被 [covered] 覆盖的部分。用最长公共子序列对齐（忽略标点和空格），
 * 取出没对上的连续片段（至少 2 个字），用「…」连接；覆盖了 85% 以上视为全部认领。纯函数，单测覆盖。
 */
object Coverage {
    private fun keep(c: Char) = c.isLetterOrDigit()

    /**
     * [text] 里没有被 [covered] 中任何一句认领的部分。每句分别和原文剩下的字做最长公共子序列对齐（几个人的话交错时也对得上），
     * 认领了 85% 以上视为全部认领；剩下的连续片段至少 3 个字才保留（同一段声音两次识别用字不同会留下一两个字的差异，不算）。
     */
    fun remainder(text: String, covered: List<String>): String {
        val idx = text.indices.filter { keep(text[it]) }
        val a = idx.map { text[it].lowercaseChar() }
        if (a.isEmpty()) return ""
        val claims = covered.map { c -> c.filter(::keep).lowercase() }.filter { it.isNotEmpty() }
        if (claims.isEmpty()) return text
        val matched = BooleanArray(a.size)
        // 每个原文字被哪一句（claimOf）的第几个字（claimAt）认领，用来判断剩下的片段是不是「同一处换了字」
        val claimOf = IntArray(a.size) { -1 }
        val claimAt = IntArray(a.size) { -1 }
        val claimUsed = claims.map { BooleanArray(it.length) }
        for ((ci, b) in claims.withIndex()) {
            val open = a.indices.filter { !matched[it] }
            if (open.isEmpty()) break
            if (open.size.toLong() * b.length > 4_000_000L) { if (b.length >= open.size) open.forEach { matched[it] = true }; continue }
            val dp = Array(open.size + 1) { IntArray(b.length + 1) }
            for (i in open.indices.reversed()) for (j in b.indices.reversed())
                dp[i][j] = if (a[open[i]] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            var i = 0; var j = 0
            while (i < open.size && j < b.length) when {
                a[open[i]] == b[j] -> { matched[open[i]] = true; claimOf[open[i]] = ci; claimAt[open[i]] = j; claimUsed[ci][j] = true; i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        if (matched.count { it } >= a.size * 0.85) return ""
        val runs = mutableListOf<String>()
        var k = 0
        while (k < a.size) {
            if (matched[k]) { k++; continue }
            var e = k
            while (e + 1 < a.size && !matched[e + 1]) e++
            // 句末标点：剩下的片段和相邻被认领的字之间隔着句号等，说明它自成一句（多是别人插的话），不当成换字
            fun sentenceBreak(from: Int, to: Int) = text.substring(idx[from] + 1, idx[to]).any { it in "。！？!?；;\n" }
            val leftJoined = k > 0 && !sentenceBreak(k - 1, k)
            val rightJoined = e + 1 < a.size && !sentenceBreak(e, e + 1)
            if (e - k + 1 >= 3 && !substituted(k, e, claimOf, claimAt, claimUsed, leftJoined, rightJoined)) {
                // 从原文截出这一段：带上中间的标点和紧跟在后面的句末标点
                var to = idx[e] + 1
                while (to < text.length && !keep(text[to]) && !text[to].isWhitespace() && (e + 1 >= a.size || to < idx[e + 1])) to++
                runs += text.substring(idx[k], to).trim()
            }
            k = e + 1
        }
        return if (runs.sumOf { it.count(::keep) } >= 4) runs.joinToString("…") else ""
    }

    /**
     * 原文 [k..e] 没对上，但紧挨着它的字被某一句认领，而那一句在对应位置也有差不多长（相差不超过 1 个字、最多 8 个字）
     * 没对上的字：同一处声音两次识别换了字（如「前台签到」和「钱财先造」），不是别人说的话。
     */
    private fun substituted(k: Int, e: Int, claimOf: IntArray, claimAt: IntArray, used: List<BooleanArray>, leftJoined: Boolean, rightJoined: Boolean): Boolean {
        val r = e - k + 1
        if (r > 8) return false
        fun close(g: Int) = g > 0 && kotlin.math.abs(g - r) <= 1
        if (leftJoined && claimOf[k - 1] >= 0) {
            val u = used[claimOf[k - 1]]
            var j = claimAt[k - 1] + 1; var g = 0
            while (j < u.size && !u[j]) { g++; j++ }
            if (close(g)) return true
        }
        if (rightJoined && claimOf[e + 1] >= 0) {
            val u = used[claimOf[e + 1]]
            var j = claimAt[e + 1] - 1; var g = 0
            while (j >= 0 && !u[j]) { g++; j-- }
            if (close(g)) return true
        }
        return false
    }

    fun remainder(text: String, covered: String): String = remainder(text, listOf(covered))
}

/** [realtime]：使用实时分离协议（StreamEndpoint.realtime）。 */
class MeetingReducer(
    initialReadySeconds: Double = 2.0,
    private val realtime: Boolean = false,
    private val numberByFirstLine: Boolean = false,
) {
    private val pending = mutableSetOf<Pair<String, String>>()
    private val provisional = mutableMapOf<String, Line>()
    // partial 是整段累积的原文。轮次到达前先留存，避免候选人的空暂稿将其清掉。
    private val rawDrafts = mutableMapOf<String, MutableList<Line>>()
    private val confirmedDrafts = mutableMapOf<String, MutableMap<String, String>>()
    private val reviewBySegment = mutableMapOf<String, List<ReviewTurn>>()
    private val openingTurns = mutableMapOf<String, Line>()
    private var sessionId: String? = null
    private var readySeconds = initialReadySeconds
    private val roster = LinkedHashMap<String, Speaker>()
    private val labels = HashMap<String, Int>()
    private var nextLabel = 1
    private val mergedInto = HashMap<String, String>()
    private val rows = LinkedHashMap<String, Line>()
    /** 段第一次出现的顺序：同一开始时间的行按它排。 */
    private val order = HashMap<String, Int>()
    private val segmentStarts = mutableMapOf<String, MutableMap<String, Double>>()
    private var pendingTargets: Int? = null
    private val notices = LinkedHashSet<Notice>()
    private var done = false
    private var gatewayClosed = false
    /** 实时协议：已经结束（收到 segment）的段；之后迟到的 partial 不再显示，这段的文字以轮次和按人转写为准。 */
    private val ended = HashSet<String>()
    /** 实时协议：已收到定稿（含空定稿撤回）的「说话人:段号」。之后迟到的暂稿不再显示。 */
    private val finished = HashSet<String>()
    /** 实时协议：同一段几个候选说话人的同一句暂稿，会中显示在谁名下（选定后保持，见 [oneDraft]）。 */
    private val draftOwner = HashMap<String, String>()
    val enrollments = LinkedHashMap<String, Enrollment>()
    var profiles: JSONArray? = null
        private set
    /** 发言时间轴：每个 MOSS turn 的说话人和起止时间。 */
    val turns = ArrayList<Triple<String, Double, Double>>()

    private fun canon(id: String): String {
        var current = id
        repeat(16) { current = mergedInto[current] ?: return current }
        return current
    }

    private fun label(id: String): Int = labels.getOrPut(id) { nextLabel++ }

    /**
     * 当前状态。原则：已经识别出的文字一个字都不丢。
     * - 已分到人的行（定稿、中间结果、初步分人）照常显示；
     * - 每段「不分人的原文」都留着：这段没人认领时整段显示为「未确认说话人」；有人认领时只显示没被认领的部分
     *   （逐字比对后剩下的，多是没注册上的人说的话），全部被认领就不显示；
     * - 一段只有「正在听」的实时文字时，也作为这一段的未确认行显示，键和原文行相同，文字原地更新不跳动。
     */
    fun snapshot(forSave: Boolean = false): MeetingSnapshot {
        val out = ArrayList<Line>(rows.size)
        val bySegment = rows.values.groupBy { it.segment }
        // 只有实时文字（MOSS partial，不带时间）的行，结束或保存时放在已知的最后时间上，不留占位的无穷大
        val settled = done || forSave
        val lastKnown by lazy { lastKnownTime() }
        for ((segment, group) in bySegment) {
            val owned = group.filter { it.speakerId != null && !it.key.startsWith("plain:") && !it.key.startsWith("live:") }
                .map { if (it.preliminary) it else it.copy(start = spokeAt(it)) }
                .let { if (realtime && !settled) oneDraft(segment, it) else it }
            out += owned
            val plain = group.firstOrNull { it.key.startsWith("plain:") }
            val live = group.firstOrNull { it.key.startsWith("live:") }
            val source = plain ?: live ?: continue
            // 识别出的文字一律保留（包括「I」「OK」这类短英文，可能是真说的），没认出是谁的记在「未确认说话人」
            val rest = if (realtime) source.text else {
                val covered = owned.filter { !it.failed && it.text.isNotBlank() }.map { it.text }
                if (covered.isEmpty()) source.text else remainder(source.text, covered)
            }
            if (meaningful(rest) < 1) continue
            // 有人认领时，剩下的话排在这一段已分人的行之后
            var start = if (owned.isEmpty()) (plain?.start ?: source.start) else owned.maxOf { it.start } + 0.001
            var end = source.end
            if (settled && start == Double.MAX_VALUE) start = lastKnown
            if (settled && end == Double.MAX_VALUE) end = start
            out += Line("plain:$segment", null, segment, start, end, rest.trim(), partial = source.partial, preliminary = false)
        }
        if (settled && realtime) {
            val mark = Lang.pick("【待核对】", "[Check] ")
            val groups = out.groupBy { it.segment }.mapValues { (segment, lines) ->
                val turns = reviewBySegment[segment].orEmpty()
                if (turns.size < 2) return@mapValues lines
                val canonical = turns.map { it.copy(speaker = it.speaker?.let(::canon)) }
                val first = turns.first().speaker
                val withdrawn = first != null && ("$first:$segment" in finished || "${canon(first)}:$segment" in finished)
                reconcileTurns(canonical, lines, mark, withdrawn)
            }
            out.clear()
            groups.values.forEach { out.addAll(it) }
            out += reviewLines(out, groups, mark)
        }
        val lines = out.sortedWith(compareBy<Line> { it.start }
            .thenBy { order[it.segment] ?: Int.MAX_VALUE }
            .thenBy { it.speakerId?.let { id -> labels[id] } ?: Int.MAX_VALUE })
        // 离线录音按去重、合并后的发言顺序编号，只有参考音频的人排在最后。
        val speakers = if (numberByFirstLine) {
            val ids = linkedSetOf<String>()
            for (line in lines) {
                val id = line.speakerId ?: continue
                if (id in roster && !line.failed && line.text.isNotBlank()) ids.add(id)
            }
            ids.addAll(roster.keys)
            ids.mapIndexed { index, id -> roster.getValue(id).copy(label = index + 1) }
        } else roster.values.toList()
        return MeetingSnapshot(
            sessionId = sessionId,
            readySeconds = readySeconds,
            speakers = speakers,
            lines = lines,
            pendingTargets = pendingTargets,
            notices = notices.toSet(),
            done = done,
            gatewayClosed = gatewayClosed,
        )
    }

    /**
     * 这个人在这一段里真正开口的时间。按人转写带的是整段的起止时间（协议如此），同一段几个人会显示同一个时间、
     * 点句回放也会跳错。用这段里 MOSS 给的轮次（谁在几秒说话）取这个人最早的一轮；没有他的轮次时，
     * 取这段里无主（没认出或还没注册）的最早一轮；都没有就用整段开始。规则与网页版 spokeAt() 一致。
     */
    private fun spokeAt(row: Line): Double {
        val id = row.speakerId ?: return row.start
        if (realtime) return segmentStarts[row.segment]?.get(id) ?: row.start
        if (!row.start.isFinite() || !row.end.isFinite() || row.start == Double.MAX_VALUE) return row.start
        val inside = turns.filter { it.second >= row.start - 0.05 && it.second < row.end + 0.05 }
        val own = inside.filter { it.first == id }
        val pick = own.ifEmpty { inside.filter { t -> t.first.isEmpty() || roster[t.first]?.enrolled != true } }
        return pick.minOfOrNull { it.second } ?: row.start
    }

    /**
     * 实时协议：服务端会为同一段的几个候选说话人各识别一遍，定稿前常常几个人名下是同一句暂稿（最后只有一个人的会留下）。
     * 内容相同（或一句是另一句的开头）的暂稿只显示一份：显示在这一段轮次里真正开口的人名下，没有轮次时保持上次显示的人，文字取最长的一份。
     * 只用于会中显示；结束和保存时不去重（没等到定稿就断开时，两份都留着，由用户核对）。
     */
    private fun oneDraft(segment: String, lines: List<Line>): List<Line> {
        val drafts = lines.filter { it.partial && !it.preliminary && meaningful(it.text) > 0 }
        if (drafts.size < 2) { drafts.singleOrNull()?.speakerId?.let { draftOwner.putIfAbsent(segment, it) }; return lines }
        fun norm(t: String) = t.filter { it.isLetterOrDigit() }.lowercase()
        fun same(x: Line, y: Line) = norm(x.text).let { p -> norm(y.text).let { q -> p.startsWith(q) || q.startsWith(p) } }
        val spoke = segmentStarts[segment].orEmpty()
        val shown = draftOwner[segment]
        val out = lines.filter { it !in drafts }.toMutableList()
        val left = drafts.toMutableList()
        while (left.isNotEmpty()) {
            val cluster = left.filter { same(it, left.first()) }
            left.removeAll(cluster)
            // 归属按「轮次里开口的人 > 上次显示的人 > 编号较小的」选，选定后不随两份暂稿谁更长来回跳；文字用最长的那份
            val owner = cluster.minWith(compareBy<Line>({ if (it.speakerId in spoke) 0 else 1 }, { if (it.speakerId == shown) 0 else 1 }, { labels[it.speakerId] ?: Int.MAX_VALUE }))
            owner.speakerId?.let { if (cluster.size > 1 || segment !in draftOwner) draftOwner[segment] = it }
            out += owner.copy(text = cluster.maxBy { norm(it.text).length }.text)
        }
        return out
    }

    /** 已知的最后时间（各行和轮次的结束时间），给只有实时文字、不带时间的行兜底。 */
    private fun lastKnownTime(): Double {
        val ends = rows.values.flatMap { listOf(it.start, it.end) } + turns.map { it.third }
        return ends.filter { it.isFinite() && it != Double.MAX_VALUE }.maxOrNull() ?: 0.0
    }

    private val remainders = object : LinkedHashMap<Pair<String, List<String>>, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, List<String>>, String>?) = size > 256
    }
    private fun remainder(text: String, covered: List<String>): String = remainders.getOrPut(text to covered) { Coverage.remainder(text, covered) }

    /** 处理一条服务端事件（JSON 文本帧）。返回 false 表示这条事件不改变界面。 */
    fun receive(raw: String): Boolean = receive(JSONObject(raw))

    // 分段边界调整时，两个相邻片段可能连续给出同一句暂稿，最后两段都为空。
    // 只在收尾保留重复出现且附近没有对应定稿的完整句，明确标注待核对。
    private fun reviewLines(finals: List<Line>, groups: Map<String, List<Line>>, mark: String): List<Line> {
        val result = mutableListOf<Line>()
        for (copies in provisional.values.groupBy { it.text }.values) {
            val sorted = copies.sortedBy { it.start }
            for ((a, b) in sorted.zipWithNext()) {
                if (a.segment == b.segment || b.start - a.start > 2.0) continue
                if (result.any { it.text == mark + a.text && it.start <= b.end && it.end >= a.start }) continue
                val nearby = finals.filter { it.end >= a.start - 1 && it.start <= b.end + 1 }
                if (nearby.any { it.segment == a.segment || it.segment == b.segment }) continue
                if (nearby.any { Coverage.remainder(a.text, it.text).isBlank() }) continue
                result += a.copy(key = "review:${a.segment}", speakerId = null, partial = false,
                    text = mark + a.text, end = maxOf(a.end, b.end))
            }
        }
        for ((segment, turns) in reviewBySegment) {
            val lines = groups[segment].orEmpty()
            if (lines.any { it.speakerId == null }) continue
            for ((index, turn) in turns.withIndex()) {
                val id = canon(turn.speaker ?: continue)
                if ("${turn.speaker}:$segment" !in finished && "$id:$segment" !in finished) continue
                val own = lines.firstOrNull { it.speakerId == id }
                if (own?.failed == true || own?.partial == true) continue
                val opening = if (index == 0) openingTurns[segment] else null
                val text = if (own == null) {
                    opening?.text ?: turn.text ?: continue
                } else {
                    missingTail(turn.text ?: continue, own.text) ?: continue
                }
                val nearby = (finals.asSequence() + result.asSequence())
                    .filter { it.end >= turn.start - 1 && it.start <= turn.end + 1 }
                    .map { it.text.removePrefix(mark) }.toList()
                val candidate = normalized(text)
                if (nearby.any { normalized(it).contains(candidate) }) continue
                if (meaningful(text) >= 4 && remainder(text, nearby).isBlank()) continue
                result += Line("review:turn:$segment:$index", null, segment, turn.start, turn.end,
                    mark + text, partial = false, preliminary = false)
            }
        }
        return result
    }

    // 新协议的未归属定稿已经由服务端扣除了逐人文字，补转后会重发剩余部分或用空串撤回。
    private fun realtimeType(event: JSONObject, type: String, segment: String, speaker: String?): String {
        if (type == "transcript" || type == "transcript_failure" || type == "segment") {
            rows.remove("live:$segment")
        }
        if (speaker != null) {
            when (type) {
                "transcript_pending" -> pending.add(speaker to segment)
                "transcript_failure", "transcript" -> if (event.optBoolean("final", true)) pending.remove(speaker to segment)
            }
            pendingTargets = pending.size.takeIf { it > 0 }
        }
        return when (type) {
            "transcript" -> {
                val final = event.optBoolean("final")
                when {
                    speaker == null || !event.optBoolean("enrollment_used") ->
                        if (final) "plain_transcript" else "plain_transcript_partial"
                    final -> "transcript"
                    else -> "transcript_partial"
                }
            }
            "transcript_failure" -> "target_failure"
            else -> type
        }
    }

    /**
     * 实时协议的 segment：段结束，只说谁在什么时候说话（不带文字，见服务端 API 文档）。记下段已结束（之后迟到的 partial 不再显示）
     * 和每个人在这段里开口的时间（按人转写只带整段起止）。
     */
    private fun realtimeTurns(segment: String, list: JSONArray) {
        if (!ended.add(segment)) return
        val drafts = rawDrafts.remove(segment).orEmpty()
        val confirmed = confirmedDrafts.remove(segment).orEmpty()
        reviewBySegment[segment] = reviewTurns(list, drafts, confirmed)
        if (drafts.isNotEmpty()) rememberOpening(segment, list, drafts.filter { meaningful(it.text) >= 6 })
        for (i in 0 until list.length()) {
            val t = list.getJSONObject(i)
            val who = t.optString("speaker_id").takeIf { it.isNotEmpty() && it != "null" }?.let(::canon) ?: continue
            segmentStarts.getOrPut(segment) { mutableMapOf() }.putIfAbsent(who, t.optDouble("start", 0.0))
        }
    }

    // 只有开头轮次可以直接用累积原文定位。换人后停止取字，避免把下一人的回答也补进去。
    private fun rememberOpening(segment: String, turns: JSONArray, drafts: List<Line>) {
        val first = turns.optJSONObject(0) ?: return
        val speaker = first.optString("speaker_id").takeUnless { it.isBlank() || it == "null" } ?: return
        val start = first.optDouble("start")
        val end = first.optDouble("end")
        if (!start.isFinite() || !end.isFinite() || end - start < 2.0) return
        val next = turns.optJSONObject(1)?.optDouble("start") ?: Double.POSITIVE_INFINITY
        if (next < end) return
        val inTurn = drafts.filter { it.end > start && it.end <= minOf(end + 0.25, next) }
        val last = inTurn.lastOrNull() ?: return
        if (end - last.end > 1.5 || meaningful(last.text) < 8) return
        fun norm(text: String) = text.filter { it.isLetterOrDigit() }.lowercase()
        val text = norm(last.text)
        // 换人后首个暂稿可能纠正句首，或补齐上一句的末尾。补字需在后续暂稿中再次看到相同断句。
        val revision = drafts.firstOrNull { it.end > last.end && it.end <= end + 1.2 }?.takeIf { candidate ->
            val updated = norm(candidate.text)
            val corrected = updated.length in 8..text.length && updated.commonSuffixWith(text).length >= 6
            val tail = text.takeLast(8)
            val position = updated.lastIndexOf(tail)
            val completed = position in 0..(text.length - tail.length) &&
                updated.length - position - tail.length in 1..4 &&
                candidate.text.lastOrNull() in sentenceEnds &&
                drafts.any { it.end > candidate.end && it.text.startsWith(candidate.text) }
            corrected || completed
        }
        if (revision == null && inTurn.dropLast(1).none { text.commonPrefixWith(norm(it.text)).length >= 6 }) return
        openingTurns[segment] = (revision ?: last).copy(speakerId = speaker, start = start, end = end, partial = false)
    }

    fun receive(event: JSONObject): Boolean {
        val incoming = event.optString("type")
        val segment = event.optString(if (realtime) "segment_id" else "segment")
        val speaker = event.optString(if (realtime) "speaker_id" else "speaker")
            .takeIf { it.isNotEmpty() && it != "null" }?.let(::canon)
        val type = if (realtime) realtimeType(event, incoming, segment, speaker) else incoming
        val key = "$speaker:$segment"
        if (segment.isNotEmpty()) order.getOrPut(segment) { order.size }
        when (type) {
            "ready" -> {
                sessionId = event.optString("session_id").ifEmpty { null }
                val seconds = event.optDouble("reference_ready_seconds", Double.NaN)
                if (seconds > 0) readySeconds = seconds
            }
            "speakers" -> {
                val list = event.optJSONArray("speakers") ?: JSONArray()
                val next = LinkedHashMap<String, Speaker>()
                for (i in 0 until list.length()) {
                    val s = list.getJSONObject(i)
                    val id = s.getString("id")
                    next[id] = Speaker(
                        id = id,
                        label = label(id),
                        enrolled = if (realtime) s.optJSONObject("enroll") != null else s.optBoolean("enrolled"),
                        progress = s.optDouble(if (realtime) "speech" else "progress", 0.0).let { if (it.isNaN()) 0.0 else it },
                        name = s.optString("name").takeIf { it.isNotBlank() && it != "null" },
                    )
                }
                val removed = roster.keys - next.keys
                roster.clear(); roster.putAll(next)
                if (!realtime) {
                    rows.entries.removeIf { it.value.speakerId in removed }
                    removed.forEach { enrollments.remove(it) }
                }
            }
            "merge" -> {
                val keep = event.optString("keep")
                val gone = event.optJSONArray("gone") ?: JSONArray().put(event.optString("gone"))
                for (i in 0 until gone.length()) {
                    receive(JSONObject().put("type", "speaker_merge")
                        .put("from_speaker", gone.optString(i)).put("into_speaker", keep))
                }
            }
            "speaker_merge" -> {
                val from = event.optString("from_speaker"); val into = event.optString("into_speaker")
                if (from.isEmpty() || into.isEmpty() || from == into) return false
                mergedInto[from] = into
                val moved = rows.values.filter { it.speakerId == from }
                moved.forEach { rows.remove(it.key) }
                for (row in moved) {
                    val k = "$into:${row.segment}"
                    val existing = rows[k]
                    if (existing == null || realtime && existing.partial && !row.partial) {
                        rows[k] = row.copy(key = k, speakerId = into)
                    } else if (realtime && !row.partial && row.text.isNotBlank() && existing.text != row.text) {
                        rows[k] = existing.copy(text = listOf(existing, row).sortedBy { it.start }.joinToString(" ") { it.text },
                            start = minOf(existing.start, row.start), end = maxOf(existing.end, row.end), failed = false)
                    }
                }
                for (i in turns.indices) if (turns[i].first == from) turns[i] = turns[i].copy(first = into)
                roster.remove(from)
                if (realtime) {
                    enrollments.remove(from)?.let { enrollments.putIfAbsent(into, it.copy(speakerId = into)) }
                }
            }
            "enrollment" -> {
                val audio = event.optString(if (realtime) "wav_b64" else "audio")
                if (speaker != null && audio.isNotEmpty()) enrollments[speaker] = Enrollment(speaker, event.optString("version"), audio, event.optDouble("speech", 0.0))
                return false
            }
            "profiles" -> { profiles = event.optJSONArray("profiles"); return false }
            // 不分人的整段原文：只在这一段还没有任何人的按人转写时显示（多是还没人注册好时），有了就让位。
            "plain_transcript", "plain_transcript_partial" -> {
                val k = "plain:$segment"
                val partial = type == "plain_transcript_partial"
                val text = event.optString("text")
                if (partial && rows[k]?.partial == false) return false
                // 空的中间结果不撤回已有的文字（不缩短、不消失）；定稿为空才删
                if (text.isBlank()) return if (partial) false else rows.remove(k) != null
                rows.remove("live:$segment")
                val s = event.optDouble("start", 0.0)
                rows[k] = Line(k, null, segment, s, event.optDouble("end", s), text, partial = partial, preliminary = false)
            }
            "partial" -> {
                val text = event.optString("text")
                // 已有这一段的原文时，实时文字只是它的一部分，不再单独记；空文字不撤回已显示的。
                // 实时协议里这段已经结束（轮次文字已到）时，迟到的 partial 是重复的，不再显示
                if (text.isBlank() || rows.containsKey("plain:$segment")) return false
                // 实时协议：这段已经结束（轮次文字已到），或已经有人的按人文字时，迟到的 partial 是同一句话，不再显示（与网页版一致）
                if (realtime && segment in ended) return false
                val prev = rows["live:$segment"]
                val line = Line("live:$segment", null, segment, event.optDouble("start", prev?.start ?: Double.MAX_VALUE),
                    event.optDouble("end", Double.MAX_VALUE), text, partial = true, preliminary = false)
                if (realtime) {
                    if (line.end.isFinite() && line.end != Double.MAX_VALUE && meaningful(text) >= 2) {
                        rawDrafts.getOrPut(segment) { mutableListOf() }.add(line)
                    }
                    if (rows.values.any { it.segment == segment && it.speakerId != null && !it.preliminary && it.text.isNotBlank() }) return false
                }
                rows[line.key] = line
            }
            "segment" -> {
                val list = event.optJSONArray("turns") ?: JSONArray()
                if (realtime) { realtimeTurns(segment, list); return true }
                for (i in 0 until list.length()) {
                    val t = list.getJSONObject(i)
                    val who = t.optString(if (realtime) "speaker_id" else "speaker").takeIf { it.isNotEmpty() && it != "null" }?.let(::canon)
                    val start = t.optDouble("start", t.optDouble("bg_ms", 0.0) / 1000)
                    val end = t.optDouble("end", t.optDouble("ed_ms", start * 1000) / 1000)
                    // 无主的轮次也记下（说话人记为空串）：按人转写没有自己的轮次时，用它定开口时间
                    if (realtime) {
                        if (who != null) segmentStarts.getOrPut(segment) { mutableMapOf() }.putIfAbsent(who, start)
                    } else turns.add(Triple(who ?: "", start, end))
                    if (!realtime && !rows.containsKey("$who:$segment")) {
                        val k = "pre:$segment:$i"
                        rows[k] = Line(k, who, segment, start, end, t.optString("text"), partial = true, preliminary = true)
                    }
                }
            }
            "transcript", "transcript_partial" -> {
                if (speaker == null) return false
                val partial = type == "transcript_partial"
                val text = event.optString("text")
                if (realtime) {
                    // 定稿之后（包括空定稿撤回）迟到的暂稿不再显示，否则撤回的灰字会重新冒出来；定稿之后再来的定稿照常替换
                    if (partial && key in finished) return false
                    if (!partial) finished += key
                }
                if (partial && rows[key]?.partial == false) return false
                if ((realtime || partial) && text.isBlank()) return rows.remove(key) != null
                // 不分人的原文不删：快照里会算出没被认领的部分
                val enrolled = roster.values.filter { it.enrolled }.map { it.id }.toSet()
                var start = if (event.has("start")) event.optDouble("start") else rows[key]?.start
                val it = rows.entries.iterator()
                while (it.hasNext()) {
                    val row = it.next().value
                    if (!row.preliminary || row.segment != segment) continue
                    if (row.speakerId == speaker) { if (start == null) start = row.start; it.remove() }
                    else if (!partial && (row.speakerId == null || row.speakerId in enrolled)) it.remove()
                }
                val s = start ?: 0.0
                val line = Line(key, speaker, segment, s, event.optDouble("end", s), text, partial = partial, preliminary = false)
                val previous = rows[key]
                if (realtime && partial && segment !in ended && previous != null && previous.end < line.end &&
                    meaningful(text) >= 3 && text.trimEnd().lastOrNull() in sentenceEnds && normalized(previous.text) == normalized(text)) {
                    // 后续暂稿可能把两个人的发言拼在一起，保留最早稳定的完整句。
                    confirmedDrafts.getOrPut(segment) { mutableMapOf() }.putIfAbsent(speaker, normalized(text))
                }
                rows[key] = line
                if (realtime && partial && meaningful(text) >= 4 && text.lastOrNull() in sentenceEnds) {
                    provisional[key] = line
                }
            }
            "transcript_edit" -> {
                val row = rows[key] ?: return false
                rows[key] = row.copy(text = event.optString("text"))
            }
            "target_failure" -> {
                if (speaker == null || rows[key]?.partial == false || !realtime && rows.containsKey(key)) return false
                // 实时协议：按服务端文档撤下这个人这段的暂定文字（暂稿可能是候选说话人的，不可靠），之后迟到的暂稿也不再显示
                if (realtime) finished += key
                val s = event.optDouble("start", 0.0)
                rows[key] = Line(key, speaker, segment, s, event.optDouble("end", s), "", partial = false, preliminary = false, failed = true)
            }
            "transcript_pending" -> return true
            "speaker_command_error" -> notices.add(Notice.SERVICE_ERROR)
            "target_progress" -> pendingTargets = event.optInt("pending", 0)
            "speaker_limit" -> if (!notices.add(Notice.SPEAKER_LIMIT)) return false
            "error" -> {
                if (event.optString("code") == "gateway_closed" || event.optBoolean("fatal")) gatewayClosed = true
                notices.add(Notice.SERVICE_ERROR)
            }
            "done" -> {
                done = true
                pendingTargets = null
                val enrolled = roster.values.filter { it.enrolled }.map { it.id }.toSet()
                if (enrolled.isNotEmpty()) rows.entries.removeIf { it.value.preliminary && (it.value.speakerId == null || it.value.speakerId in enrolled) }
                // 没等到定稿的原文和实时文字转成定稿保留（不删）
                for ((k, row) in rows.entries.toList()) if (row.speakerId == null && row.partial) rows[k] = row.copy(partial = false)
            }
            else -> return false
        }
        return true
    }

    /** 整场的纯文字稿（导出、保存用）：只取已出字的行。 */
    fun transcriptText(): String {
        val snap = snapshot(forSave = true)
        val names = snap.speakers.associate { it.id to it.displayName() }
        return snap.lines.filter { it.text.isNotBlank() && !it.partial }.joinToString("\n") { line ->
            "${line.speakerId?.let { names[it] } ?: UNASSIGNED} ${clock(line.start)}：${line.text}"
        }
    }

    companion object {
        /** 没认出是谁说的整段原文，显示和保存时用这个名字。 */
        const val UNASSIGNED = "未确认说话人"

        fun clock(seconds: Double): String {
            // 没有时间的行（旧版本保存过占位的无穷大）不显示成一长串数字
            if (!seconds.isFinite() || seconds >= 100 * 3600) return "--:--"
            val total = seconds.coerceAtLeast(0.0).toLong()
            return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60) else "%02d:%02d".format(total / 60, total % 60)
        }
    }
}
