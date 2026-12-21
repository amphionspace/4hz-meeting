package ai.fourhz.meeting.ui

import androidx.compose.foundation.layout.heightIn

import ai.fourhz.meeting.audio.FileSource
import ai.fourhz.meeting.audio.MicSource
import ai.fourhz.meeting.audio.VoiceSample
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.data.VoiceError
import ai.fourhz.meeting.data.Voiceprint
import ai.fourhz.meeting.data.Voiceprints
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.*
import java.io.File

private fun Exception.feedback() = (this as? VoiceError)?.message ?: "请求未完成，请检查网络并刷新声纹库"

@Composable
fun VoicePicker(settings: Settings) {
    var open by remember { mutableStateOf(false) }
    val count = settings.voiceSelection.size
    TextButton({ open = true }) { Text(if (count == 0) "选择声纹" else "声纹 · $count 人") }
    if (open) {
        fun close() {
            open = false
        }
        AlertDialog(onDismissRequest = ::close, title = { Text("选择声纹") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceLibrary(settings, manage = false)
            }
        }, confirmButton = { TextButton(::close) { Text("完成") } })
    }
}

@Composable
fun VoiceLibrary(settings: Settings, manage: Boolean = true) {
    val api = remember { Voiceprints(settings) }
    val scope = rememberCoroutineScope()
    var voices by remember { mutableStateOf<List<Voiceprint>?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val selected = settings.voiceSelection
    var registering by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<Voiceprint?>(null) }
    var delete by remember { mutableStateOf<Voiceprint?>(null) }
    var notice by remember { mutableStateOf("") }

    fun select(next: Map<String, String>) {
        settings.voiceSelection = next
    }
    fun refresh(action: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val fresh = withContext(Dispatchers.IO) { action(); api.list() }
                voices = fresh
                select(fresh.filter { it.usable && it.id in settings.voiceSelection }.associate { it.id to it.name })
            } catch (e: Exception) {
                error = e.feedback()
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    Hint("勾选后，下一场会议或导入只比对所选声纹，最多 8 人。未勾选时沿用本机人物识别设置。")
    if (manage) Button({ registering = true }, Modifier.fillMaxWidth(), enabled = !busy) { Text("注册声纹") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("已选 ${selected.size} 人", Modifier.weight(1f))
        if (selected.isNotEmpty()) TextButton({ select(emptyMap()) }, enabled = !busy) { Text("清空选择") }
        TextButton({ refresh() }, enabled = !busy) { Text("刷新") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (error.isNotEmpty()) Banner(error, "重试", { refresh() }, tone = Tone.ERROR, inset = 0)
    if (notice.isNotEmpty()) Banner(notice, "知道了", { notice = "" }, ok = true, inset = 0)
    if (voices?.isEmpty() == true) Hint(if (manage) "暂无声纹，可以录音注册或从会议详情添加。" else "暂无声纹，请先到「我的 → 声纹管理」注册。")
    voices?.takeIf { it.isNotEmpty() }?.let { entries ->
        SettingsGroup {
            entries.forEachIndexed { index, voice ->
                if (index > 0) RowDivider()
                val checked = voice.id in selected
                val enabled = voice.usable && !busy && (checked || selected.size < Voiceprints.MAX)
                fun toggle() = select(if (checked) selected - voice.id else selected + (voice.id to voice.name))
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled) { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, { toggle() }, enabled = enabled)
                    Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                        Text(voice.name)
                        Hint(if (voice.usable) "可用于识别" else "缺少识人样本，请重新注册")
                    }
                    if (manage) Box {
                        var menu by remember(voice.id) { mutableStateOf(false) }
                        IconButton({ menu = true }, enabled = !busy) { Icon(Icons.Outlined.MoreVert, "管理${voice.name}") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("改名") }, onClick = { menu = false; rename = voice })
                            DropdownMenuItem(text = { Text("删除声纹") }, onClick = { menu = false; delete = voice })
                        }
                    }
                }
            }
        }
    }
    if (registering) RegisterVoice(settings, onDismiss = { registering = false }) {
        registering = false
        notice = "已注册「${it.name}」"
        refresh()
    }
    rename?.let { voice ->
        RenameDialog(voice.name, { rename = null }) { name ->
            rename = null
            notice = ""
            refresh { api.rename(voice.copy(name = name)) }
        }
    }
    delete?.let { voice ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("删除「${voice.name}」的声纹？") },
            text = { Text("当前服务会删除这条声纹和注册录音，删除后无法恢复。") },
            confirmButton = { TextButton({
                delete = null
                notice = ""
                refresh { api.delete(voice.id) }
            }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ delete = null }) { Text("取消") } })
    }
}

@Composable
fun RegisterVoice(
    settings: Settings,
    initialName: String = "",
    sample: (() -> List<ByteArray>)? = null,
    allowMic: Boolean = true,
    onDismiss: () -> Unit,
    onSaved: (Voiceprint) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initialName) }
    var clips by remember { mutableStateOf(emptyList<ByteArray>()) }
    var playing by remember { mutableIntStateOf(-1) }
    var error by remember { mutableStateOf("") }
    var task by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(0) }
    var recording by remember { mutableStateOf<Job?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val free = task.isEmpty()
    fun release() {
        player?.release()
        player = null
        playing = -1
    }
    LifecycleStartEffect(Unit) {
        onStopOrDispose { recording?.cancel(); release() }
    }
    fun load(label: String, read: suspend CoroutineScope.() -> List<ByteArray>) {
        if (task.isNotEmpty()) return
        release()
        error = ""
        task = label
        val job = scope.launch {
            try {
                val samples = withContext(Dispatchers.IO, read)
                for (bytes in samples) {
                    if (clips.size == 3) break
                    if (clips.none { it.contentEquals(bytes) }) clips = clips + listOf(bytes)
                    else error = "发现重复片段，请使用不同的发言"
                }
                if (clips.size < 3 && sample != null && error.isEmpty()) {
                    error = if (allowMic) "还需要 ${3 - clips.size} 段，可补录或选择音频" else "请继续发言，或在会后从详情页补录"
                }
            } catch (e: CancellationException) {
                error = "录音已中断，请重录"
            } catch (e: Exception) {
                error = (e as? VoiceError)?.message ?: "无法读取声音，请检查录音设备或更换文件"
            } finally {
                task = ""
                recording = null
            }
        }
        if (label == "录音中") recording = job
    }
    LaunchedEffect(Unit) { if (sample != null) load("正在提取发言") { sample() } }
    fun record() {
        seconds = 0
        load("录音中") { VoiceSample.read(MicSource(context, settings.inputDevice), { isActive }) { seconds = it } }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) record() else error = "请在应用设置中允许麦克风权限，或选择音频文件"
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load("正在读取录音") { VoiceSample.read(FileSource.decode(context, uri), { isActive }) {} }
    }
    AlertDialog(onDismissRequest = { if (task != "正在注册") onDismiss() },
        title = { Text("注册声纹") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(20) }, label = { Text("姓名") }, singleLine = true, enabled = free)
                Hint("已采集 ${clips.size}/3 段。请用同一人不同的发言，每段 5–6 秒。连续 18 秒的单人录音可自动分段。")
                if (allowMic && clips.size < 3) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton({
                        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) record()
                        else permission.launch(Manifest.permission.RECORD_AUDIO)
                    }, enabled = free) { Text("录音 6 秒") }
                    TextButton({ picker.launch(arrayOf("audio/*")) }, enabled = free) { Text("选择音频") }
                }
                if (!free) Text(if (recording != null) "录音中 · $seconds / 6 秒" else task)
                clips.forEachIndexed { index, bytes ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton({
                        if (playing == index) release()
                        else {
                            release()
                            val mp = MediaPlayer()
                            try {
                                val file = File.createTempFile("voice-", ".wav", context.cacheDir)
                                try {
                                    file.writeBytes(bytes)
                                    mp.setDataSource(file.path)
                                    mp.prepare()
                                } finally { file.delete() }
                                player = mp
                                playing = index
                                mp.setOnCompletionListener { if (player === it) release() }
                                mp.start()
                            } catch (_: Exception) {
                                mp.release()
                                player = null
                                error = "试听失败，请更换录音"
                            }
                        }
                    }, enabled = free) { Text(if (playing == index) "停止试听" else "试听第 ${index + 1} 段") }
                    if (allowMic) TextButton({
                        release()
                        clips = clips.filterIndexed { i, _ -> i != index }
                        error = ""
                    }, enabled = free) { Text("移除") }
                    }
                }
                Hint("请确认已取得本人同意。注册后，当前服务会保存姓名和录音，供当前密钥识别，可在声纹管理中删除。")
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton({
                if (clips.size != 3) return@TextButton
                if (task.isNotEmpty()) return@TextButton
                release()
                task = "正在注册"
                error = ""
                scope.launch {
                    try {
                        val api = Voiceprints(settings)
                        val voice = withContext(Dispatchers.IO) { api.register(name.trim(), clips) }
                        onSaved(voice)
                    } catch (e: Exception) {
                        error = e.feedback()
                    } finally { task = "" }
                }
            }, enabled = free && name.isNotBlank() && clips.size == 3) { Text("确认注册") }
        }, dismissButton = { TextButton(onDismiss, enabled = task != "正在注册") { Text("取消") } })
}
