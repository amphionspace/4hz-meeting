package ai.fourhz.meeting.ui

import androidx.compose.ui.res.stringResource
import ai.fourhz.meeting.i18n.tr
import ai.fourhz.meeting.R
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.service.LiveState
import ai.fourhz.meeting.service.label
import ai.fourhz.meeting.service.MeetingService
import ai.fourhz.meeting.service.Phase
import ai.fourhz.meeting.service.Transcribing
import ai.fourhz.meeting.stream.MeetingReducer
import android.app.Activity
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 导入前确认：文件、时长、会议名，以及转写完要不要直接生成总结（默认跟设置里的「会后自动总结」）。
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
    val tooLong = (seconds ?: 0.0) > 10800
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
                    Hint(seconds?.let { stringResource(R.string.import_duration, MeetingReducer.clock(it)) } ?: stringResource(if (durationUnknown) R.string.import_duration_unknown else R.string.import_reading_duration))
                }
            }
            OutlinedTextField(title, { title = it.take(60) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.import_meeting_name)) }, singleLine = true)
            if (tooLong) Text(stringResource(R.string.import_too_long), color = MaterialTheme.colorScheme.error)
            else Hint(stringResource(R.string.import_file_hint))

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



@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(live: LiveState) {
    val context = LocalContext.current
    var confirmStop by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val finishing = live.phase == Phase.FINISHING
    BackHandler { leaving = true }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding()) {
        TopAppBar(title = { Text(live.title.ifBlank { stringResource(R.string.import_default_title) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton({ leaving = true }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.action_back)) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card {
                Text(stringResource(live.importStage.label()), style = MaterialTheme.typography.titleLarge)
                Gap(12)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Gap(12)
                live.total?.let { Hint(stringResource(R.string.import_duration, MeetingReducer.clock(it))) }
                live.summaryPlan?.let { Hint(stringResource(R.string.import_summary_detail, it)) }
            }
        }
        if (!finishing) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ confirmStop = true }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = live.importStage != ai.fourhz.meeting.stream.ImportStage.CANCELLING) { Text(stringResource(R.string.import_stop), color = Palette.danger) }
            Button({ (context as Activity).moveTaskToBack(true) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.live_continue_background), textAlign = TextAlign.Center) }
        }
    }
    if (confirmStop) AlertDialog(onDismissRequest = { confirmStop = false }, title = { Text(stringResource(R.string.import_stop_title)) },
        text = { Text(stringResource(R.string.import_stop_text)) },
        confirmButton = { TextButton({ confirmStop = false; MeetingService.stop(context) }) { Text(stringResource(R.string.live_stop), color = Palette.danger) } },
        dismissButton = { TextButton({ confirmStop = false }) { Text(stringResource(R.string.live_keep_transcribing)) } })
    if (leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text(stringResource(R.string.live_importing)) },
        text = { Text(stringResource(R.string.import_leave_text)) },
        confirmButton = { TextButton({ leaving = false; (context as Activity).moveTaskToBack(true) }) { Text(stringResource(R.string.live_continue_background)) } },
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
