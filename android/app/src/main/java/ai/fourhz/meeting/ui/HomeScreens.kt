package ai.fourhz.meeting.ui

import androidx.compose.material3.SingleChoiceSegmentedButtonRow

import androidx.compose.material3.SegmentedButtonDefaults

import androidx.compose.material3.SegmentedButton

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.i18n.Speakers
import ai.fourhz.meeting.i18n.tr

import ai.fourhz.meeting.service.MeetingController

import ai.fourhz.meeting.data.Region

import ai.fourhz.meeting.R

import ai.fourhz.meeting.BuildConfig
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.StreamEndpoint
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import ai.fourhz.meeting.data.MeetingStatus
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.stream.MeetingReducer
import ai.fourhz.meeting.stream.StreamClient
import ai.fourhz.meeting.stream.StreamFailure
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

const val SOURCE_URL = "https://github.com/amphionspace/4hz-meeting"

@Composable
fun WelcomeScreen(onContinue: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Gap(16)
            Icon(Icons.Outlined.Forum, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.home_welcome_tagline), style = MaterialTheme.typography.titleMedium)
            HorizontalDivider()
            Text(stringResource(R.string.home_privacy_title), style = MaterialTheme.typography.titleSmall)
            PrivacyText()
            Gap(12)
        }
        Button(onContinue, Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.home_continue)) }
    }
}

@Composable
fun PrivacyText() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (line in listOf(R.string.home_privacy_audio, R.string.home_privacy_llm, R.string.home_privacy_local).plus(if (BuildConfig.DEVICES) listOf(R.string.home_privacy_pen) else emptyList()).map { stringResource(it) })
            Text("· $line", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 连接转写服务：先选地区（中国大陆 / 海外，各用各的 Key），或展开「自建服务」填地址；实际连一次收到 ready 才保存并切换过去。
 * 会议或导入进行中不能切换，避免同一场会话中途换服务。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(settings: Settings, canSkip: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    var region by remember { mutableStateOf(settings.region) }
    var url by remember { mutableStateOf(settings.customUrl) }
    var key by remember { mutableStateOf(settings.apiKey) }
    var manual by remember { mutableStateOf(settings.configured(Region.GLOBAL) && settings.globalSession() == null) }
    var show by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val busy = MeetingController.busy
    val scope = rememberCoroutineScope()
    fun pick(r: Region) { region = r; show = false; key = settings.keyOf(r); if (r == Region.CUSTOM) url = settings.customUrl; error = null }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(R.string.connect_title)) }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.action_back)) } })
        Column(Modifier.navigationBarsPadding().imePadding().padding(horizontal = 20.dp)
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (settings.hasGlobal && region != Region.CUSTOM) {
                Text(stringResource(R.string.connect_region), style = MaterialTheme.typography.titleSmall)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(Region.CN, Region.GLOBAL).forEachIndexed { i, r ->
                        SegmentedButton(region == r, { pick(r) }, SegmentedButtonDefaults.itemShape(i, 2), enabled = !testing && !busy) {
                            Text(stringResource(regionName(r)), maxLines = 1)
                        }
                    }
                }
            }
            val saved = settings.configured(region) && (region != Region.CUSTOM || url.trim() == settings.customUrl)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(if (region == Region.CUSTOM) R.string.connect_custom else regionService(region)), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(when {
                        saved && region == settings.region -> R.string.connect_in_use
                        saved -> R.string.connect_saved_not_used
                        else -> R.string.connect_not_set
                    }), style = MaterialTheme.typography.bodySmall, color = if (saved) Palette.ok else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ pick(if (region == Region.CUSTOM) (if (settings.region == Region.CUSTOM) Region.CN else settings.region) else Region.CUSTOM) }, enabled = !testing && !busy) {
                    Text(stringResource(if (region == Region.CUSTOM) R.string.connect_use_official else R.string.connect_use_custom))
                }
            }
            if (region == Region.GLOBAL && !manual) {
                GlobalAccount(settings, busy, testing, { testing = it }, onDone) {
                    key = if (settings.globalManaged) "" else settings.keyOf(Region.GLOBAL)
                    show = false
                    manual = true
                }
                if (canSkip && (settings.region != Region.GLOBAL || !settings.configured)) {
                    TextButton(onDone, Modifier.align(Alignment.CenterHorizontally), enabled = !testing) { Text(stringResource(R.string.action_skip)) }
                }
                return@Column
            }
            if (region == Region.GLOBAL) {
                TextButton({ manual = false; error = null; show = false }, enabled = !testing) { Text(stringResource(R.string.account_use)) }
            }
            if (region == Region.CUSTOM) {
                OutlinedTextField(url, {
                    if (it != url) key = ""
                    url = it
                    error = null
                }, Modifier.fillMaxWidth(), enabled = !testing, label = { Text(stringResource(R.string.connect_address)) }, singleLine = true,
                    placeholder = { Text("wss://…") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            }
            Text(stringResource(if (region == Region.CUSTOM) R.string.connect_key_hint_custom else R.string.connect_key_hint, stringResource(regionName(region))),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(key, { key = it; error = null }, Modifier.fillMaxWidth(), enabled = !testing,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                label = { Text("API Key") }, singleLine = true,
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton({ show = !show }) { Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, stringResource(if (show) R.string.action_hide else R.string.action_show)) } })
            val context = LocalContext.current
            if (region != Region.CUSTOM) TextButton({ context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(keyHelpUrl(context)))) }) { Text(stringResource(R.string.connect_get_key)) }
            if (busy) Text(stringResource(R.string.connect_busy), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp)); Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            } }
            val target = if (region == Region.CUSTOM) url.trim() else settings.urlOf(region)
            val errInvalid = stringResource(R.string.connect_error_address)
            val errSave = stringResource(R.string.connect_error_save)
            val errKey = stringResource(R.string.connect_error_key)
            val errReach = stringResource(R.string.connect_error_unreachable)
            Button(enabled = !testing && !busy && target.isNotBlank() && key.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
                if (region == Region.CUSTOM && !StreamEndpoint.allowed(target)) {
                    error = errInvalid
                    return@Button
                }
                testing = true; error = null
                scope.launch {
                    val result = testConnection(target, key.trim())
                    testing = false
                    if (result == null) {
                        runCatching { settings.saveConnection(region, target, key) }
                            .onSuccess { onDone() }
                            .onFailure { error = errSave }
                    }
                    else error = if (result == StreamFailure.UNAUTHORIZED) errKey else errReach
                }
            }) { Text(stringResource(if (testing) R.string.connect_testing else R.string.connect_save)) }
            if (canSkip) TextButton(onDone, Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(R.string.action_skip)) }
        }
    }
}

fun regionName(r: Region) = when (r) { Region.CN -> R.string.region_cn; Region.GLOBAL -> R.string.region_global; Region.CUSTOM -> R.string.region_custom }
private fun regionService(r: Region) = if (r == Region.GLOBAL) R.string.connect_service_global else R.string.connect_service_cn

/** 获取 Key 的说明：按界面语言打开开源说明的对应章节。 */
fun keyHelpUrl(context: android.content.Context) =
    if (context.resources.configuration.locales[0].language == "zh") "$SOURCE_URL/blob/main/README.zh-CN.md#获取-api-key"
    else "$SOURCE_URL#getting-an-api-key"

/** 连一次服务：收到 ready 即成功并立刻断开（不推音频）。返回失败原因，成功为 null；15 秒没结果算连不上。 */
suspend fun testConnection(url: String, key: String): StreamFailure? = withContext(Dispatchers.IO) {
    val outcome = withTimeoutOrNull(15_000) {
        suspendCancellableCoroutine<Result<Unit>> { cont ->
            var client: StreamClient? = null
            val completed = java.util.concurrent.atomic.AtomicBoolean()
            fun finish(value: Result<Unit>) {
                if (completed.compareAndSet(false, true)) cont.resume(value)
            }
            client = StreamClient(url, key,
                onEvent = { if (org.json.JSONObject(it).optString("type") == "ready") { finish(Result.success(Unit)); client?.cancel() } },
                onFailure = { finish(Result.failure(FailureException(it))); client?.cancel() },
                onClosed = { finish(Result.failure(FailureException(StreamFailure.UNREACHABLE))) })
            cont.invokeOnCancellation { client?.cancel() }
            try { client!!.connect() } catch (e: IllegalArgumentException) { finish(Result.failure(FailureException(StreamFailure.UNREACHABLE))) }
        }
    }
    when {
        outcome == null -> StreamFailure.UNREACHABLE
        outcome.isSuccess -> null
        else -> (outcome.exceptionOrNull() as FailureException).failure
    }
}

private class FailureException(val failure: StreamFailure) : Exception()

fun statusLabel(m: Meeting): String? = when (m.status) {
    MeetingStatus.COMPLETE -> null
    MeetingStatus.INCOMPLETE -> tr(R.string.home_status_incomplete)
    MeetingStatus.AUDIO_ONLY -> tr(R.string.home_status_audio_only)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MeetingListScreen(app: MeetingApp, refresh: Int, modifier: Modifier, error: String?, onDismissError: () -> Unit,
                      history: LazyListState,
                      onStart: () -> Unit, onImport: () -> Unit, onOpen: (String) -> Unit, onSettings: () -> Unit, onConnect: () -> Unit = onSettings,
                      onSearch: () -> Unit = {}) {
    var version by remember { mutableStateOf(0) }
    val jobs by ai.fourhz.meeting.summary.SummaryJobs.jobs.collectAsStateWithLifecycle()
    // 总结跑完后刷新预览
    val finished = jobs.count { it.value.running }
    var meetings by remember { mutableStateOf<List<Pair<Meeting, List<ai.fourhz.meeting.summary.MeetingSummary>>>?>(null) }
    // 读取失败时列表显示错误态和「重试」，不再一直转圈
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(refresh, version, finished) {
        loadFailed = false
        runCatching { withContext(Dispatchers.IO) { app.store.list().map { it to app.store.summaries(it.id) } } }
            .onSuccess { meetings = it }
            .onFailure { if (meetings == null) loadFailed = true }
    }
    var renaming by remember { mutableStateOf<Meeting?>(null) }
    var deleting by remember { mutableStateOf<Meeting?>(null) }
    var recovered by remember { mutableStateOf(app.recovered) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    /** 改名 / 删除失败：常驻提示，带「重试」。 */
    var opError by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    fun runIo(failure: String, block: () -> Boolean) {
        opError = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching(block).getOrDefault(false) }
            if (ok) version++ else opError = failure to { runIo(failure, block) }
        }
    }
    // 有新版本：首页顶部提示一次（每 6 小时最多查一次，点开看过的版本不再提示）
    var update by remember { mutableStateOf<ai.fourhz.meeting.data.Release?>(null) }
    LaunchedEffect(Unit) {
        val s = app.settings
        if (System.currentTimeMillis() - s.updateCheckedAt < 6 * 3600_000L) return@LaunchedEffect
        val r = runCatching { ai.fourhz.meeting.data.Updates.latest() }.getOrNull() ?: return@LaunchedEffect
        s.updateCheckedAt = System.currentTimeMillis()
        if (ai.fourhz.meeting.data.Updates.isNewer(r.version) && s.updateSeen != r.version) update = r
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(title = { Text(stringResource(R.string.home_title), fontWeight = FontWeight.SemiBold) }, actions = {
            // 有文字的会议才能搜；没有时不放入口
            if (meetings.orEmpty().any { it.first.lines.isNotEmpty() }) IconButton(onSearch) { Icon(Icons.Outlined.Search, stringResource(R.string.home_search_cd)) }
            if (app.settings.supportsVoices && app.settings.configured) VoicePicker(app.settings)
            TextButton(onImport) {
                Icon(Icons.Outlined.UploadFile, null, Modifier.size(20.dp))
                Spacer(Modifier.size(4.dp))
                Text(stringResource(R.string.home_import))
            }
        }, colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        if (!app.settings.configured) Banner(stringResource(R.string.home_not_connected), stringResource(R.string.home_connect), onConnect, tone = Tone.BRAND)
        error?.let { Banner(it, stringResource(R.string.home_got_it), onDismissError, tone = Tone.ERROR) }
        opError?.let { (text, retry) -> Banner(text, stringResource(R.string.home_retry), retry, tone = Tone.ERROR) }
        update?.let { r -> Banner(stringResource(R.string.home_update, r.version), stringResource(R.string.home_view), {
            app.settings.updateSeen = r.version; update = null
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.pageUrl)))
        }, icon = Icons.Outlined.NewReleases) }
        if (recovered > 0) Banner(pluralStringResource(R.plurals.home_recovered, recovered, recovered), stringResource(R.string.home_got_it), { recovered = 0; app.recovered = 0 })
        if (BuildConfig.DEVICES) ai.fourhz.meeting.ui.device.PenSyncBanners(app)
        Box(Modifier.weight(1f)) {
            if (loadFailed) EmptyState(Icons.Outlined.WarningAmber, stringResource(R.string.home_load_failed_title), stringResource(R.string.home_load_failed_detail), tone = Tone.ERROR) {
                Button({ loadFailed = false; version++ }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.home_retry)) }
            }
            else if (meetings == null) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (meetings.isNullOrEmpty()) EmptyState(Icons.Outlined.Forum, stringResource(R.string.home_empty_title), stringResource(R.string.home_empty_detail)) {
                // 底栏已有「开始会议」主按钮，这里用次按钮，一屏只留一个主按钮
                androidx.compose.material3.FilledTonalButton(onStart, Modifier.heightIn(min = 48.dp)) { Icon(Icons.Outlined.Mic, null, Modifier.size(20.dp)); Spacer(Modifier.size(6.dp)); Text(stringResource(R.string.home_start_meeting)) }
                Gap(8)
                TextButton(onImport, Modifier.heightIn(min = 48.dp)) { Icon(Icons.Outlined.UploadFile, null, Modifier.size(20.dp)); Spacer(Modifier.size(6.dp)); Text(stringResource(R.string.home_import_recording)) }
            } else LazyColumn(state = history, modifier = Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                var lastDay = ""
                for ((m, summaries) in meetings.orEmpty()) {
                    val day = dayLabel(m.createdAt)
                    if (day != lastDay) { lastDay = day; item(key = "d$day") { Text(day, Modifier.padding(top = 12.dp, start = 4.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                    item(key = m.id) {
                        val preview = summaries.firstOrNull()?.let { plainPreview(it.text) }
                        MeetingCard(m, preview, summaries.size, jobs[m.id], Modifier.animateItem(), onOpen = { onOpen(m.id) },
                            onRename = { renaming = m }, onExport = { shareTranscript(context, m) }, onDelete = { deleting = m })
                    }
                }
            }
        }
        MeetingBar(false, onStart, onSettings, if (BuildConfig.DEVICES) ai.fourhz.meeting.ui.device.recordingSource(app) else null)
    }

    renaming?.let { m -> RenameDialog(m.title, onDismiss = { renaming = null }) { title ->
        renaming = null
        runIo(context.getString(R.string.home_rename_failed, m.title)) { app.store.save(m.copy(title = title)); true }
    } }
    deleting?.let { m ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.home_delete_meeting_title)) }, text = { Text(stringResource(R.string.home_delete_meeting_text, m.title)) },
            confirmButton = { TextButton({
                deleting = null
                runIo(context.getString(R.string.home_delete_failed, m.title)) { app.store.delete(m.id) }
            }) { Text(stringResource(R.string.home_delete_meeting), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.home_cancel)) } })
    }
}

/** 会议卡片：标题和时间、时长人数、总结或发言的预览、状态标签；点开详情，右侧「⋯」是更多操作。 */
@Composable
internal fun MeetingBar(myPage: Boolean, onStart: () -> Unit, onSwitch: () -> Unit, source: String? = null) {
    // 写明这次「开始会议」用什么录：背贴连着用背贴，否则用手机。
    if (source != null) Text(source, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(top = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun Tab(label: String, icon: ImageVector, selected: Boolean) {
            val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Column(Modifier.weight(1f).selectable(selected, role = Role.Tab) { if (!selected) onSwitch() }
                .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, null, tint = tint)
                Text(label, color = tint, style = MaterialTheme.typography.labelMedium)
            }
        }
        Tab(stringResource(R.string.home_tab_meetings), Icons.Outlined.FolderOpen, !myPage)
        Button(onStart, Modifier.heightIn(min = 50.dp).widthIn(max = 180.dp)) {
            Icon(Icons.Outlined.Mic, null, Modifier.size(22.dp))
            Spacer(Modifier.size(6.dp))
            Text(stringResource(R.string.home_start_meeting), style = MaterialTheme.typography.titleSmall)
        }
        Tab(stringResource(R.string.home_tab_me), Icons.Outlined.Person, myPage)
    }
}

@Composable
private fun MeetingCard(m: Meeting, preview: String?, summaries: Int, job: ai.fourhz.meeting.summary.SummaryJob?, modifier: Modifier, onOpen: () -> Unit,
                        onRename: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit) {
    val text = preview ?: m.lines.firstOrNull { it.text.isNotBlank() }?.let { stringResource(R.string.home_line_preview, Speakers.display(m.speakerName(it.speakerId)), it.text) }
    Column(modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surface).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
        .clickable(onClick = onOpen).padding(start = 16.dp, top = 12.dp, bottom = 14.dp, end = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(m.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Box {
                var menu by remember { mutableStateOf(false) }
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.home_more_actions), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                MeetingMenu(menu, { menu = false }, onRename = onRename, onExport = onExport, onDelete = onDelete)
            }
        }
        Column(Modifier.padding(end = 12.dp)) {
            val names = m.speakers.map { it.name }.filterNot { Speakers.isDefault(it) }.take(3)
            val time = timeOfDay(m.createdAt)
            Text(listOfNotNull(time, durationLabel(m.durationSeconds), pluralStringResource(R.plurals.home_people, m.speakers.size, m.speakers.size).takeIf { m.speakers.isNotEmpty() }, names.joinToString(Lang.pick("、", ", ")).ifEmpty { null }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            text?.let { Gap(8); Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            val tags = buildList<@Composable () -> Unit> {
                if (job?.running == true) add { StatusTag(stringResource(R.string.home_summary_running), Tone.BRAND, busy = true) }
                else if (job?.error != null) add { StatusTag(stringResource(R.string.home_summary_failed), Tone.ERROR) }
                else if (summaries > 0) add { StatusTag(if (summaries > 1) pluralStringResource(R.plurals.summary_count, summaries, summaries) else stringResource(R.string.home_summarized), Tone.OK) }
                statusLabel(m)?.let { add { StatusTag(it, Tone.WARN) } }
                if (m.imported) add { StatusTag(stringResource(R.string.home_tag_imported)) }
            }
            if (tags.isNotEmpty()) { Gap(10); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { tags.forEach { it() } } }
        }
    }
}


/** 会议的「更多」菜单：列表卡片和详情页顶栏共用，统一为下拉菜单。 */
@Composable
fun MeetingMenu(expanded: Boolean, onDismiss: () -> Unit, onRename: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit, extra: @Composable (() -> Unit)? = null) {
    DropdownMenu(expanded, onDismiss) {
        extra?.invoke()
        DropdownMenuItem(text = { Text(stringResource(R.string.home_rename)) }, onClick = { onDismiss(); onRename() })
        DropdownMenuItem(text = { Text(stringResource(R.string.home_export_text)) }, onClick = { onDismiss(); onExport() })
        DropdownMenuItem(text = { Text(stringResource(R.string.home_delete), color = MaterialTheme.colorScheme.error) }, onClick = { onDismiss(); onDelete() })
    }
}

/** 空状态 / 失败态：图标 + 一句事实 + 说明 + 下一步。 */
@Composable
fun EmptyState(icon: ImageVector, title: String, detail: String?, tone: Tone = Tone.BRAND, actions: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(if (tone == Tone.ERROR) Palette.dangerSoft else Palette.brandSoft), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(30.dp), tint = if (tone == Tone.ERROR) Palette.danger else Palette.brand)
        }
        Gap(16)
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        detail?.let { Gap(8); Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        Gap(20)
        actions()
    }
}

@Composable
fun RenameDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.home_rename)) },
        text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text(stringResource(R.string.home_save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.home_cancel)) } })
}

fun shareTranscript(context: android.content.Context, m: Meeting) {
    val body = buildString {
        appendLine(m.title); appendLine()
        for (l in m.lines) appendLine(context.getString(R.string.home_export_line, Speakers.display(m.speakerName(l.speakerId)), MeetingReducer.clock(l.start), l.text))
    }
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, m.title).putExtra(Intent.EXTRA_TEXT, body), context.getString(R.string.home_export_text)))
}

