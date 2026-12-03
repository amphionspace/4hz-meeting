package ai.fourhz.meeting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

val CardShape = RoundedCornerShape(16.dp)

/** 白底卡片：列表、设置分组、导入进度都用它，保持同一种圆角和描边。 */
@Composable
fun Card(modifier: Modifier = Modifier, padding: Int = 16, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surface)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape).padding(padding.dp), content = content)
}

/** 状态小标签：文字 + 浅底色，不只靠颜色。 */
enum class Tone { NEUTRAL, BRAND, OK, WARN, ERROR }

@Composable
fun StatusTag(text: String, tone: Tone = Tone.NEUTRAL, busy: Boolean = false) {
    val (bg, fg) = when (tone) {
        Tone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurfaceVariant
        Tone.BRAND -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        Tone.OK -> Palette.okSoft to Palette.ok
        Tone.WARN -> Palette.recordingSoft to Color(0xFF8A5600)
        Tone.ERROR -> Color(0xFFFBE9E9) to Palette.danger
    }
    Row(Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        if (busy) { CircularProgressIndicator(Modifier.size(10.dp), color = fg, strokeWidth = 1.5.dp); Spacer(Modifier.width(5.dp)) }
        Text(text, style = MaterialTheme.typography.labelMedium, color = fg)
    }
}

/** 说话人色点 + 名字。 */
@Composable
fun SpeakerDot(label: Int, size: Int = 8) = Box(Modifier.size(size.dp).clip(CircleShape).background(Palette.speaker(label)))

/** 页面里的小节标题。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        trailing?.invoke()
    }
}

/** 步骤：等待 / 进行中 / 完成 / 跳过，用图形和文字一起表达。 */
enum class StepState { WAITING, ACTIVE, DONE, SKIPPED, FAILED }

@Composable
fun Step(title: String, detail: String?, state: StepState, last: Boolean = false) {
    Row(Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                when (state) {
                    StepState.ACTIVE -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    StepState.DONE -> Box(Modifier.size(18.dp).clip(CircleShape).background(Palette.ok), contentAlignment = Alignment.Center) { Text("✓", color = Color.White, style = MaterialTheme.typography.labelSmall) }
                    StepState.FAILED -> Box(Modifier.size(18.dp).clip(CircleShape).background(Palette.danger), contentAlignment = Alignment.Center) { Text("!", color = Color.White, style = MaterialTheme.typography.labelSmall) }
                    else -> Box(Modifier.size(12.dp).clip(CircleShape).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
                }
            }
            if (!last) Box(Modifier.width(2.dp).height(26.dp).background(if (state == StepState.DONE) Palette.ok.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(top = 1.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (state == StepState.ACTIVE) FontWeight.SemiBold else FontWeight.Normal,
                color = when (state) { StepState.WAITING, StepState.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant; StepState.FAILED -> Palette.danger; else -> MaterialTheme.colorScheme.onSurface })
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** 中文友好的日期分组：今天 / 昨天 / 12月1日 周一。 */
fun dayLabel(time: Long): String {
    val cal = java.util.Calendar.getInstance()
    val today = cal.apply { timeInMillis = System.currentTimeMillis(); set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
    val day = 24 * 3600 * 1000L
    return when {
        time >= today -> "今天"
        time >= today - day -> "昨天"
        else -> java.text.SimpleDateFormat("M月d日 EEE", java.util.Locale.CHINA).format(java.util.Date(time))
    }
}

/** 时长：「1 分 51 秒」「42 分钟」「1 小时 5 分」。 */
fun durationLabel(seconds: Double): String {
    val s = seconds.toInt().coerceAtLeast(1)
    return when {
        s < 60 -> "$s 秒"
        s < 600 -> "${s / 60} 分 ${s % 60} 秒"
        s < 3600 -> "${Math.round(s / 60.0)} 分钟"
        else -> "${s / 3600} 小时 ${(s % 3600) / 60} 分"
    }
}

/**
 * 列表卡片上的总结预览：优先取「概要 / 结论 / 摘要」小节的第一段，其次第一段正文或第一条要点；
 * 只有待办时写成「待办：事项（负责人）」，不直接露出「事项 — 未提及 — 未提及」这种格式。
 */
fun plainPreview(markdown: String): String {
    val blocks = SummaryFormat.parse(markdown)
    fun clean(s: String) = s.replace("**", "").trim()
    var inSummary = false
    var firstText: String? = null
    for (b in blocks) when (b) {
        is Block.Heading -> inSummary = listOf("概要", "结论", "摘要", "总结", "要点").any { it in b.text }
        is Block.Paragraph -> { if (inSummary) return clean(b.text); if (firstText == null) firstText = clean(b.text) }
        is Block.Bullet -> { if (inSummary) return clean(b.text); if (firstText == null) firstText = clean(b.text) }
        else -> Unit
    }
    firstText?.let { return it }
    val todos = blocks.filterIsInstance<Block.Todo>()
    if (todos.isNotEmpty()) return "待办：" + todos.take(3).joinToString("；") { t -> clean(t.task) + (t.owner?.let { "（$it）" } ?: "") } + if (todos.size > 3) " 等 ${todos.size} 项" else ""
    return ""
}

@Composable
fun Gap(h: Int) = Spacer(Modifier.height(h.dp))

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Labeled(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
