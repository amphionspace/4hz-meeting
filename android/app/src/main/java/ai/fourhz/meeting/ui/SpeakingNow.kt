package ai.fourhz.meeting.ui

import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.Speakers
import ai.fourhz.meeting.stream.Line
import androidx.compose.ui.res.stringResource
import ai.fourhz.meeting.stream.Speaker
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * 「正在说」区的状态：哪些暂稿在显示，刚定稿的在这里停多久再进转写列表，被撤回的淡出多久再让位。
 * 只有逻辑，时间由调用方传入，便于单测。
 */
internal class SpeakingBoard(private val linger: Long = 800, private val fade: Long = 500) {
    enum class State { DRAFT, SETTLED, WITHDRAWN }
    data class Row(val line: Line, val state: State, val since: Long)

    private val rows = LinkedHashMap<String, Row>()

    /**
     * 用快照里的最新行更新，返回要显示的行（按开始时间）。
     * 暂稿按段合成一行、不标人：服务端会为几个候选说话人各出一份暂稿，段结束才知道是谁，标了人常常标错。
     * 这一段的定稿到了，就换成定稿（带人名）停一下；一段出了几个人的定稿时，最早的那句停在这里，其余直接进列表。
     */
    fun update(lines: List<Line>, now: Long): List<Row> {
        val finals = lines.filter { !draft(it) && !it.failed && it.text.isNotBlank() }.groupBy { it.segment }
        // 和这一段已有定稿说的是同一句的暂稿（其他候选人的那份）不再显示
        val drafts = lines.filter { l -> draft(l) && l.text.isNotBlank() && finals[l.segment].orEmpty().none { covers(it.text, l.text) } }
            .groupBy { it.segment }.mapValues { (segment, d) ->
                Line("draft:$segment", null, segment, d.minOf { it.start }, d.maxOf { it.end }, d.maxBy { it.text.length }.text, partial = true, preliminary = false)
            }
        for ((k, r) in rows.entries.toList()) {
            val segment = r.line.segment
            when {
                r.state != State.DRAFT -> if (now - r.since >= wait(r.state)) rows.remove(k)
                drafts[segment] != null -> rows[k] = r.copy(line = drafts.getValue(segment))
                // 只接替刚到的定稿；已经在列表里的不再挪回来
                else -> rows[k] = finals[segment]?.filter { it.key !in seen }?.minByOrNull { it.start }?.let { Row(it, State.SETTLED, now) }
                    ?: Row(r.line, State.WITHDRAWN, now)
            }
        }
        val shown = rows.values.filter { it.state != State.WITHDRAWN }.map { it.line.segment }.toSet()
        for ((segment, l) in drafts) if (segment !in shown) rows[l.key] = Row(l, State.DRAFT, now)
        finals.values.forEach { f -> f.forEach { seen += it.key } }
        return rows.values.sortedBy { it.line.start }
    }

    private val seen = HashSet<String>()

    /** 定稿是否已经包含这句暂稿（忽略标点和空格）。 */
    private fun covers(final: String, draft: String): Boolean {
        val f = bare(final); val d = bare(draft)
        return d.isNotEmpty() && (f.startsWith(d) || d.startsWith(f) || f.contains(d))
    }

    private fun bare(t: String) = t.filter { it.isLetterOrDigit() }

    /** 刚定稿、还停在「正在说」里的行：转写列表先不显示，免得同一句出现两处。 */
    fun holding(): Set<String> = rows.values.filter { it.state == State.SETTLED }.map { it.line.key }.toSet()

    /** 下一次停留或淡出到期的时间；没有就是 null。 */
    fun nextChange(): Long? = rows.values.filter { it.state != State.DRAFT }.minOfOrNull { it.since + wait(it.state) }

    private fun wait(s: State) = if (s == State.SETTLED) linger else fade

    companion object {
        fun draft(l: Line) = l.partial || l.preliminary
    }
}

/**
 * 转写列表下方的「正在说」：每段还在识别的话一行，最多显示最近两行文字，新字淡入（约 320 毫秒）；
 * 定稿后以正文颜色停一下再进列表，撤回的淡出。没人在说时不占位置。
 */
@Composable
internal fun SpeakingNow(rows: List<SpeakingBoard.Row>, speakers: Map<String, Speaker>, name: (Speaker) -> String, compact: Boolean = false) {
    Column(Modifier.fillMaxWidth().animateContentSize(tween(200))) {
        if (rows.isEmpty()) return@Column
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.ui_speaking_now), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // 横屏手机高度有限：最多两段，每段一行
            for (r in rows.takeLast(if (compact) 2 else 3)) key(r.line.key) { SpeakingRow(r, r.line.speakerId?.let(speakers::get), name, if (compact) 1 else 2) }
        }
    }
}

@Composable
private fun SpeakingRow(row: SpeakingBoard.Row, speaker: Speaker?, name: (Speaker) -> String, maxLines: Int) {
    val gone = row.state == SpeakingBoard.State.WITHDRAWN
    val alpha by animateFloatAsState(if (gone) 0f else 1f, tween(if (gone) 500 else 150), label = "speaking")
    val dot = speaker?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.outline
    val textColor = if (row.state == SpeakingBoard.State.SETTLED) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).alpha(alpha)) {
        Box(Modifier.padding(top = 8.dp).size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(if (speaker == null) stringResource(R.string.ui_identifying) else Speakers.display(name(speaker), speaker.label), 
style = MaterialTheme.typography.labelMedium,
                color = if (speaker == null) MaterialTheme.colorScheme.onSurfaceVariant else dot)
            FadingTail(row.line.text, textColor, MaterialTheme.typography.bodyLarge, maxLines)
        }
    }
}

/** 只显示最后几行（长句看得到最新的字），和上一次相比新增的字淡入，已有的字原地不动。 */
@Composable
private fun FadingTail(text: String, color: Color, style: TextStyle, maxLines: Int) {
    val last = remember { arrayOf("") }
    val stable = remember(text) { text.commonPrefixWith(last[0]).length }
    val fade = remember(text) { Animatable(if (stable == text.length) 1f else 0f) }
    LaunchedEffect(text) { last[0] = text; fade.animateTo(1f, tween(320)) }
    val shown = buildAnnotatedString {
        append(text.take(stable))
        withStyle(SpanStyle(color = color.copy(alpha = color.alpha * (0.25f + 0.75f * fade.value)))) { append(text.drop(stable)) }
    }
    val twoLines = with(LocalDensity.current) { (style.lineHeight * maxLines).toDp() }
    Box(Modifier.fillMaxWidth().heightIn(max = twoLines).clipToBounds()) {
        Text(shown, Modifier.fillMaxWidth().wrapContentHeight(Alignment.Bottom, unbounded = true), style = style, color = color)
    }
}
