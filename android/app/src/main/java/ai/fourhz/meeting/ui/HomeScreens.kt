package ai.fourhz.meeting.ui

import ai.fourhz.meeting.BuildConfig
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.data.Meeting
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
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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

const val SOURCE_URL = "https://github.com/walt7870/4hz-meeting"

@Composable
fun WelcomeScreen(onContinue: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.height(32.dp))
        Text("4Hz 会议", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text("自动分辨谁在说话，按人出文字。", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(8.dp))
        PrivacyText()
        Spacer(Modifier.weight(1f))
        Button(onContinue, Modifier.fillMaxWidth().height(52.dp)) { Text("继续") }
    }
}

@Composable
fun PrivacyText() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (line in listOf("会议音频会发送到你配置的转写服务", "开会时会把记住的人的声音发给转写服务，用来认人", "开启「自动认名字」或生成会议总结时，转写文字会发给你选的大模型", "录音、文字、总结、记住的人只保存在这台手机上"))
            Text("· $line", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 连接转写服务：填地址和 Key，实际连一次收到 ready 才保存。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(settings: Settings, canSkip: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    var url by remember { mutableStateOf(settings.streamUrl) }
    var key by remember { mutableStateOf(settings.apiKey) }
    var show by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("连接转写服务") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } })
        Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            OutlinedTextField(url, { url = it; error = null }, Modifier.fillMaxWidth(), label = { Text("服务地址") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(key, { key = it; error = null }, Modifier.fillMaxWidth(), label = { Text("API Key") }, singleLine = true,
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton({ show = !show }) { Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (show) "隐藏" else "显示") } })
            val context = LocalContext.current
            TextButton({ context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$SOURCE_URL#获取-api-key"))) }) { Text("没有 Key？查看获取方式") }
            error?.let { Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp)); Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            } }
            Button(enabled = !testing && url.isNotBlank() && key.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
                testing = true; error = null
                scope.launch {
                    val result = testConnection(url.trim(), key.trim())
                    testing = false
                    if (result == null) { settings.streamUrl = url; settings.apiKey = key; onDone() }
                    else error = when (result) {
                        StreamFailure.UNAUTHORIZED -> "Key 无效，请检查后重试"
                        else -> "连不上服务：检查地址是否正确、网络是否可用"
                    }
                }
            }) { Text(if (testing) "正在测试…" else "测试并保存") }
            if (canSkip) TextButton(onDone, Modifier.align(Alignment.CenterHorizontally)) { Text("先跳过") }
        }
    }
}

/** 连一次服务：收到 ready 即成功并立刻断开（不推音频）。返回失败原因，成功为 null；15 秒没结果算连不上。 */
suspend fun testConnection(url: String, key: String): StreamFailure? = withContext(Dispatchers.IO) {
    val outcome = withTimeoutOrNull(15_000) {
        suspendCancellableCoroutine<Result<Unit>> { cont ->
            var client: StreamClient? = null
            fun finish(value: Result<Unit>) { if (cont.isActive) cont.resume(value) }
            client = StreamClient(url, key,
                onEvent = { if (it.contains("\"ready\"")) { finish(Result.success(Unit)); client?.cancel() } },
                onFailure = { finish(Result.failure(FailureException(it))) },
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
    MeetingStatus.INCOMPLETE -> "转写不完整"
    MeetingStatus.AUDIO_ONLY -> "仅录音"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MeetingListScreen(app: MeetingApp, refresh: Int, modifier: Modifier, error: String?, onDismissError: () -> Unit,
                      onStart: () -> Unit, onImport: () -> Unit, onOpen: (String) -> Unit) {
    var version by remember { mutableStateOf(0) }
    val jobs by ai.fourhz.meeting.summary.SummaryJobs.jobs.collectAsStateWithLifecycle()
    // 总结跑完后刷新预览
    val finished = jobs.count { it.value.running }
    val meetings = remember(refresh, version, finished) { app.store.list() }
    val previews = remember(meetings) { meetings.associate { m -> m.id to (app.store.summaries(m.id).firstOrNull()?.let { plainPreview(it.text) } to (app.store.summaries(m.id).size)) } }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<Meeting?>(null) }
    var renaming by remember { mutableStateOf<Meeting?>(null) }
    var deleting by remember { mutableStateOf<Meeting?>(null) }
    var recovered by remember { mutableStateOf(app.recovered) }
    val context = LocalContext.current
    val shown = if (query.isBlank()) meetings else meetings.filter { m -> m.title.contains(query, true) || m.speakers.any { it.name.contains(query, true) } || m.lines.any { it.text.contains(query, true) } }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(title = {
            if (searching) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("搜标题、人名、发言内容") }, singleLine = true)
            else Text("会议")
        }, actions = {
            IconButton({ searching = !searching; if (!searching) query = "" }) { Icon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search, if (searching) "关闭搜索" else "搜索") }
        }, colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        error?.let { Banner(it, "知道了", onDismissError) }
        if (recovered > 0) Banner("上次会议意外中断，已保留录音（$recovered 场）", "知道了", { recovered = 0; app.recovered = 0 })
        Box(Modifier.weight(1f)) {
            if (meetings.isEmpty()) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Forum, null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Gap(16)
                Text("还没有会议", style = MaterialTheme.typography.titleMedium)
                Gap(8)
                Text("开始一场会议，或导入已有的录音。每个人说满约 2 秒清晰的话后，就会按人出文字。", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            } else if (shown.isEmpty()) Text("没有找到「$query」", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                var lastDay = ""
                for (m in shown) {
                    val day = dayLabel(m.createdAt)
                    if (day != lastDay) { lastDay = day; item(key = "d$day") { Text(day, Modifier.padding(top = 8.dp, start = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                    item(key = m.id) {
                        val (preview, count) = previews[m.id] ?: (null to 0)
                        MeetingCard(m, preview, count, jobs[m.id], Modifier.animateItem(), onOpen = { onOpen(m.id) }, onMore = { action = m })
                    }
                }
            }
        }
        // 两个主入口常驻底部：开会和导入同等重要，不藏在菜单里
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onImport, Modifier.weight(1f).height(52.dp)) { Icon(Icons.Outlined.UploadFile, null, Modifier.size(20.dp)); Spacer(Modifier.size(6.dp)); Text("导入录音") }
            Button(onStart, Modifier.weight(1.4f).height(52.dp)) { Icon(Icons.Outlined.Mic, null, Modifier.size(20.dp)); Spacer(Modifier.size(6.dp)); Text("开始会议", style = MaterialTheme.typography.titleSmall) }
        }
    }

    action?.let { m ->
        AlertDialog(onDismissRequest = { action = null }, title = { Text(m.title, maxLines = 2, overflow = TextOverflow.Ellipsis) }, text = {
            Column {
                TextButton({ action = null; renaming = m }) { Text("重命名") }
                TextButton({ action = null; shareTranscript(context, m) }) { Text("导出文字") }
                TextButton({ action = null; deleting = m }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton({ action = null }) { Text("取消") } })
    }
    renaming?.let { m -> RenameDialog(m.title, onDismiss = { renaming = null }) { app.store.save(m.copy(title = it)); renaming = null; version++ } }
    deleting?.let { m ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除这场会议？") }, text = { Text("录音和文字都会删除，不能恢复。") },
            confirmButton = { TextButton({ app.store.delete(m.id); deleting = null; version++ }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } })
    }
}

/** 会议卡片：标题和时间、时长人数、总结或发言的预览、状态标签；点开详情，右侧「⋯」是更多操作。 */
@Composable
private fun MeetingCard(m: Meeting, preview: String?, summaries: Int, job: ai.fourhz.meeting.summary.SummaryJob?, modifier: Modifier, onOpen: () -> Unit, onMore: () -> Unit) {
    val text = preview ?: m.lines.firstOrNull { it.text.isNotBlank() }?.let { "${m.speakerName(it.speakerId)}：${it.text}" }
    Column(modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surface).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
        .clickable(onClick = onOpen).padding(start = 16.dp, top = 12.dp, bottom = 14.dp, end = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(m.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(m.createdAt)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onMore, Modifier.size(36.dp)) { Icon(Icons.Outlined.MoreVert, "更多操作", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Column(Modifier.padding(end = 12.dp)) {
            val names = m.speakers.map { it.name }.filterNot { it.startsWith("说话人") }.take(3)
            Text(listOfNotNull(durationLabel(m.durationSeconds), "${m.speakers.size} 人".takeIf { m.speakers.isNotEmpty() }, names.joinToString("、").ifEmpty { null }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            text?.let { Gap(8); Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            val tags = buildList<@Composable () -> Unit> {
                if (job?.running == true) add { StatusTag("总结生成中", Tone.BRAND, busy = true) }
                else if (job?.error != null) add { StatusTag("总结失败", Tone.ERROR) }
                else if (summaries > 0) add { StatusTag(if (summaries > 1) "$summaries 份总结" else "已总结", Tone.OK) }
                statusLabel(m)?.let { add { StatusTag(it, Tone.WARN) } }
                if (m.imported) add { StatusTag("导入") }
            }
            if (tags.isNotEmpty()) { Gap(10); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { tags.forEach { it() } } }
        }
    }
}

@Composable
fun Banner(text: String, action: String? = null, onAction: () -> Unit = {}, ok: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (ok) Icon(Icons.Outlined.CheckCircle, null, Modifier.size(18.dp), tint = Palette.ok)
        else Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp), tint = Palette.recording)
        Spacer(Modifier.size(8.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (action != null) TextButton(onAction) { Text(action) }
    }
}

@Composable
fun RenameDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("重命名") },
        text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text("保存") } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } })
}

fun shareTranscript(context: android.content.Context, m: Meeting) {
    val body = buildString {
        appendLine(m.title); appendLine()
        for (l in m.lines) appendLine("${m.speakerName(l.speakerId)} ${MeetingReducer.clock(l.start)}：${l.text}")
    }
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, m.title).putExtra(Intent.EXTRA_TEXT, body), "导出文字"))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: MeetingApp, modifier: Modifier, onConnect: () -> Unit, onCleared: () -> Unit) {
    val s = app.settings
    var hotwords by remember { mutableStateOf(s.hotwords.joinToString("\n")) }
    var keepOn by remember { mutableStateOf(s.keepScreenOn) }
    var clearing by remember { mutableStateOf(false) }
    var pickingInput by remember { mutableStateOf(false) }
    var inputVersion by remember { mutableStateOf(0) }
    val inputs = rememberInputDevices()
    val context = LocalContext.current
    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text("设置") })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section("转写服务")
            Text(if (s.configured) "已配置：${s.streamUrl}" else "还没有配置 API Key", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onConnect) { Text(if (s.configured) "修改连接" else "连接服务") }

            Section("收音设备")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(remember(inputVersion, inputs) { inputChoiceLabel(s, inputs) }, style = MaterialTheme.typography.bodyMedium)
                    Text("录音笔、领夹麦、录音背贴用 USB-C 连上手机后可以在这里选", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton({ pickingInput = true }) { Text("更换") }
            }

            LlmSettings(s) { Section(it) }

            Section("热词")
            Text("会议里常出现的专有名词，每行一个，最多 30 个。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(hotwords, { hotwords = it }, Modifier.fillMaxWidth().height(140.dp), label = { Text("全局热词") })
            val count = hotwords.lines().count { it.isNotBlank() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$count / 30", Modifier.weight(1f), color = if (count > 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton({ s.hotwords = hotwords.lines(); hotwords = s.hotwords.joinToString("\n") }) { Text("保存热词") }
            }

            Section("会议")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("录音时屏幕常亮", Modifier.weight(1f)); Switch(keepOn, { keepOn = it; s.keepScreenOn = it })
            }

            Section("隐私")
            PrivacyText()
            TextButton({ clearing = true }) { Text("清除所有本机数据", color = MaterialTheme.colorScheme.error) }

            Section("关于")
            Text("4Hz 会议 ${BuildConfig.VERSION_NAME} · Apache-2.0", style = MaterialTheme.typography.bodyMedium)
            TextButton({ context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))) }) { Text("源码") }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (pickingInput) InputDeviceDialog(s, onDismiss = { pickingInput = false }) { inputVersion++ }
    if (clearing) AlertDialog(onDismissRequest = { clearing = false }, title = { Text("清除所有本机数据？") },
        text = { Text("所有会议录音、文字、总结、记住的人、大模型和 Key 都会删除，不能恢复。") },
        confirmButton = { TextButton({ app.store.list().forEach { app.store.delete(it.id) }; app.people.clear(); s.apiKey = ""; s.models = emptyList(); s.customTemplates = emptyList(); s.summaryAuto = false; s.llmEnabled = false; clearing = false; onCleared() }) { Text("清除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ clearing = false }) { Text("取消") } })
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(8.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}
