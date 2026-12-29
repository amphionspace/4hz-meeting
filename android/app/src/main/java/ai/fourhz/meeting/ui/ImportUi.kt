package ai.fourhz.meeting.ui

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import ai.fourhz.meeting.i18n.tr
import ai.fourhz.meeting.i18n.Speakers
import ai.fourhz.meeting.R
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.service.LiveState
import ai.fourhz.meeting.service.MeetingController
import ai.fourhz.meeting.service.MeetingService
import ai.fourhz.meeting.service.Phase
import ai.fourhz.meeting.service.label
import ai.fourhz.meeting.stream.ImportStage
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
import androidx.compose.ui.text.style.TextAlign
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
    /** 读不到时长（文件头缺信息等）：不再一直写「正在读取」，仍可导入。 */
    var durationUnknown by remember { mutableStateOf(false) }
    var summarize by remember { mutableStateOf(models.isNotEmpty() && (s.summaryAuto || retranscribe.not())) }
    var template by remember { mutableStateOf(templates.firstOrNull { it.id == s.summaryTemplateId } ?: templates.first()) }
    var model by remember { mutableStateOf(models.firstOrNull { it.id == s.summaryModelId } ?: models.firstOrNull()) }
    var picking by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(uri) {
        seconds = withContext(Dispatchers.IO) {
            try { MediaMetadataRetriever().run { setDataSource(context, uri); val ms = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull(); release(); ms?.div(1000.0) } } catch (e: Exception) { null }
        }
        durationUnknown = seconds == null
    }
    val fileTask = s.realtime
    val tooLong = fileTask && (seconds ?: 0.0) > 10800
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(if (retranscribe) R.string.import_retranscribe else R.string.import_title), style = MaterialTheme.typography.titleLarge)
            if (s.supportsVoices && s.configured) VoicePicker(s)
            Row(Modifier.fillMaxWidth().clip(ControlShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(ControlShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.AudioFile, null, tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(fileName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    Hint(when {
                        seconds != null && fileTask -> stringResource(R.string.file_duration, MeetingReducer.clock(seconds!!))
                        seconds != null -> stringResource(R.string.import_duration, MeetingReducer.clock(seconds!!), durationLabel(seconds!!))
                        durationUnknown -> stringResource(R.string.import_duration_unknown)
                        else -> stringResource(R.string.import_reading_duration)
                    })
                }
            }
            OutlinedTextField(title, { title = it.take(60) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.import_meeting_name)) }, singleLine = true)
            if (tooLong) Text(stringResource(R.string.import_too_long), color = MaterialTheme.colorScheme.error)
            else Hint(stringResource(if (fileTask) R.string.file_hint else R.string.import_realtime_hint))

            Card(padding = 14) {
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.import_summarize))
                        Hint(stringResource(if (models.isEmpty()) R.string.import_no_model else R.string.import_model_hint))
                    }
                    Switch(summarize, { summarize = it }, enabled = models.isNotEmpty())
                }
                if (models.isEmpty()) TextButton({ onDismiss(); onOpenSettings() }, Modifier.padding(top = 4.dp)) { Text(stringResource(R.string.import_add_model)) }
                if (summarize && model != null) {
                    Gap(8)
                    PickRow(stringResource(R.string.import_template), template.name) { picking = "template" }
                    PickRow(stringResource(R.string.import_model), model!!.name) { picking = "model" }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onDismiss, Modifier.weight(1f).height(48.dp)) { Text(stringResource(R.string.app_cancel)) }
                Button({
                    onDismiss()
                    MeetingService.startImport(context, uri, title.trim().ifEmpty { fileName }, if (summarize && model != null) "${template.id}|${model!!.id}" else "off")
                }, Modifier.weight(1f).height(48.dp), enabled = !tooLong) { Text(stringResource(R.string.import_start)) }
            }
        }
    }
    when (picking) {
        "template" -> ChoiceDialog(stringResource(R.string.import_summary_template), templates.map { it.id to it.name }, template.id, { picking = null }) { id -> templates.firstOrNull { it.id == id }?.let { template = it }; picking = null }
        "model" -> ChoiceDialog(stringResource(R.string.import_model), models.map { it.id to it.name }, model?.id ?: "", { picking = null }) { id -> models.firstOrNull { it.id == id }?.let { model = it }; picking = null }
    }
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
    val stage = live.importStage
    val finishing = live.phase == Phase.FINISHING
    BackHandler { leaving = true }
    val snap = live.snapshot
    val total = live.total ?: 0.0
    val progress by animateFloatAsState(if (finishing || total <= 0) 1f else (live.elapsed / total).toFloat().coerceIn(0f, 1f), label = "import")
    val speakers = snap?.speakers.orEmpty()
    // 存的默认名是「说话人N」标记，显示时按当前语言换掉
    fun name(id: String?) = speakers.firstOrNull { it.id == id }?.let { Speakers.display(live.names[it.id]?.takeIf { n -> n.isNotBlank() } ?: live.matchedNames[it.id] ?: it.displayName(), it.label) }
    val finals = snap?.lines.orEmpty().filter { !it.partial && !it.preliminary && !it.failed && it.text.isNotBlank() }
    val pending = snap?.pendingTargets

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding()) {
        TopAppBar(title = { Text(live.title.ifBlank { stringResource(R.string.import_default_title) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton({ leaving = true }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.action_back)) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (stage != null) {
                Card {
                    Text(stringResource(stage.label), style = MaterialTheme.typography.headlineSmall)
                    Gap(10)
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(PillShape))
                    Gap(10)
                    Hint(stringResource(R.string.file_hint))
                }
                Card {
                    val sent = stage == ImportStage.PROCESSING || stage == ImportStage.CANCELLING
                    Step(stringResource(R.string.file_upload), if (total > 0) stringResource(R.string.file_duration, MeetingReducer.clock(total)) else null,
                        if (sent) StepState.DONE else StepState.ACTIVE)
                    Step(stringResource(R.string.import_step_transcribe), null,
                        if (sent) StepState.ACTIVE else StepState.WAITING, last = live.summaryPlan == null)
                    live.summaryPlan?.let { Step(stringResource(R.string.live_step_summary), stringResource(R.string.import_summary_detail, it), StepState.WAITING, last = true) }
                }
            } else {
                Card {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(if (finishing) stringResource(R.string.import_finishing) else "${(progress * 100).toInt()}%", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(10.dp))
                        Text("${MeetingReducer.clock(minOf(live.elapsed, total))} / ${MeetingReducer.clock(total)}", Modifier.padding(bottom = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Gap(10)
                    LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth().height(6.dp).clip(PillShape), drawStopIndicator = {})
                    Gap(10)
                    val left = ((total - live.elapsed) / 60).toInt().coerceAtLeast(0)
                    Hint(when {
                        finishing -> stringResource(R.string.import_finishing_hint)
                        left < 1 -> stringResource(R.string.import_less_than_minute)
                        else -> stringResource(R.string.import_minutes_left, left)
                    })
                }
                transcribingIssue(live)?.let { Banner(it, tone = transcribingTone(live), inset = 0) }

                Card {
                    val identified = speakers.count { it.enrolled }
                    Step(stringResource(R.string.import_step_transcribe), if (finishing) stringResource(R.string.import_step_done) else pluralStringResource(R.plurals.import_step_progress, identified, identified), if (finishing) StepState.DONE else StepState.ACTIVE)
                    Step(stringResource(R.string.live_step_finalize), if (!finishing) null else if (pending != null && pending > 0) stringResource(R.string.live_segments_left, pending) else stringResource(R.string.live_almost_done), if (finishing) StepState.ACTIVE else StepState.WAITING, last = live.summaryPlan == null)
                    live.summaryPlan?.let { Step(stringResource(R.string.live_step_summary), stringResource(R.string.import_summary_detail, it), StepState.WAITING, last = true) }
                    if (finishing && live.canSkipWait) TextButton(MeetingController::skipWaiting, Modifier.padding(start = 26.dp)) { Text(stringResource(R.string.live_skip_wait)) }
                }

                if (speakers.any { it.enrolled }) {
                    SectionTitle(stringResource(R.string.import_speakers))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        speakers.filter { it.enrolled }.forEach { sp ->
                            Row(Modifier.clip(PillShape).background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                SpeakerDot(sp.label); Spacer(Modifier.width(6.dp)); Text(name(sp.id) ?: "", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }

                SectionTitle(if (finals.isEmpty()) stringResource(R.string.import_transcript) else pluralStringResource(R.plurals.import_transcript_count, finals.size, finals.size))
                if (finals.isEmpty()) Hint(stringResource(if (live.elapsed < 20) R.string.import_ready_hint else R.string.import_no_assigned))
                finals.takeLast(4).forEach { l ->
                    androidx.compose.runtime.key(l.key) {
                        var shown by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { shown = true }
                        AnimatedVisibility(shown, enter = fadeIn()) {
                            val sp = speakers.firstOrNull { it.id == l.speakerId }
                            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                Box(Modifier.width(3.dp).fillMaxHeight().clip(PillShape).background(sp?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.outlineVariant))
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text("${name(l.speakerId) ?: stringResource(R.string.speaker_unassigned)} · ${MeetingReducer.clock(l.start)}", style = MaterialTheme.typography.labelMedium, color = sp?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(l.text, style = MaterialTheme.typography.bodyLarge)
                                }
                            }
                        }
                    }
                }
                if (finals.size > 4) Hint(stringResource(R.string.import_recent_only))
            }
            Gap(8)
        }
        if (!finishing) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ confirmStop = true }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = stage != ImportStage.CANCELLING) { Text(stringResource(R.string.import_stop), color = Palette.danger) }
            Button({ (context as Activity).moveTaskToBack(true) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.live_continue_background), textAlign = TextAlign.Center) }
        }
    }
    if (confirmStop) AlertDialog(onDismissRequest = { confirmStop = false }, title = { Text(stringResource(R.string.import_stop_title)) },
        text = { Text(stringResource(if (stage != null) R.string.file_stop else R.string.import_stop_text)) },
        confirmButton = { TextButton({ confirmStop = false; MeetingService.stop(context) }) { Text(stringResource(R.string.live_stop), color = Palette.danger) } },
        dismissButton = { TextButton({ confirmStop = false }) { Text(stringResource(R.string.live_keep_transcribing)) } })
    if (leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text(stringResource(R.string.live_importing)) },
        text = { Text(stringResource(R.string.import_leave_text)) },
        confirmButton = { TextButton({ leaving = false; (context as Activity).moveTaskToBack(true) }) { Text(stringResource(R.string.live_continue_background), textAlign = TextAlign.Center) } },
        dismissButton = { TextButton({ leaving = false }) { Text(stringResource(R.string.import_stay)) } })
}

fun transcribingIssue(live: LiveState): String? = when (live.transcribing) {
    Transcribing.CONNECTING, Transcribing.ON -> null
    Transcribing.RECONNECTING -> tr(R.string.import_reconnecting)
    Transcribing.PAUSED_NETWORK -> tr(R.string.import_paused_network)
    Transcribing.SERVICE_DOWN -> tr(R.string.import_service_down)
    Transcribing.AUTH_FAILED -> tr(R.string.import_auth_failed)
    Transcribing.AUDIO_ONLY -> tr(R.string.import_audio_only)
}
