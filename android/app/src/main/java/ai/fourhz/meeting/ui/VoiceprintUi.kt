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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    TextButton({ open = true }) { Text(if (count == 0) "声纹识别" else "识别 $count 人") }
    if (open) {
        fun close() {
            open = false
        }
        AlertDialog(onDismissRequest = ::close, title = { Text("开会时自动认出谁") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceLibrary(settings, manage = false)
            }
        }, confirmButton = { TextButton(::close) { Text("完成") } })
    }
}

/** 把刚注册的声纹加进识别名单（未满 8 人时），返回是否加入。 */
fun Settings.enlist(voice: Voiceprint): Boolean {
    if (voice.id in voiceSelection) return true
    if (voiceSelection.size >= Voiceprints.MAX) return false
    voiceSelection = voiceSelection + (voice.id to voice.name)
    return true
}

/** 名字首字做头像，颜色按声纹编号固定。 */
@Composable
private fun VoiceAvatar(voice: Voiceprint) {
    val color = Palette.speaker(voice.id.hashCode().mod(8) + 1)
    Box(Modifier.size(40.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Text(voice.name.trim().take(1).ifEmpty { "?" }, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * 声纹库。[manage] 为真时是「我的 → 声纹管理」：可注册、改名、删除；否则只调整识别名单。
 * 识别名单保存在本机，每场会议和导入都用，开关即生效。
 */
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
                // 名单跟着服务端走：删掉的、不可用的移出，改过名的换成新名字
                select(fresh.filter { it.usable && it.id in settings.voiceSelection }.associate { it.id to it.name })
            } catch (e: Exception) {
                error = e.feedback()
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }

    if (manage) {
        Hint("注册过声纹的人，开会或导入时会被自动认出，名字直接写进文字里。在会议详情里给说话人起名字时，也可以顺手存入声纹库。")
        Button({ registering = true }, Modifier.fillMaxWidth(), enabled = !busy) {
            Icon(Icons.Outlined.Add, null)
            Spacer(Modifier.width(8.dp))
            Text("注册声纹")
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("自动识别 ${selected.size} / ${Voiceprints.MAX} 人", style = MaterialTheme.typography.titleSmall)
            Hint("打开开关的人每场会议都会参与比对，一次最多 ${Voiceprints.MAX} 人。")
        }
        TextButton({ refresh() }, enabled = !busy) { Text("刷新") }
    }
    if (error.isNotEmpty()) Banner(error, "重试", { refresh() }, tone = Tone.ERROR, inset = 0)
    if (notice.isNotEmpty()) Banner(notice, "知道了", { notice = "" }, ok = true, inset = 0)
    val entries = voices
    when {
        entries == null && busy -> Row(Modifier.fillMaxWidth().heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text("正在读取声纹库…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        entries == null -> Unit
        entries.isEmpty() -> SettingsGroup {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("声纹库还是空的", style = MaterialTheme.typography.titleSmall)
                Hint(if (manage) "点上方「注册声纹」录三段话，或在会议详情里给说话人起名字时勾选「同时存入声纹库」。"
                    else "到「我的 → 声纹管理」注册，或在会议详情里给说话人起名字时存入声纹库。")
            }
        }
        else -> {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            SettingsGroup("声纹库 · ${entries.size} 人") {
                entries.forEachIndexed { index, voice ->
                    if (index > 0) RowDivider()
                    val checked = voice.id in selected
                    val full = !checked && selected.size >= Voiceprints.MAX
                    val enabled = voice.usable && !busy && !full
                    fun toggle() = select(if (checked) selected - voice.id else selected + (voice.id to voice.name))
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = enabled) { toggle() }.padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        VoiceAvatar(voice)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                            Text(voice.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            when {
                                !voice.usable -> Text("样本不完整，认不出来。请删除后重新注册", style = MaterialTheme.typography.bodySmall, color = Palette.danger)
                                checked -> Text("开会时自动认出", style = MaterialTheme.typography.bodySmall, color = Palette.ok)
                                full -> Hint("识别名单已满 ${Voiceprints.MAX} 人，先关掉一位")
                                else -> Hint("不参与识别")
                            }
                        }
                        Switch(checked, { toggle() }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "自动认出${voice.name}" })
                        if (manage) Box {
                            var menu by remember(voice.id) { mutableStateOf(false) }
                            IconButton({ menu = true }, enabled = !busy) { Icon(Icons.Outlined.MoreVert, "管理${voice.name}") }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text("改名") }, onClick = { menu = false; rename = voice })
                                DropdownMenuItem(text = { Text("删除声纹", color = Palette.danger) }, onClick = { menu = false; delete = voice })
                            }
                        } else Spacer(Modifier.width(12.dp))
                    }
                }
            }
        }
    }
    if (registering) RegisterVoice(settings, onDismiss = { registering = false }) {
        registering = false
        notice = if (it.id in settings.voiceSelection) "已注册「${it.name}」，开会时会自动认出" else "已注册「${it.name}」。识别名单已满，需要时在下面打开开关"
        refresh()
    }
    rename?.let { voice ->
        RenameDialog(voice.name, { rename = null }) { name ->
            rename = null
            notice = ""
            refresh { api.rename(voice.copy(name = name.trim().take(20))) }
        }
    }
    delete?.let { voice ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("删除「${voice.name}」的声纹？") },
            text = { Text("服务端会删除这条声纹和注册录音，删除后无法恢复，以后开会也认不出 TA。已有会议里的名字不受影响。") },
            confirmButton = { TextButton({
                delete = null
                notice = ""
                refresh { api.delete(voice.id) }
            }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ delete = null }) { Text("取消") } })
    }
}

/**
 * 给说话人起名字。[canRegister] 时可勾选「同时存入声纹库」：用这场会议里 TA 的发言注册声纹，以后开会自动认出。
 * [onSave] 收到新名字和是否要注册。
 */
@Composable
fun SpeakerNameDialog(settings: Settings, initial: String, canRegister: Boolean, onDismiss: () -> Unit, onSave: (String, Boolean) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    var register by remember { mutableStateOf(settings.nameRegisters) }
    val valid = name.isNotBlank()
    AlertDialog(onDismissRequest = onDismiss, title = { Text("给说话人起名字") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth(), label = { Text("名字") }, singleLine = true)
            if (canRegister) {
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { register = !register }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(register, { register = it })
                    Text("同时存入声纹库，以后开会自动认出 TA")
                }
                Hint(if (register) "会用这场会议里 TA 说的话注册（需要约 18 秒清晰的单人发言）。请先取得本人同意：服务端会保存姓名和这段录音，可随时在声纹管理里删除。"
                    else "不勾选只改这场会议里的名字。")
            }
        }
    }, confirmButton = {
        TextButton({
            if (canRegister) settings.nameRegisters = register
            onSave(name.trim(), canRegister && register)
        }, enabled = valid) { Text(if (canRegister && register) "保存并注册" else "保存") }
    }, dismissButton = { TextButton(onDismiss) { Text("取消") } })
}

@Composable
fun RegisterVoice(
    settings: Settings,
    initialName: String = "",
    sample: (() -> List<ByteArray>)? = null,
    allowMic: Boolean = true,
    auto: Boolean = false,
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
    fun submit() {
        if (clips.size != 3 || task.isNotEmpty() || name.isBlank()) return
        release()
        task = "正在注册"
        error = ""
        scope.launch {
            try {
                val api = Voiceprints(settings)
                val voice = withContext(Dispatchers.IO) {
                    val wanted = name.trim()
                    if (api.list().any { it.name == wanted }) throw VoiceError("声纹库里已经有「$wanted」。是同一个人就不用再注册；不是的话换个名字")
                    val saved = api.register(wanted, clips)
                    // 回读一次，确认声纹库里真的有了
                    if (api.list().none { it.id == saved.id }) throw VoiceError("注册结果没在声纹库里查到，请到声纹管理刷新后再试")
                    saved
                }
                settings.enlist(voice)
                onSaved(voice)
            } catch (e: Exception) {
                error = e.feedback()
            } finally { task = "" }
        }
    }
    // 从会议里取够三段时直接注册，不用再点一次
    LaunchedEffect(clips.size, task) { if (auto && sample != null && clips.size == 3 && task.isEmpty() && error.isEmpty()) submit() }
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
            TextButton(::submit, enabled = free && name.isNotBlank() && clips.size == 3) { Text("确认注册") }
        }, dismissButton = { TextButton(onDismiss, enabled = task != "正在注册") { Text("取消") } })
}
