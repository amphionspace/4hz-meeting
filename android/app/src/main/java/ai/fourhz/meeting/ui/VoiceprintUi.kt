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
import androidx.compose.animation.core.animateFloat
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.CheckCircle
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

/** 注册录音时给的朗读句子，三段各一句，说别的也行。 */
private val PROMPTS = listOf(
    "今天的会先过一下上周的进展，再讨论接下来两周的安排。",
    "我这边负责的部分已经完成了大半，剩下的测试预计周四前做完。",
    "如果大家没有其他问题，就按这个计划推进，周五再碰一次。",
)

private fun clock(seconds: Double) = "%02d:%02d".format(seconds.toInt() / 60, seconds.toInt() % 60)

/** 录音中的红点，一秒一次呼吸。 */
@Composable
private fun RecordingDot(active: Boolean) {
    val alpha = if (active) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "rec")
        t.animateFloat(1f, 0.25f, androidx.compose.animation.core.infiniteRepeatable<Float>(
            androidx.compose.animation.core.tween<Float>(600), androidx.compose.animation.core.RepeatMode.Reverse), label = "dot").value
    } else 1f
    Box(Modifier.size(12.dp).clip(CircleShape).background(if (active) Palette.danger.copy(alpha = alpha) else MaterialTheme.colorScheme.outline))
}

/** 实心进度条（不用 Material 的带缺口样式），[fill] 0–1。 */
@Composable
private fun Bar(fill: Float, color: Color, modifier: Modifier = Modifier, height: Int = 6) {
    Box(modifier.height(height.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fill.coerceIn(0f, 1f)).clip(CircleShape).background(color))
    }
}

/** 三段进度：录好的填满，正在录的按秒数填一部分。 */
@Composable
private fun ClipProgress(done: Int, recordingSeconds: Double?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(3) { i ->
            val fill = when {
                i < done -> 1f
                recordingSeconds != null -> ((recordingSeconds - (i - done) * 6) / 6).toFloat().coerceIn(0f, 1f)
                else -> 0f
            }
            Bar(fill, if (i < done) Palette.ok else MaterialTheme.colorScheme.primary, Modifier.weight(1f))
        }
    }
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
    var notice by remember { mutableStateOf("") }
    var task by remember { mutableStateOf("") }
    // 录音状态：control 非空即在录；seconds 本次已录秒数，level 当前音量，quietFor 连续太小声的秒数
    var control by remember { mutableStateOf<VoiceSample.Control?>(null) }
    var paused by remember { mutableStateOf(false) }
    var seconds by remember { mutableStateOf(0.0) }
    var level by remember { mutableFloatStateOf(0f) }
    var quietFor by remember { mutableStateOf(0.0) }
    var recording by remember { mutableStateOf<Job?>(null) }
    var cancelled by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val isRecording = control != null
    val free = task.isEmpty() && !isRecording
    fun release() {
        player?.release()
        player = null
        playing = -1
    }
    LifecycleStartEffect(Unit) {
        onStopOrDispose { recording?.cancel(); release() }
    }
    fun add(samples: List<ByteArray>) {
        for (bytes in samples) {
            if (clips.size == 3) break
            if (clips.none { it.contentEquals(bytes) }) clips = clips + listOf(bytes)
            else error = "发现重复片段，请使用不同的发言"
        }
    }
    fun load(label: String, read: suspend CoroutineScope.() -> List<ByteArray>) {
        if (task.isNotEmpty() || isRecording) return
        release()
        error = ""; notice = ""
        task = label
        scope.launch {
            try {
                add(withContext(Dispatchers.IO, read))
                if (clips.size < 3 && sample != null && error.isEmpty()) {
                    error = if (allowMic) "这场会里 TA 的清晰发言不够，还差 ${3 - clips.size} 段，可以现场补录或选择音频" else "这场会里 TA 的清晰发言还不够，请继续开会，或会后在详情页补录"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? VoiceError)?.message ?: "无法读取声音，请检查录音设备或更换文件"
            } finally {
                task = ""
            }
        }
    }
    LaunchedEffect(Unit) { if (sample != null) load("正在从会议里提取 TA 的发言…") { sample() } }
    fun record() {
        release()
        error = ""; notice = ""
        val c = VoiceSample.Control()
        control = c; paused = false; seconds = 0.0; level = 0f; quietFor = 0.0; cancelled = false
        val need = 3 - clips.size
        recording = scope.launch {
            try {
                val got = withContext(Dispatchers.IO) {
                    VoiceSample.record(MicSource(context, settings.inputDevice), need, c, { isActive }) { s, l ->
                        val step = s - seconds
                        seconds = s; level = l
                        quietFor = if (!c.paused && l < 0.25f) quietFor + maxOf(step, 0.1) else 0.0
                    }
                }
                add(got)
                notice = if (clips.size == 3) "三段都录好了，可以试听后确认注册" else "已保存 ${got.size} 段，还差 ${3 - clips.size} 段"
            } catch (e: CancellationException) {
                if (cancelled) notice = "已取消，这次没有保存"
            } catch (e: Exception) {
                error = (e as? VoiceError)?.message ?: "麦克风录音失败，请检查录音权限或换用「选择音频」"
            } finally {
                control = null
                recording = null
                level = 0f
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) record() else error = "请在应用设置中允许麦克风权限，或选择音频文件"
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load("正在读取录音…") { VoiceSample.read(FileSource.decode(context, uri), { isActive }) {} }
    }
    fun submit() {
        if (clips.size != 3 || task.isNotEmpty() || isRecording || name.isBlank()) return
        release()
        task = "正在注册…"
        error = ""; notice = ""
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
    fun play(index: Int) {
        if (playing == index) { release(); return }
        release()
        val mp = MediaPlayer()
        try {
            val file = File.createTempFile("voice-", ".wav", context.cacheDir)
            try {
                file.writeBytes(clips[index])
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
            error = "试听失败，请删掉这段重录"
        }
    }
    val need = 3 - clips.size
    AlertDialog(onDismissRequest = { if (free) onDismiss() }, properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
        title = { Text("注册声纹") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth(), label = { Text("姓名") }, singleLine = true, enabled = free)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("声音样本", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text("${clips.size} / 3 段", style = MaterialTheme.typography.bodySmall,
                            color = if (clips.size == 3) Palette.ok else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ClipProgress(clips.size, if (isRecording) seconds else null)
                    if (!isRecording && clips.size < 3) Hint("需要同一个人约 ${need * 6} 秒的清晰发言，每 6 秒存一段。可以连续说完，中途能暂停。")
                }
                // 录音面板：红点 + 计时 + 电平 + 朗读句子 + 暂停 / 取消 / 完成
                if (isRecording) Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RecordingDot(!paused)
                        Spacer(Modifier.width(8.dp))
                        Text(if (paused) "已暂停" else "正在录音", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                            color = if (paused) MaterialTheme.colorScheme.onSurfaceVariant else Palette.danger)
                        Text("${clock(seconds)} / ${clock(need * 6.0)}", style = MaterialTheme.typography.titleSmall)
                    }
                    Bar(level, if (level < 0.25f) MaterialTheme.colorScheme.outline else Palette.ok, Modifier.fillMaxWidth(), height = 8)
                    Text(when {
                        paused -> "点「继续」接着录，暂停期间的声音不会保存"
                        quietFor > 1.5 -> "声音有点小，请靠近手机说话"
                        else -> "请自然地说话，可以读下面这句："
                    }, style = MaterialTheme.typography.bodySmall,
                        color = if (!paused && quietFor > 1.5) Palette.danger else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!paused) Text("「${PROMPTS[(clips.size + (seconds / 6).toInt()).coerceIn(0, 2)]}」", style = MaterialTheme.typography.bodyLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton({ val c = control ?: return@OutlinedButton; c.paused = !c.paused; paused = c.paused }, Modifier.weight(1f)) {
                            Icon(if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (paused) "继续" else "暂停", maxLines = 1)
                        }
                        Button({ control?.finish = true }, Modifier.weight(1f), enabled = seconds >= 5) { Text("完成", maxLines = 1) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Hint(if (seconds < 5) "至少录 5 秒才能保存" else "「完成」保存已录的整段", Modifier.weight(1f))
                        TextButton({ cancelled = true; recording?.cancel() }) { Text("放弃这次录音", maxLines = 1) }
                    }
                } else if (allowMic && clips.size < 3) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button({
                        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) record()
                        else permission.launch(Manifest.permission.RECORD_AUDIO)
                    }, enabled = free) {
                        Icon(Icons.Outlined.Mic, null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (clips.isEmpty()) "开始录音" else "继续录剩下 ${need} 段")
                    }
                    TextButton({ picker.launch(arrayOf("audio/*")) }, enabled = free) { Text("选择音频") }
                }
                if (task.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(task, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // 已存的段：试听、删掉重录
                if (clips.isNotEmpty()) SettingsGroup {
                    clips.forEachIndexed { index, bytes ->
                        if (index > 0) RowDivider()
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.CheckCircle, null, tint = Palette.ok, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("第 ${index + 1} 段 · ${(bytes.size - 44) / 32000} 秒", Modifier.weight(1f))
                            TextButton({ play(index) }, enabled = free || playing == index) { Text(if (playing == index) "停止" else "试听") }
                            if (allowMic || sample == null) TextButton({
                                release()
                                clips = clips.filterIndexed { i, _ -> i != index }
                                error = ""; notice = ""
                            }, enabled = free) { Text("删除") }
                        }
                    }
                }
                if (notice.isNotEmpty()) Text(notice, color = Palette.ok, style = MaterialTheme.typography.bodyMedium)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                Hint("请确认已取得本人同意。注册后，服务端会保存姓名和这几段录音，用于识别；可随时在声纹管理里删除。")
            }
        }, confirmButton = {
            TextButton(::submit, enabled = free && name.isNotBlank() && clips.size == 3) { Text("确认注册") }
        }, dismissButton = { TextButton(onDismiss, enabled = free) { Text("取消") } })
}
