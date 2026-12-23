package ai.fourhz.meeting.ui

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
fun SummaryPane(app: MeetingApp, m: Meeting, modifier: Modifier, onOpenSettings: () -> Unit) {
    val jobs by SummaryJobs.jobs.collectAsStateWithLifecycle()
    val job = jobs[m.id]
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(job?.running) { version++ } // 跑完（成功或失败）都重新读一次
    val summaries = remember(m.id, version) { app.store.summaries(m.id) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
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
                    Text(stringResource(R.string.summary_generating, job.templateName, job.modelName), style = MaterialTheme.typography.bodyMedium)
                    Text(job.step ?: stringResource(R.string.summary_generating_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            job?.error != null -> {
                Banner(stringResource(R.string.summary_failed, job.templateName, job.error.orEmpty()), stringResource(R.string.home_retry), onAction = { SummaryJobs.dismiss(m.id); generating = true })
                TextButton({ SummaryJobs.dismiss(m.id) }, Modifier.padding(start = 8.dp)) { Text(stringResource(R.string.home_got_it)) }
            }
            !hasText -> Unit
            models.isEmpty() -> if (summaries.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.summary_add_model_to_regen), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onOpenSettings) { Text(stringResource(R.string.summary_go_add)) }
            }
            else -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (summaries.isEmpty()) stringResource(R.string.summary_none) else pluralStringResource(R.plurals.summary_count, summaries.size, summaries.size), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ generating = true }) { Text(stringResource(if (summaries.isEmpty()) R.string.summary_generate else R.string.summary_generate_another)) }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !hasText && summaries.isEmpty() -> Empty(stringResource(R.string.summary_no_text))
                models.isEmpty() && summaries.isEmpty() -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.summary_no_model_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.summary_no_model_detail),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onOpenSettings) { Text(stringResource(R.string.summary_go_add)) }
                }
                summaries.isEmpty() && job?.running == true -> Empty(stringResource(R.string.summary_pending))
                summaries.isEmpty() -> Empty(stringResource(R.string.summary_pick_template))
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
    deleting?.let { s -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.summary_delete_title)) }, text = { Text(stringResource(R.string.summary_delete_text, s.templateName, s.modelName)) },
        confirmButton = { TextButton({ app.store.deleteSummary(m.id, s.id); deleting = null; version++ }) { Text(stringResource(R.string.home_delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.home_cancel)) } }) }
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
                    if (s.auto) { Spacer(Modifier.width(8.dp)); StatusTag(stringResource(R.string.summary_auto)) }
                }
            }
            IconButton({ clipboard.setText(AnnotatedString("${m.title} · ${s.templateName}\n\n${s.text}")); copied = true }) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.summary_copy), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            IconButton({
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "${m.title} · ${s.templateName}").putExtra(Intent.EXTRA_TEXT, "${m.title} · ${s.templateName}\n\n${s.text}"), context.getString(R.string.summary_share)))
            }) { Icon(Icons.Outlined.Share, stringResource(R.string.summary_share), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.home_more_actions), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.summary_delete), color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
                }
            }
        }
        Text(if (copied) stringResource(R.string.summary_copied) else "${s.modelName} · ${dateTimeLabel(s.createdAt)}",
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
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.summary_generate)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.summary_template), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            templates.forEach { x -> Choice(x.name, x.summaryLine.ifEmpty { null }, t.id == x.id, true) { t = x } }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.summary_model), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            models.forEach { x -> Choice(x.name, if (x.valid) x.detail else stringResource(R.string.summary_model_incomplete), model?.id == x.id, x.valid) { model = x } }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.summary_data_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, confirmButton = { TextButton({ model?.let { onGenerate(t, it) } }, enabled = model != null) { Text(stringResource(R.string.summary_generate_action)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.home_cancel)) } })
}

