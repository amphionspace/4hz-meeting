package ai.fourhz.meeting.ui

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.summary.LlmModel
import ai.fourhz.meeting.summary.MeetingSummary
import ai.fourhz.meeting.summary.SummaryJobs
import ai.fourhz.meeting.summary.SummaryTemplate
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 会议详情的「总结」页：生成中 / 失败 / 已有的几份总结；可以换模板、换模型再生成。 */
@Composable
fun SummaryPane(app: MeetingApp, m: Meeting, modifier: Modifier, onOpenSettings: () -> Unit, summaryId: String?) {
    val jobs by SummaryJobs.jobs.collectAsStateWithLifecycle()
    val job = jobs[m.id]
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(job?.running) { version++ } // 跑完（成功或失败）都重新读一次
    val summaries = remember(m.id, version) { app.store.summaries(m.id) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState(
        initialFirstVisibleItemIndex = summaries.indexOfFirst { it.id == summaryId }.coerceAtLeast(0)
    )
    var generating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<MeetingSummary?>(null) }
    val hasText = m.lines.any { it.text.isNotBlank() }
    val models = remember(version) { app.settings.models }

    Column(modifier.fillMaxWidth()) {
        when {
            job?.running == true -> Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("正在用「${job.templateName}」生成总结 · ${job.modelName}", style = MaterialTheme.typography.bodyMedium)
                    Text(job.step ?: "一般要几十秒，可以先离开这个页面", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            job?.error != null -> {
                Banner("「${job.templateName}」没有生成：${job.error}", "重试", onAction = { SummaryJobs.dismiss(m.id); generating = true })
                TextButton({ SummaryJobs.dismiss(m.id) }, Modifier.padding(start = 8.dp)) { Text("知道了") }
            }
            !hasText -> Unit
            models.isEmpty() -> if (summaries.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("添加大模型后可以再生成", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onOpenSettings) { Text("去设置添加") }
            }
            else -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (summaries.isEmpty()) "还没有总结" else "${summaries.size} 份总结", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ generating = true }) { Text(if (summaries.isEmpty()) "生成总结" else "再生成一份") }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !hasText && summaries.isEmpty() -> Empty("这场没有文字，没法总结")
                models.isEmpty() && summaries.isEmpty() -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("还没有配置大模型", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("总结由你自己的大模型生成（支持 OpenAI 兼容接口）。添加后可以选模板生成，也可以设成会后自动总结。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onOpenSettings) { Text("去设置添加") }
                }
                summaries.isEmpty() && job?.running == true -> Empty("总结生成后会出现在这里。\n可以先切到「文字」看完整转写。")
                summaries.isEmpty() -> Empty("选一个模板，用你配置的大模型生成会议总结")
                else -> LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), state = list, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(summaries, key = { it.id }) { s -> Card(Modifier.animateItem(), padding = 18) { SummaryItem(s, m, onDelete = { deleting = s }) } }
                }
            }
        }
    }

    if (generating) GenerateDialog(app.settings.templates, models, app.settings.summaryTemplateId, app.settings.summaryModelId, onDismiss = { generating = false }) { t, model ->
        generating = false
        SummaryJobs.start(app, m.id, t, model)
    }
    deleting?.let { s -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除这份总结？") }, text = { Text("「${s.templateName}」· ${s.modelName}，删除后不能恢复，可以重新生成。") },
        confirmButton = { TextButton({ app.store.deleteSummary(m.id, s.id); deleting = null; version++ }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = null }) { Text("取消") } }) }
}

@Composable
private fun Empty(text: String) = Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

@Composable
private fun SummaryItem(s: MeetingSummary, m: Meeting, onDelete: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var menu by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(2000); copied = false } }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.templateName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (s.auto) { Spacer(Modifier.width(8.dp)); StatusTag("会后自动") }
                }
            }
            IconButton({ clipboard.setText(AnnotatedString("${m.title} · ${s.templateName}\n\n${s.text}")); copied = true }) { Icon(Icons.Outlined.ContentCopy, "复制总结", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            IconButton({
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "${m.title} · ${s.templateName}").putExtra(Intent.EXTRA_TEXT, "${m.title} · ${s.templateName}\n\n${s.text}"), "分享总结"))
            }) { Icon(Icons.Outlined.Share, "分享总结", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "更多操作", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("删除这份总结", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
        Text(if (copied) "已复制到剪贴板" else "${s.modelName} · ${SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(s.createdAt))}",
            style = MaterialTheme.typography.bodySmall, color = if (copied) Palette.ok else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        HorizontalDivider(Modifier.padding(vertical = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
        MarkdownText(s.text)
    }
}

/** 选模板和模型。没填完整的模型不能选。 */
@Composable
fun GenerateDialog(templates: List<SummaryTemplate>, models: List<LlmModel>, templateId: String, modelId: String, onDismiss: () -> Unit, onGenerate: (SummaryTemplate, LlmModel) -> Unit) {
    var t by remember { mutableStateOf(templates.firstOrNull { it.id == templateId } ?: templates.first()) }
    var model by remember { mutableStateOf(models.firstOrNull { it.id == modelId && it.valid } ?: models.firstOrNull { it.valid }) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("生成总结") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("模板", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            templates.forEach { x -> Choice(x.name, x.summaryLine.ifEmpty { null }, t.id == x.id, true) { t = x } }
            Spacer(Modifier.height(12.dp))
            Text("大模型", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            models.forEach { x -> Choice(x.name, if (x.valid) x.detail else "没填完整，到设置里补全", model?.id == x.id, x.valid) { model = x } }
            Spacer(Modifier.height(8.dp))
            Text("会议文字会发给所选的大模型。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, confirmButton = { TextButton({ model?.let { onGenerate(t, it) } }, enabled = model != null) { Text("生成") } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } })
}

@Composable
fun Choice(title: String, hint: String?, checked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(checked, onClick, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
