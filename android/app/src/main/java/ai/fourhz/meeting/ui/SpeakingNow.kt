package ai.fourhz.meeting.ui

import ai.fourhz.meeting.stream.Line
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

    /** 用快照里的最新行更新，返回要显示的行（按开始时间）。 */
    fun update(lines: List<Line>, now: Long): List<Row> {
        val byKey = lines.associateBy { it.key }
        for ((k, r) in rows.entries.toList()) {
            val l = byKey[k]
            when {
                r.state != State.DRAFT -> if (now - r.since >= wait(r.state)) rows.remove(k)
                l == null || l.text.isBlank() || l.failed -> rows[k] = Row(r.line, State.WITHDRAWN, now)
                draft(l) -> rows[k] = r.copy(line = l)
                else -> rows[k] = Row(l, State.SETTLED, now)
            }
        }
        for (l in lines) if (draft(l) && l.text.isNotBlank() && l.key !in rows) rows[l.key] = Row(l, State.DRAFT, now)
        return rows.values.sortedBy { it.line.start }
    }

    /** 刚定稿、还停在「正在说」里的行：转写列表先不显示，免得同一句出现两处。 */
    fun holding(): Set<String> = rows.filterValues { it.state == State.SETTLED }.keys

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
internal fun SpeakingNow(rows: List<SpeakingBoard.Row>, speakers: Map<String, Speaker>, name: (Speaker) -> String) {
    Column(Modifier.fillMaxWidth().animateContentSize(tween(200))) {
        if (rows.isEmpty()) return@Column
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("正在说", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (r in rows.takeLast(MAX_ROWS)) key(r.line.key) { SpeakingRow(r, r.line.speakerId?.let(speakers::get), name) }
        }
    }
}

private const val MAX_ROWS = 3

@Composable
private fun SpeakingRow(row: SpeakingBoard.Row, speaker: Speaker?, name: (Speaker) -> String) {
    val gone = row.state == SpeakingBoard.State.WITHDRAWN
    val alpha by animateFloatAsState(if (gone) 0f else 1f, tween(if (gone) 500 else 150), label = "speaking")
    val dot = speaker?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.outline
    val textColor = if (row.state == SpeakingBoard.State.SETTLED) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).alpha(alpha)) {
        Box(Modifier.padding(top = 8.dp).size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(if (speaker == null) "识别中" else name(speaker), style = MaterialTheme.typography.labelMedium,
                color = if (speaker == null) MaterialTheme.colorScheme.onSurfaceVariant else dot)
            FadingTail(row.line.text, textColor, MaterialTheme.typography.bodyLarge)
        }
    }
}

/** 只显示最后两行（长句看得到最新的字），和上一次相比新增的字淡入，已有的字原地不动。 */
@Composable
private fun FadingTail(text: String, color: Color, style: TextStyle) {
    val last = remember { arrayOf("") }
    val stable = remember(text) { text.commonPrefixWith(last[0]).length }
    val fade = remember(text) { Animatable(if (stable == text.length) 1f else 0f) }
    LaunchedEffect(text) { last[0] = text; fade.animateTo(1f, tween(320)) }
    val shown = buildAnnotatedString {
        append(text.take(stable))
        withStyle(SpanStyle(color = color.copy(alpha = color.alpha * (0.25f + 0.75f * fade.value)))) { append(text.drop(stable)) }
    }
    val twoLines = with(LocalDensity.current) { (style.lineHeight * 2).toDp() }
    Box(Modifier.fillMaxWidth().heightIn(max = twoLines).clipToBounds()) {
        Text(shown, Modifier.fillMaxWidth().wrapContentHeight(Alignment.Bottom, unbounded = true), style = style, color = color)
    }
}
