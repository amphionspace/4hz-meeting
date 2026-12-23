package ai.fourhz.meeting.ui

import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.i18n.tr
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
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
        Tone.WARN -> Palette.recordingSoft to Palette.recordingInk
        Tone.ERROR -> Palette.dangerSoft to Palette.danger
    }
    Row(Modifier.clip(PillShape).background(bg).padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    StepState.DONE -> Box(Modifier.size(18.dp).clip(CircleShape).background(Palette.ok), contentAlignment = Alignment.Center) { Text("✓", color = Palette.paper, style = MaterialTheme.typography.labelSmall) }
                    StepState.FAILED -> Box(Modifier.size(18.dp).clip(CircleShape).background(Palette.danger), contentAlignment = Alignment.Center) { Text("!", color = Palette.paper, style = MaterialTheme.typography.labelSmall) }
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

/**
 * 全 App 唯一的日期格式入口：
 * - [dayLabel]：今天 / 昨天 / 12月1日 周一（不是今年时带年份），用于列表分组；
 * - [timeOfDay]：14:05；
 * - [dateTimeLabel]：今天 14:05 / 12月1日 周一 14:05，用于详情、总结。
 */
fun dayLabel(time: Long): String {
    val cal = java.util.Calendar.getInstance()
    val year = cal.get(java.util.Calendar.YEAR)
    val today = cal.apply { timeInMillis = System.currentTimeMillis(); set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
    val day = 24 * 3600 * 1000L
    val sameYear = java.util.Calendar.getInstance().apply { timeInMillis = time }.get(java.util.Calendar.YEAR) == year
    return when {
        time >= today && time < today + day -> tr(R.string.ui_today)
        time >= today - day && time < today -> tr(R.string.ui_yesterday)
        else -> java.text.SimpleDateFormat(
            if (sameYear) Lang.pick("M月d日 EEE", "EEE, MMM d") else Lang.pick("yyyy年M月d日", "MMM d, yyyy"),
            Lang.pick(java.util.Locale.CHINA, java.util.Locale.ENGLISH)).format(java.util.Date(time))
    }
}

fun timeOfDay(time: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date(time))

fun dateTimeLabel(time: Long): String = dayLabel(time) + " " + timeOfDay(time)

/** 时长：「1 分 51 秒」「42 分钟」「1 小时 5 分」。 */
fun durationLabel(seconds: Double): String {
    val s = seconds.toInt().coerceAtLeast(1)
    return when {
        s < 60 -> tr(R.string.ui_duration_s, s)
        s < 600 -> tr(R.string.ui_duration_ms, s / 60, s % 60)
        s < 3600 -> tr(R.string.ui_duration_m, Math.round(s / 60.0))
        else -> tr(R.string.ui_duration_hm, s / 3600, (s % 3600) / 60)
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
        is Block.Heading -> inSummary = listOf("概要", "结论", "摘要", "总结", "要点", "Summary", "Overview", "Conclusion", "Key points", "Highlights").any { b.text.contains(it, ignoreCase = true) }
        is Block.Paragraph -> { if (inSummary) return clean(b.text); if (firstText == null) firstText = clean(b.text) }
        is Block.Bullet -> { if (inSummary) return clean(b.text); if (firstText == null) firstText = clean(b.text) }
        else -> Unit
    }
    firstText?.let { return it }
    val todos = blocks.filterIsInstance<Block.Todo>()
    if (todos.isNotEmpty()) {
        val items = todos.take(3).joinToString(Lang.pick("；", "; ")) { t -> t.owner?.let { Lang.pick("${clean(t.task)}（$it）", "${clean(t.task)} ($it)") } ?: clean(t.task) }
        // 单测在 JVM 上直接调用，这里不能取资源
        return if (todos.size > 3) Lang.pick("待办：$items 等 ${todos.size} 项", "To-do: $items (${todos.size} total)") else Lang.pick("待办：$items", "To-do: $items")
    }
    return ""
}

/**
 * 提示条，三级：信息（品牌浅底）、警告（琥珀浅底）、错误（红色浅底，常驻，带恢复按钮）；完成用 [Tone.OK]。
 * 同一区域的提示一律用它，不混用纯文字。
 */
@Composable
fun Banner(text: String, action: String? = null, onAction: () -> Unit = {}, ok: Boolean = false, icon: ImageVector? = null, tone: Tone? = null, modifier: Modifier = Modifier, inset: Int = 16) {
    val level = tone ?: when { ok -> Tone.OK; icon != null -> Tone.BRAND; else -> Tone.WARN }
    val (bg, fg) = when (level) {
        Tone.OK -> Palette.okSoft to Palette.ok
        Tone.ERROR -> Palette.dangerSoft to Palette.danger
        Tone.WARN -> Palette.recordingSoft to Palette.recordingInk
        else -> Palette.brandSoft to Palette.brand
    }
    val glyph = icon ?: when (level) {
        Tone.OK -> Icons.Outlined.CheckCircle
        Tone.ERROR -> Icons.Outlined.ErrorOutline
        Tone.WARN -> Icons.Outlined.WarningAmber
        else -> Icons.Outlined.Info
    }
    Row(modifier.fillMaxWidth().padding(horizontal = inset.dp, vertical = 4.dp).clip(ControlShape).background(bg)
        .heightIn(min = 48.dp).padding(start = 12.dp, end = if (action != null) 4.dp else 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(glyph, null, Modifier.size(18.dp), tint = fg)
        Spacer(Modifier.width(8.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        if (action != null) TextButton(onAction, Modifier.heightIn(min = 48.dp)) { Text(action, color = fg) }
    }
}

/** 单选行：单选框 + 标题 + 可选说明，整行可点，行高不小于 48 dp。设置、导入、生成总结共用。 */
@Composable
fun Choice(title: String, hint: String?, checked: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(ControlShape).selectable(checked, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(checked, null, enabled = enabled)
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** 选一个：对话框里一列 [Choice]，点了就生效。 */
@Composable
fun ChoiceDialog(title: String, options: List<Pair<String, String>>, selected: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) { options.forEach { (id, name) -> Choice(name, null, id == selected, true) { onPick(id) } } }
    }, confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.ui_cancel)) } })

}

/** 「标签 …… 当前值 ›」一行，点开选择。 */
@Composable
fun PickRow(label: String, value: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(ControlShape).clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text("$value  ›", color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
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
