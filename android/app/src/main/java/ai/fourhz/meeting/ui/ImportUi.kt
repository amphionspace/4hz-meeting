package ai.fourhz.meeting.ui

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.service.LiveState
import ai.fourhz.meeting.service.MeetingController
import ai.fourhz.meeting.service.MeetingService
import ai.fourhz.meeting.service.Phase
import ai.fourhz.meeting.service.Transcribing
import ai.fourhz.meeting.stream.MeetingReducer
import android.app.Activity
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 导入前确认：文件、时长和预计用时、会议名，以及转写完要不要直接生成总结（默认跟设置里的「会后自动总结」）。
 * 没配大模型时总结一栏给出去设置的入口，不影响导入。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSheet(app: MeetingApp, uri: Uri, fileName: String, retranscribe: Boolean, onDismiss: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val s = app.settings
    val models = remember { s.models.filter { it.valid } }
    val templates = remember { s.templates }
    var title by remember { mutableStateOf(fileName) }
    var seconds by remember { mutableStateOf<Double?>(null) }
    var summarize by remember { mutableStateOf(models.isNotEmpty() && (s.summaryAuto || retranscribe.not())) }
    var template by remember { mutableStateOf(templates.firstOrNull { it.id == s.summaryTemplateId } ?: templates.first()) }
    var model by remember { mutableStateOf(models.firstOrNull { it.id == s.summaryModelId } ?: models.firstOrNull()) }
    var picking by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(uri) {
        seconds = withContext(Dispatchers.IO) {
            try { MediaMetadataRetriever().run { setDataSource(context, uri); val ms = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull(); release(); ms?.div(1000.0) } } catch (e: Exception) { null }
        }
    }
    val tooLong = s.realtime && (seconds ?: 0.0) > 10800
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(if (retranscribe) "重新转写" else "导入录音", style = MaterialTheme.typography.titleLarge)
            if (s.supportsVoices && s.configured) VoicePicker(s)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.AudioFile, null, tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(fileName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    Hint(seconds?.let { "时长 ${MeetingReducer.clock(it)} · 转写约需 ${durationLabel(it)}" } ?: "正在读取时长…")
                }
            }
            OutlinedTextField(title, { title = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("会议名称") }, singleLine = true)
            if (tooLong) Text("当前服务单次最多转写 3 小时，请分段后导入。", color = MaterialTheme.colorScheme.error)
            else Hint("转写按录音原速进行，期间可以锁屏或切到其他应用，完成后会通知你。")

            Card(padding = 14) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("转写完成后生成总结")
                        Hint(if (models.isEmpty()) "还没有配置大模型" else "会议文字会发给所选的大模型")
                    }
                    Switch(summarize, { summarize = it }, enabled = models.isNotEmpty())
                }
                if (models.isEmpty()) TextButton({ onDismiss(); onOpenSettings() }, Modifier.padding(top = 4.dp)) { Text("去设置添加大模型") }
                if (summarize && model != null) {
                    Gap(8)
                    PickRow("模板", template.name) { picking = "template" }
                    PickRow("大模型", model!!.name) { picking = "model" }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onDismiss, Modifier.weight(1f).height(48.dp)) { Text("取消") }
                Button({
                    onDismiss()
                    MeetingService.startImport(context, uri, title.trim().ifEmpty { fileName }, if (summarize && model != null) "${template.id}|${model!!.id}" else "off")
                }, Modifier.weight(1f).height(48.dp), enabled = !tooLong) { Text("开始转写") }
            }
        }
    }
    when (picking) {
        "template" -> ChoiceDialog("总结模板", templates.map { it.id to it.name }, template.id, { picking = null }) { id -> templates.firstOrNull { it.id == id }?.let { template = it }; picking = null }
        "model" -> ChoiceDialog("大模型", models.map { it.id to it.name }, model?.id ?: "", { picking = null }) { id -> models.firstOrNull { it.id == id }?.let { model = it }; picking = null }
    }
}

@Composable
private fun PickRow(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("$value  ›", color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun ChoiceDialog(title: String, options: List<Pair<String, String>>, selected: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) { options.forEach { (id, name) -> Choice(name, null, id == selected, true) { onPick(id) } } }
    }, confirmButton = { TextButton(onDismiss) { Text("取消") } })
}

/**
 * 导入转写进度页：进度和预计时间、分步骤（转写 → 整理最后几句 → 生成总结）、已识别的说话人、最近几句定稿。
 * 只显示已经分好人的定稿，不显示会被撤回的中间结果，所以不会闪。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImportScreen(live: LiveState) {
    val context = LocalContext.current
    var confirmStop by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val finishing = live.phase == Phase.FINISHING
    BackHandler { leaving = true }
    val snap = live.snapshot
    val total = live.total ?: 0.0
    val progress by animateFloatAsState(if (finishing || total <= 0) 1f else (live.elapsed / total).toFloat().coerceIn(0f, 1f), label = "import")
    val speakers = snap?.speakers.orEmpty()
    fun name(id: String?) = speakers.firstOrNull { it.id == id }?.let { live.names[it.id]?.takeIf { n -> n.isNotBlank() } ?: live.matchedNames[it.id] ?: it.displayName() }
    val finals = snap?.lines.orEmpty().filter { !it.partial && !it.preliminary && !it.failed && it.text.isNotBlank() }
    val pending = snap?.pendingTargets

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding()) {
        TopAppBar(title = { Text(live.title.ifBlank { "导入的录音" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton({ leaving = true }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(if (finishing) "整理中" else "${(progress * 100).toInt()}%", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(10.dp))
                    Text("${MeetingReducer.clock(minOf(live.elapsed, total))} / ${MeetingReducer.clock(total)}", Modifier.padding(bottom = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Gap(10)
                LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)), drawStopIndicator = {})
                Gap(10)
                val left = ((total - live.elapsed) / 60).toInt().coerceAtLeast(0)
                Hint(when {
                    finishing -> "录音已转写完，正在等最后几句的结果"
                    left < 1 -> "预计还要不到 1 分钟 · 可以锁屏或切到后台"
                    else -> "预计还要约 $left 分钟 · 可以锁屏或切到后台"
                })
            }
            transcribingIssue(live)?.let { Card(padding = 12) { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.danger) } }

            Card {
                Step("转写录音", if (finishing) "已完成" else "按原速转写，已识别 ${speakers.count { it.enrolled }} 位说话人", if (finishing) StepState.DONE else StepState.ACTIVE)
                Step("整理最后几句", if (!finishing) null else if (pending != null && pending > 0) "还剩 $pending 段" else "马上就好", if (finishing) StepState.ACTIVE else StepState.WAITING, last = live.summaryPlan == null)
                live.summaryPlan?.let { Step("生成总结", "模板「$it」，保存后在详情页查看进度", StepState.WAITING, last = true) }
                if (finishing && live.canSkipWait) TextButton(MeetingController::skipWaiting, Modifier.padding(start = 26.dp)) { Text("不等了，先保存") }
            }

            if (speakers.any { it.enrolled }) {
                SectionTitle("说话人")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    speakers.filter { it.enrolled }.forEach { sp ->
                        Row(Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            SpeakerDot(sp.label); Spacer(Modifier.width(6.dp)); Text(name(sp.id) ?: "", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            SectionTitle(if (finals.isEmpty()) "转写内容" else "转写内容 · ${finals.size} 句")
            if (finals.isEmpty()) Hint(if (live.elapsed < 20) "每个人说满约 2 秒后，会按人出文字" else "还没有分好人的句子，转写完会补齐")
            finals.takeLast(4).forEach { l ->
                androidx.compose.runtime.key(l.key) {
                    var shown by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) { shown = true }
                    AnimatedVisibility(shown, enter = fadeIn()) {
                        val sp = speakers.firstOrNull { it.id == l.speakerId }
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(sp?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.outlineVariant))
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("${name(l.speakerId) ?: "未确认说话人"} · ${MeetingReducer.clock(l.start)}", style = MaterialTheme.typography.labelMedium, color = sp?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(l.text, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
            if (finals.size > 4) Hint("只显示最近 4 句，完成后在详情页查看全部")
            Gap(8)
        }
        if (!finishing) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ confirmStop = true }, Modifier.weight(1f).height(48.dp)) { Text("停止导入", color = Palette.danger) }
            Button({ (context as Activity).moveTaskToBack(true) }, Modifier.weight(1f).height(48.dp)) { Text("后台继续") }
        }
    }
    if (confirmStop) AlertDialog(onDismissRequest = { confirmStop = false }, title = { Text("停止导入？") },
        text = { Text("已转写的部分会保存，这场会标为「转写不完整」，之后可以在详情页重新转写。") },
        confirmButton = { TextButton({ confirmStop = false; MeetingService.stop(context) }) { Text("停止", color = Palette.danger) } },
        dismissButton = { TextButton({ confirmStop = false }) { Text("继续转写") } })
    if (leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text("正在导入转写") },
        text = { Text("可以退到后台继续，通知栏能看到进度。完成后点通知回来查看。") },
        confirmButton = { TextButton({ leaving = false; (context as Activity).moveTaskToBack(true) }) { Text("后台继续") } },
        dismissButton = { TextButton({ leaving = false }) { Text("留在这里") } })
}

fun transcribingIssue(live: LiveState): String? = when (live.transcribing) {
    Transcribing.CONNECTING, Transcribing.ON -> null
    Transcribing.PAUSED_NETWORK -> "网络不稳，转写已暂停，录音继续保存"
    Transcribing.SERVICE_DOWN -> "转写中断（网络或服务问题），录音继续保存；之后可以重新转写"
    Transcribing.AUTH_FAILED -> "API Key 无效，这场只录音；到设置里修改后可以重新转写"
    Transcribing.AUDIO_ONLY -> "没连上转写服务，这场只录音；之后可以重新转写"
}
