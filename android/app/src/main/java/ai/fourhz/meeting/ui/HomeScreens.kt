package ai.fourhz.meeting.ui

import ai.fourhz.meeting.BuildConfig
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.StreamEndpoint
import ai.fourhz.meeting.data.MeetingMemory
import ai.fourhz.meeting.data.MemoryQuery
import ai.fourhz.meeting.data.MemoryHit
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
            Text("4Hz 会议", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            Text("按人记录发言，随时查找和回听原话。", style = MaterialTheme.typography.titleMedium)
            HorizontalDivider()
            Text("录音与隐私", style = MaterialTheme.typography.titleSmall)
            PrivacyText()
            Gap(12)
        }
        Button(onContinue, Modifier.fillMaxWidth().height(52.dp)) { Text("继续") }
    }
}

@Composable
fun PrivacyText() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (line in listOf("会议音频会发送到你配置的转写服务", "生成会议总结时，会议文字会发给你选的大模型", "认人开启时，会把已记住的声音发给转写服务比对。请先取得与会者同意", "会议记录保存在本机，搜索在本机完成"))
            Text("· $line", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 连接转写服务：填地址和 Key，实际连一次收到 ready 才保存。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(settings: Settings, canSkip: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    var url by remember { mutableStateOf(settings.streamUrl) }
    var key by remember { mutableStateOf(settings.apiKey) }
    var advanced by remember { mutableStateOf(url != BuildConfig.DEFAULT_STREAM_URL) }
    var show by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("连接转写服务") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } })
        Column(Modifier.navigationBarsPadding().imePadding().padding(horizontal = 20.dp)
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val host = Uri.parse(url).host.orEmpty()
            val label = when (host) {
                "solution.preview.fourhz.cn" -> "4Hz 预览服务"
                "solution.test.fourhz.cn" -> "4Hz 测试服务"
                "solution.fourhz.cn" -> "4Hz 正式服务"
                else -> "自定义服务"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleMedium)
                    Text(host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ advanced = !advanced }, enabled = !testing) { Text(if (advanced) "收起地址" else "修改地址") }
            }
            if (advanced) {
                OutlinedTextField(url, {
                    if (it != url) key = ""
                    url = it
                    error = null
                }, Modifier.fillMaxWidth(), enabled = !testing, label = { Text("服务地址") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                TextButton({
                    url = BuildConfig.DEFAULT_STREAM_URL
                    key = ""
                    error = null
                    advanced = false
                }, enabled = !testing) { Text("恢复默认地址") }
            }
            Text("使用当前服务签发的 API Key。连接成功后，密钥会加密保存在本机。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(key, { key = it; error = null }, Modifier.fillMaxWidth(), enabled = !testing,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                label = { Text("API Key") }, singleLine = true,
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton({ show = !show }) { Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (show) "隐藏" else "显示") } })
            val context = LocalContext.current
            TextButton({ context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$SOURCE_URL#获取-api-key"))) }) { Text("没有 Key？查看获取方式") }
            error?.let { Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp)); Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            } }
            Button(enabled = !testing && url.isNotBlank() && key.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
                if (!StreamEndpoint.allowed(url.trim(), BuildConfig.DEFAULT_STREAM_URL)) {
                    error = "请使用默认地址，或输入有效的 wss:// 自建服务地址"
                    return@Button
                }
                testing = true; error = null
                scope.launch {
                    val result = testConnection(url.trim(), key.trim())
                    testing = false
                    if (result == null) {
                        runCatching { settings.saveConnection(url, key) }
                            .onSuccess { onDone() }
                            .onFailure { error = "密钥保存失败，请解锁手机后重试" }
                    }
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
    MeetingStatus.INCOMPLETE -> "转写不完整"
    MeetingStatus.AUDIO_ONLY -> "仅录音"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MeetingListScreen(app: MeetingApp, refresh: Int, modifier: Modifier, error: String?, onDismissError: () -> Unit,
                      query: MemoryQuery?, results: LazyListState, history: LazyListState,
                      onQuery: (MemoryQuery?) -> Unit, onResult: (MemoryHit) -> Unit,
                      onStart: () -> Unit, onImport: () -> Unit, onOpen: (String) -> Unit, onSettings: () -> Unit) {
    var version by remember { mutableStateOf(0) }
    val jobs by ai.fourhz.meeting.summary.SummaryJobs.jobs.collectAsStateWithLifecycle()
    // 总结跑完后刷新预览
    val finished = jobs.count { it.value.running }
    var memories by remember { mutableStateOf<List<MeetingMemory>?>(null) }
    LaunchedEffect(refresh, version, finished) {
        memories = withContext(Dispatchers.IO) {
            app.store.list().map { MeetingMemory(it, app.store.summaries(it.id)) }
        }
    }
    if (query != null) {
        MemorySearchScreen(memories, results, query, onChange = {
            results.requestScrollToItem(0)
            onQuery(it)
        }, onBack = { onQuery(null) }, onOpen = onResult)
        return
    }
    var action by remember { mutableStateOf<Meeting?>(null) }
    var renaming by remember { mutableStateOf<Meeting?>(null) }
    var deleting by remember { mutableStateOf<Meeting?>(null) }
    var recovered by remember { mutableStateOf(app.recovered) }
    val context = LocalContext.current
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
        TopAppBar(title = { Text("我的会议", fontWeight = FontWeight.SemiBold) }, actions = {
            if (app.settings.supportsVoices && app.settings.configured) VoicePicker(app.settings)
            TextButton(onImport) {
                Icon(Icons.Outlined.UploadFile, null, Modifier.size(20.dp))
                Spacer(Modifier.size(4.dp))
                Text("导入")
            }
        }, colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        MemorySearchBar { onQuery(MemoryQuery()) }
        error?.let { Banner(it, "知道了", onDismissError) }
        update?.let { r -> Banner("有新版本 ${r.version}，覆盖安装后会议记录都保留", "查看", {
            app.settings.updateSeen = r.version; update = null
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.pageUrl)))
        }, icon = Icons.Outlined.NewReleases) }
        if (recovered > 0) Banner("上次会议意外中断，已保留录音（$recovered 场）", "知道了", { recovered = 0; app.recovered = 0 })
        Box(Modifier.weight(1f)) {
            if (memories == null) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (memories.isNullOrEmpty()) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Forum, null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Gap(16)
                Text("还没有会议", style = MaterialTheme.typography.titleMedium)
                Gap(8)
                Text("开始一场会议，或导入已有的录音。每个人说满约 2 秒清晰的话后，就会按人出文字。", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            } else LazyColumn(state = history, modifier = Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                var lastDay = ""
                for ((m, summaries) in memories.orEmpty()) {
                    val day = dayLabel(m.createdAt)
                    if (day != lastDay) { lastDay = day; item(key = "d$day") { Text(day, Modifier.padding(top = 8.dp, start = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                    item(key = m.id) {
                        val preview = summaries.firstOrNull()?.let { plainPreview(it.text) }
                        MeetingCard(m, preview, summaries.size, jobs[m.id], Modifier.animateItem(), onOpen = { onOpen(m.id) }, onMore = { action = m })
                    }
                }
            }
        }
        MeetingBar(false, onStart, onSettings)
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
internal fun MeetingBar(myPage: Boolean, onStart: () -> Unit, onSwitch: () -> Unit) {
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
        Tab("会议", Icons.Outlined.FolderOpen, !myPage)
        Button(onStart, Modifier.heightIn(min = 50.dp).widthIn(max = 180.dp)) {
            Icon(Icons.Outlined.Mic, null, Modifier.size(22.dp))
            Spacer(Modifier.size(6.dp))
            Text("开始会议", style = MaterialTheme.typography.titleSmall)
        }
        Tab("我的", Icons.Outlined.Person, myPage)
    }
}

@Composable
private fun MeetingCard(m: Meeting, preview: String?, summaries: Int, job: ai.fourhz.meeting.summary.SummaryJob?, modifier: Modifier, onOpen: () -> Unit, onMore: () -> Unit) {
    val text = preview ?: m.lines.firstOrNull { it.text.isNotBlank() }?.let { "${m.speakerName(it.speakerId)}：${it.text}" }
    Column(modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surface).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape)
        .clickable(onClick = onOpen).padding(start = 16.dp, top = 12.dp, bottom = 14.dp, end = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(m.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onMore) { Icon(Icons.Outlined.MoreVert, "更多操作", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Column(Modifier.padding(end = 12.dp)) {
            val names = m.speakers.map { it.name }.filterNot { it.startsWith("说话人") }.take(3)
            val time = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(m.createdAt))
            Text(listOfNotNull(time, durationLabel(m.durationSeconds), "${m.speakers.size} 人".takeIf { m.speakers.isNotEmpty() }, names.joinToString("、").ifEmpty { null }).joinToString(" · "),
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
fun Banner(text: String, action: String? = null, onAction: () -> Unit = {}, ok: Boolean = false, icon: ImageVector? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        else if (ok) Icon(Icons.Outlined.CheckCircle, null, Modifier.size(18.dp), tint = Palette.ok)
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

