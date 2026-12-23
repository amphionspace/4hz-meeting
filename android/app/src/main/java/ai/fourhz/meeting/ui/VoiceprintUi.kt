package ai.fourhz.meeting.ui

import androidx.compose.foundation.layout.heightIn

import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.tr
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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

private fun Exception.feedback() = (this as? VoiceError)?.message ?: tr(R.string.voice_error_request)

@Composable
fun VoicePicker(settings: Settings) {
    var open by remember { mutableStateOf(false) }
    val count = settings.voiceSelection.size
    TextButton({ open = true }) { Text(if (count == 0) stringResource(R.string.voice_picker) else pluralStringResource(R.plurals.voice_picker_count, count, count)) }
    if (open) {
        fun close() {
            open = false
        }
        AlertDialog(onDismissRequest = ::close, title = { Text(stringResource(R.string.voice_picker_title)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceLibrary(settings, manage = false)
            }
        }, confirmButton = { TextButton(::close) { Text(stringResource(R.string.voice_done)) } })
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
    val context = LocalContext.current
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
        Hint(stringResource(R.string.voice_library_intro))
        Button({ registering = true }, Modifier.fillMaxWidth(), enabled = !busy) {
            Icon(Icons.Outlined.Add, null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.voice_register))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.voice_selected_count, selected.size, Voiceprints.MAX), style = MaterialTheme.typography.titleSmall)
            Hint(stringResource(R.string.voice_selected_hint, Voiceprints.MAX))
        }
        TextButton({ refresh() }, enabled = !busy) { Text(stringResource(R.string.voice_refresh)) }
    }
    if (error.isNotEmpty()) Banner(error, stringResource(R.string.voice_retry), { refresh() }, tone = Tone.ERROR, inset = 0)
    if (notice.isNotEmpty()) Banner(notice, stringResource(R.string.voice_got_it), { notice = "" }, ok = true, inset = 0)
    val entries = voices
    when {
        entries == null && busy -> Row(Modifier.fillMaxWidth().heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.voice_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        entries == null -> Unit
        entries.isEmpty() -> SettingsGroup {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.voice_empty), style = MaterialTheme.typography.titleSmall)
                Hint(stringResource(if (manage) R.string.voice_empty_manage else R.string.voice_empty_pick))
            }
        }
        else -> {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            SettingsGroup(stringResource(R.string.voice_library_count, entries.size)) {
                entries.forEachIndexed { index, voice ->
                    if (index > 0) RowDivider()
                    val checked = voice.id in selected
                    val full = !checked && selected.size >= Voiceprints.MAX
                    val enabled = voice.usable && !busy && !full
                    fun toggle() = select(if (checked) selected - voice.id else selected + (voice.id to voice.name))
                    val toggleDesc = stringResource(R.string.voice_toggle_desc, voice.name)
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = enabled) { toggle() }.padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        VoiceAvatar(voice)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                            Text(voice.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            when {
                                !voice.usable -> Text(stringResource(R.string.voice_unusable), style = MaterialTheme.typography.bodySmall, color = Palette.danger)
                                checked -> Text(stringResource(R.string.voice_on), style = MaterialTheme.typography.bodySmall, color = Palette.ok)
                                full -> Hint(stringResource(R.string.voice_full, Voiceprints.MAX))
                                else -> Hint(stringResource(R.string.voice_off))
                            }
                        }
                        Switch(checked, { toggle() }, enabled = enabled, modifier = Modifier.semantics { contentDescription = toggleDesc })
                        if (manage) Box {
                            var menu by remember(voice.id) { mutableStateOf(false) }
                            IconButton({ menu = true }, enabled = !busy) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.voice_manage_desc, voice.name)) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.voice_rename)) }, onClick = { menu = false; rename = voice })
                                DropdownMenuItem(text = { Text(stringResource(R.string.voice_delete_voiceprint), color = Palette.danger) }, onClick = { menu = false; delete = voice })
                            }
                        } else Spacer(Modifier.width(12.dp))
                    }
                }
            }
        }
    }
    if (registering) RegisterVoice(settings, onDismiss = { registering = false }) {
        registering = false
        notice = context.getString(if (it.id in settings.voiceSelection) R.string.voice_registered_on else R.string.voice_registered_full, it.name)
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
        AlertDialog(onDismissRequest = { delete = null }, title = { Text(stringResource(R.string.voice_delete_title, voice.name)) },
            text = { Text(stringResource(R.string.voice_delete_body)) },
            confirmButton = { TextButton({
                delete = null
                notice = ""
                refresh { api.delete(voice.id) }
            }) { Text(stringResource(R.string.voice_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ delete = null }) { Text(stringResource(R.string.voice_cancel)) } })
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
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.voice_name_title)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.voice_name_label)) }, singleLine = true)
            if (canRegister) {
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { register = !register }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(register, { register = it })
                    Text(stringResource(R.string.voice_name_register))
                }
                Hint(stringResource(if (register) R.string.voice_name_register_hint else R.string.voice_name_rename_only))
            }
        }
    }, confirmButton = {
        TextButton({
            if (canRegister) settings.nameRegisters = register
            onSave(name.trim(), canRegister && register)
        }, enabled = valid) { Text(stringResource(if (canRegister && register) R.string.voice_save_register else R.string.voice_save)) }
    }, dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.voice_cancel)) } })
}

/** 注册录音时给的朗读句子，三段各一句，说别的也行。 */
private val PROMPTS = listOf(R.string.voice_prompt_1, R.string.voice_prompt_2, R.string.voice_prompt_3)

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
            else error = context.getString(R.string.voice_error_duplicate)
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
                    error = if (allowMic) context.resources.getQuantityString(R.plurals.voice_error_meeting_short_mic, 3 - clips.size, 3 - clips.size) else context.getString(R.string.voice_error_meeting_short)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? VoiceError)?.message ?: context.getString(R.string.voice_error_read)
            } finally {
                task = ""
            }
        }
    }
    LaunchedEffect(Unit) { if (sample != null) load(context.getString(R.string.voice_extracting)) { sample() } }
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
                notice = if (clips.size == 3) context.getString(R.string.voice_all_recorded) else context.getString(R.string.voice_saved_clips, got.size, 3 - clips.size)
            } catch (e: CancellationException) {
                if (cancelled) notice = context.getString(R.string.voice_cancelled)
            } catch (e: Exception) {
                error = (e as? VoiceError)?.message ?: context.getString(R.string.voice_error_mic)
            } finally {
                control = null
                recording = null
                level = 0f
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) record() else error = context.getString(R.string.voice_error_permission)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load(context.getString(R.string.voice_reading)) { VoiceSample.read(FileSource.decode(context, uri), { isActive }) {} }
    }
    fun submit() {
        if (clips.size != 3 || task.isNotEmpty() || isRecording || name.isBlank()) return
        release()
        task = context.getString(R.string.voice_registering)
        error = ""; notice = ""
        scope.launch {
            try {
                val api = Voiceprints(settings)
                val voice = withContext(Dispatchers.IO) {
                    val wanted = name.trim()
                    if (api.list().any { it.name == wanted }) throw VoiceError(context.getString(R.string.voice_error_exists, wanted))
                    val saved = api.register(wanted, clips)
                    // 回读一次，确认声纹库里真的有了
                    if (api.list().none { it.id == saved.id }) throw VoiceError(context.getString(R.string.voice_error_not_found))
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
            error = context.getString(R.string.voice_error_play)
        }
    }
    val need = 3 - clips.size
    AlertDialog(onDismissRequest = { if (free) onDismiss() }, properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.voice_register)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it.take(20) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.voice_person_name)) }, singleLine = true, enabled = free)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.voice_samples), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.voice_clip_count, clips.size), style = MaterialTheme.typography.bodySmall,
                            color = if (clips.size == 3) Palette.ok else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ClipProgress(clips.size, if (isRecording) seconds else null)
                    if (!isRecording && clips.size < 3) Hint(stringResource(R.string.voice_need_hint, need * 6))
                }
                // 录音面板：红点 + 计时 + 电平 + 朗读句子 + 暂停 / 取消 / 完成
                if (isRecording) Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RecordingDot(!paused)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (paused) R.string.voice_paused else R.string.voice_recording), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                            color = if (paused) MaterialTheme.colorScheme.onSurfaceVariant else Palette.danger)
                        Text("${clock(seconds)} / ${clock(need * 6.0)}", style = MaterialTheme.typography.titleSmall)
                    }
                    Bar(level, if (level < 0.25f) MaterialTheme.colorScheme.outline else Palette.ok, Modifier.fillMaxWidth(), height = 8)
                    Text(stringResource(when {
                        paused -> R.string.voice_paused_hint
                        quietFor > 1.5 -> R.string.voice_quiet
                        else -> R.string.voice_speak_hint
                    }), style = MaterialTheme.typography.bodySmall,
                        color = if (!paused && quietFor > 1.5) Palette.danger else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!paused) Text(stringResource(R.string.voice_quote, stringResource(PROMPTS[(clips.size + (seconds / 6).toInt()).coerceIn(0, 2)])), style = MaterialTheme.typography.bodyLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton({ val c = control ?: return@OutlinedButton; c.paused = !c.paused; paused = c.paused }, Modifier.weight(1f)) {
                            Icon(if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(if (paused) R.string.voice_resume else R.string.voice_pause), maxLines = 1)
                        }
                        Button({ control?.finish = true }, Modifier.weight(1f), enabled = seconds >= 5) { Text(stringResource(R.string.voice_done), maxLines = 1) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Hint(stringResource(if (seconds < 5) R.string.voice_min_hint else R.string.voice_finish_hint), Modifier.weight(1f))
                        TextButton({ cancelled = true; recording?.cancel() }) { Text(stringResource(R.string.voice_discard), maxLines = 1) }
                    }
                } else if (allowMic && clips.size < 3) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button({
                        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) record()
                        else permission.launch(Manifest.permission.RECORD_AUDIO)
                    }, enabled = free) {
                        Icon(Icons.Outlined.Mic, null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (clips.isEmpty()) stringResource(R.string.voice_start) else stringResource(R.string.voice_continue_n, need))
                    }
                    TextButton({ picker.launch(arrayOf("audio/*")) }, enabled = free) { Text(stringResource(R.string.voice_choose_audio)) }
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
                            Text(stringResource(R.string.voice_clip_label, index + 1, (bytes.size - 44) / 32000), Modifier.weight(1f))
                            TextButton({ play(index) }, enabled = free || playing == index) { Text(stringResource(if (playing == index) R.string.voice_stop else R.string.voice_play)) }
                            if (allowMic || sample == null) TextButton({
                                release()
                                clips = clips.filterIndexed { i, _ -> i != index }
                                error = ""; notice = ""
                            }, enabled = free) { Text(stringResource(R.string.voice_delete)) }
                        }
                    }
                }
                if (notice.isNotEmpty()) Text(notice, color = Palette.ok, style = MaterialTheme.typography.bodyMedium)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                Hint(stringResource(R.string.voice_consent))
            }
        }, confirmButton = {
            TextButton(::submit, enabled = free && name.isNotBlank() && clips.size == 3) { Text(stringResource(R.string.voice_confirm)) }
        }, dismissButton = { TextButton(onDismiss, enabled = free) { Text(stringResource(R.string.voice_cancel)) } })

}
