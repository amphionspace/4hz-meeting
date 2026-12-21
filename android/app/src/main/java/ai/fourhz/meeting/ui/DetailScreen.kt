package ai.fourhz.meeting.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.audio.VoiceSample
import ai.fourhz.meeting.data.IncompleteReason
import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.MeetingStatus
import ai.fourhz.meeting.data.SavedLine
import androidx.compose.ui.graphics.Color
import ai.fourhz.meeting.stream.MeetingReducer
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun reasonText(m: Meeting): String? = when (m.status) {
    MeetingStatus.COMPLETE -> null
    else -> when (m.reason) {
        IncompleteReason.NETWORK -> "网络不稳，部分时间没有转写"
        IncompleteReason.SERVICE -> "转写服务中途中断，后面的部分没有转写"
        IncompleteReason.NOT_WAITED -> "结束时没等完最后几句"
        IncompleteReason.STOPPED_IMPORT -> "导入转写时中途停止"
        IncompleteReason.INTERRUPTED -> "应用意外退出，只保留了录音"
        IncompleteReason.NOT_CONNECTED, null -> "开会时没连上转写服务，只有录音"
    }
}

/** 会议详情：回放（点一句从这句开始播）、按人筛选、改句子归属、导出、重新转写、删除。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(app: MeetingApp, id: String, remembered: Int, summaryTab: Boolean, line: Int?, summaryId: String?, onBack: () -> Unit, onRetranscribe: (Uri, String) -> Unit, onOpenSettings: () -> Unit) {
    // 会议在 IO 线程读，读的时候显示加载态；读不到（已被删除或文件损坏）给出说明和返回
    var meeting by remember(id) { mutableStateOf<Meeting?>(null) }
    var hasSummaries by remember(id) { mutableStateOf(false) }
    var loaded by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        val (found, summaries) = withContext(Dispatchers.IO) { runCatching { app.store.load(id) to app.store.summaries(id).isNotEmpty() }.getOrDefault(null to false) }
        meeting = found; hasSummaries = summaries; loaded = true
    }
    BackHandler(onBack = onBack)
    if (!loaded || meeting == null) {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TopAppBar(title = { Text(if (loaded) "会议详情" else "正在打开…") }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } })
            if (!loaded) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            else EmptyState(Icons.Outlined.WarningAmber, "这场会议打不开", "可能已经删除，或者记录文件损坏了。", tone = Tone.ERROR) {
                Button(onBack, Modifier.heightIn(min = 48.dp)) { Text("回到会议列表") }
            }
        }
        return
    }
    val m = meeting!!
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var opError by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    // 查看方式：对话（按时间）/ 分人（竖屏一人一页，宽屏一人一栏），和会中共用一个设置
    var byPerson by remember { mutableStateOf(line == null && app.settings.transcriptByPerson) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var lineAction by remember { mutableStateOf<SavedLine?>(null) }
    var moving by remember { mutableStateOf<SavedLine?>(null) }
    var naming by remember { mutableStateOf<ai.fourhz.meeting.data.SavedSpeaker?>(null) }
    var namedNote by remember { mutableStateOf<String?>(null) }
    val voicesEnabled = app.settings.supportsVoices && app.settings.configured
    var pickingVoice by remember { mutableStateOf(false) }
    var registering by remember { mutableStateOf<ai.fourhz.meeting.data.SavedSpeaker?>(null) }
    // 0 文字，1 总结：有总结或正在生成时先看总结
    var page by androidx.compose.runtime.saveable.rememberSaveable(id) { mutableStateOf(if (line != null) 0 else if (summaryId != null || summaryTab || hasSummaries) 1 else 0) }
    val summaryJob = ai.fourhz.meeting.summary.SummaryJobs.jobs.collectAsStateWithLifecycle().value[id]

    // 播放器在 IO 线程 prepare；分开「文件丢失」和「文件在但放不了」两种情况
    val audio = app.store.audio(m.id)
    var loadedPlayer by remember(m.id) { mutableStateOf<MediaPlayer?>(null) }
    var audioState by remember(m.id) { mutableStateOf(AudioState.LOADING) }
    var audioAttempt by remember(m.id) { mutableIntStateOf(0) }
    LaunchedEffect(m.id, audioAttempt) {
        if (!withContext(Dispatchers.IO) { audio.exists() }) { audioState = AudioState.MISSING; return@LaunchedEffect }
        audioState = AudioState.LOADING
        val mp = MediaPlayer()
        try {
            withContext(Dispatchers.IO) { mp.setDataSource(audio.path); mp.prepare() }
            loadedPlayer = mp; audioState = AudioState.READY
        } catch (e: kotlinx.coroutines.CancellationException) { mp.release(); throw e
        } catch (e: Exception) { mp.release(); audioState = AudioState.UNPLAYABLE }
    }
    val player = loadedPlayer
    DisposableEffect(player) { onDispose { player?.release() } }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableFloatStateOf(0f) }
    var speed by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(player, playing) { while (playing && player != null) { position = player.currentPosition / 1000f; if (!player.isPlaying) playing = false; delay(200) } }
    fun seek(seconds: Double) { player ?: return; player.seekTo((seconds * 1000).toInt()); position = seconds.toFloat(); if (!playing) { player.start(); playing = true } }

    val lines = m.lines
    val current = lines.indexOfLast { it.start <= position }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = line ?: 0)
    var selected by remember { mutableStateOf(line) }
    LaunchedEffect(player, line) {
        val target = line?.let { lines.getOrNull(it) } ?: return@LaunchedEffect
        position = target.start.toFloat()
        player?.seekTo((target.start * 1000).toLong(), MediaPlayer.SEEK_CLOSEST)
    }
    LaunchedEffect(playing) { if (playing) selected = null }
    LaunchedEffect(current, playing, byPerson) { if (playing && current >= 0 && !byPerson) list.animateScrollToItem(current) }
    // 分人：按句子在 m.lines 里的位置分组，位置也当列表的 key
    val unclaimedColor = MaterialTheme.colorScheme.outlineVariant
    val groups = remember(m) { groupByPerson(m.lines.indices.toList(), { m.lines[it].speakerId }, m.speakers.map { Triple(it.id, it.name, Palette.speaker(it.label)) }, unclaimedColor) }
    val pager = androidx.compose.foundation.pager.rememberPagerState { groups.size }
    val showSwitch = groups.size >= 2
    // 横屏手机高度不够：提示收起，切换按钮和「文字 / 总结」放一行，日期行也收起
    val compact = isShortLayout()

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        TopAppBar(title = { Text(m.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
            actions = { Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "更多操作") }
                MeetingMenu(menu, { menu = false }, onRename = { renaming = true }, onExport = { shareTranscript(context, m) }, onDelete = { deleting = true }) {
                    if (voicesEnabled && m.speakers.isNotEmpty()) DropdownMenuItem(text = { Text("注册说话人声纹") }, onClick = { menu = false; pickingVoice = true })
                    if (audioState != AudioState.MISSING) DropdownMenuItem(text = { Text("重新转写") }, onClick = { menu = false; onRetranscribe(Uri.fromFile(audio), m.title + "（重新转写）") })
                }
            } })
        if (!compact) Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(dateTimeLabel(m.createdAt) + " · " + durationLabel(m.durationSeconds) + (if (m.speakers.isNotEmpty()) " · ${m.speakers.size} 人" else ""),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (m.imported) StatusTag("导入")
        }
        var rememberedShown by remember { mutableStateOf(remembered > 0) }
        opError?.let { Banner(it, "知道了", { opError = null }, tone = Tone.ERROR) }
        namedNote?.let { Banner(it, "知道了", { namedNote = null }, ok = true) }
        if (rememberedShown) Banner("已记住 $remembered 位有名字的人，下次开会自动认出", "知道了", { rememberedShown = false }, ok = true)
        reasonText(m)?.let { Banner(it + if (audioState != AudioState.MISSING) "。可在右上角「重新转写」（需要和录音一样长的时间）" else "") }
        Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.TabRow(page, Modifier.weight(1f), containerColor = MaterialTheme.colorScheme.surface) {
            androidx.compose.material3.Tab(page == 0, { page = 0 }, text = { Text("文字 · ${m.lines.count { it.text.isNotBlank() }} 句") })
            androidx.compose.material3.Tab(page == 1, { page = 1 }, text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (summaryJob?.running == true) { androidx.compose.material3.CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp); Spacer(Modifier.width(6.dp)) }
                    Text(if (summaryJob?.running == true) "总结生成中" else "总结")
                }
            })
        }
        if (compact && page == 0 && showSwitch) Box(Modifier.padding(horizontal = 12.dp)) { ViewSwitch(byPerson) { byPerson = it; app.settings.transcriptByPerson = it } }
        }
        if (page == 1) { SummaryPane(app, m, Modifier.weight(1f), onOpenSettings, summaryId); return@Column }
        val peopleNote = if (app.settings.peopleReady) "起了名字的人下次开会会自动认出" else ""
        if (m.speakers.isNotEmpty() && !compact) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((if (byPerson && showSwitch) "长按名字可以起名字" else "长按一句话可以复制、改说话人、起名字") + if (peopleNote.isNotEmpty()) "，$peopleNote" else "",
                Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
            if (showSwitch) ViewSwitch(byPerson) { byPerson = it; app.settings.transcriptByPerson = it }
        }
        val nameOf: (PersonGroup<Int>) -> Unit = { g -> m.speakers.firstOrNull { it.id == g.id }?.let { naming = it } }
        if (byPerson && showSwitch && !isWideLayout()) PersonTabs(groups, pager, onLongClick = nameOf)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (byPerson && showSwitch) ByPersonContent(groups, pager, live = false, Modifier.weight(1f), itemKey = { it },
            focus = { g -> if (playing) g.items.indexOfLast { lines[it].start <= position }.takeIf { it >= 0 } else null },
            onHeaderLong = nameOf) { i ->
            val l = lines[i]
            SavedLineRow(l, m.speakers.firstOrNull { it.id == l.speakerId }, playing && i == current, showName = false, onClick = { seek(l.start) }, onLongClick = { lineAction = l })
        }
        else Box(Modifier.weight(1f).fillMaxWidth()) {
            if (lines.isEmpty()) Text(if (m.status == MeetingStatus.COMPLETE) "没有识别到说话" else "这场没有文字", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(lines) { i, l ->
                    SavedLineRow(l, m.speakers.firstOrNull { it.id == l.speakerId }, (i == current && playing) || i == selected, showName = true, onClick = { seek(l.start) }, onLongClick = { lineAction = l })
                }
            }
        }
        if (player != null) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.FilledIconButton({ if (playing) { player.pause(); playing = false } else { player.start(); playing = true } }) {
                Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (playing) "暂停" else "播放")
            }
            Slider(position, { selected = null; position = it; player.seekTo((it * 1000).toInt()) }, Modifier.weight(1f).padding(horizontal = 4.dp), valueRange = 0f..(player.duration / 1000f).coerceAtLeast(1f))
            Text(MeetingReducer.clock(position.toDouble()) + " / " + MeetingReducer.clock(player.duration / 1000.0), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }; runCatching { player.playbackParams = player.playbackParams.setSpeed(speed); if (!playing) player.pause() } }) { Text("${speed}x".replace(".0x", "x")) }
        } else when (audioState) {
            AudioState.LOADING -> Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).heightIn(min = 56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("正在加载录音…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AudioState.MISSING -> Banner("录音文件不在了，只能看文字", "删除这条记录", { deleting = true }, tone = Tone.WARN, modifier = Modifier.padding(bottom = 8.dp))
            else -> Banner("录音文件还在，但这台手机播放不了", "重试", { audioAttempt++ }, tone = Tone.ERROR, modifier = Modifier.padding(bottom = 8.dp))
        }
    }

    if (pickingVoice) ChoiceDialog("选择要注册的说话人", m.speakers.map { it.id to it.name }, "", { pickingVoice = false }) { speaker ->
        pickingVoice = false
        registering = m.speakers.firstOrNull { it.id == speaker }
    }
    registering?.let { sp ->
        LaunchedEffect(sp.id) { player?.pause(); playing = false }
        RegisterVoice(app.settings, sp.name.takeUnless { it == "说话人${sp.label}" }.orEmpty(), sample = {
            val pieces = VoiceSample.meeting(audio, m.lines, sp.id, maxSeconds = 18)?.let(VoiceSample::split).orEmpty()
            pieces.ifEmpty {
                val reference = app.people.enrollmentsOf(app.store.dir(id))[sp.id]?.first
                listOfNotNull(reference?.let { VoiceSample.reference(it, 5) })
            }
        }, onDismiss = { registering = null }) { voice ->
            registering = null
            val updated = m.copy(speakers = m.speakers.map { if (it.id == sp.id) it.copy(name = voice.name) else it })
            app.store.save(updated)
            meeting = updated
            namedNote = "已注册「${voice.name}」的声纹"
        }
    }
    naming?.let { sp -> RenameDialog(sp.name, onDismiss = { naming = null }) { newName ->
        naming = null
        val personId = m.personIds[sp.id]
        var linked = m.personIds
        val remember = app.settings.peopleReady
        // 人物识别关着时只改这场会议里的名字，不记住他
        if (personId != null && app.people.all().any { it.id == personId }) app.people.rename(personId, newName)
        else if (remember) linked = linked + app.people.remember(mapOf(sp.id to newName), emptyMap(), app.people.enrollmentsOf(app.store.dir(m.id)))
        val next = m.copy(speakers = m.speakers.map { if (it.id == sp.id) it.copy(name = newName) else it }, personIds = linked)
        app.store.save(next); meeting = next
        namedNote = when {
            linked[sp.id] != null -> "已记住「$newName」，下次开会自动认出"
            remember -> "已改名（这场没有他足够清晰的声音，没法记住）"
            else -> "已改名"
        }
    } }
    if (renaming) RenameDialog(m.title, onDismiss = { renaming = false }) { title ->
        renaming = false
        val next = m.copy(title = title)
        scope.launch {
            if (withContext(Dispatchers.IO) { runCatching { app.store.save(next) }.isSuccess }) meeting = next
            else opError = "没能改名，请重试"
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("删除这场会议？") }, text = { Text("「${m.title}」的录音、文字和总结都会删除，不能恢复。") },
        confirmButton = { TextButton({
            deleting = false
            player?.pause(); playing = false
            scope.launch {
                if (withContext(Dispatchers.IO) { runCatching { app.store.delete(m.id) }.getOrDefault(false) }) onBack()
                else opError = "没能删除这场会议，请重试"
            }
        }) { Text("删除会议", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text("取消") } })
    // 句子操作：底部面板，每项一行 56 dp
    lineAction?.let { l -> ModalBottomSheet(onDismissRequest = { lineAction = null }) {
        Column(Modifier.padding(bottom = 16.dp)) {
            Text(l.text, Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            SheetAction(Icons.Outlined.ContentCopy, "复制这句话") { clipboard.setText(AnnotatedString(l.text)); lineAction = null }
            if (m.speakers.size > 1) SheetAction(Icons.Outlined.SwapHoriz, "改成其他人说的") { moving = l; lineAction = null }
            m.speakers.firstOrNull { it.id == l.speakerId }?.let { sp ->
                SheetAction(Icons.Outlined.Edit, "给「${sp.name}」起名字") { naming = sp; lineAction = null }
                if (voicesEnabled) SheetAction(Icons.Outlined.RecordVoiceOver, "注册「${sp.name}」的声纹") { registering = sp; lineAction = null }
            }
        }
    } }
    moving?.let { l -> AlertDialog(onDismissRequest = { moving = null }, title = { Text("这句话是谁说的？") }, text = {
        Column { for (s in m.speakers.filter { it.id != l.speakerId }) TextButton({
            val next = m.copy(lines = m.lines.map { if (it === l) it.copy(speakerId = s.id) else it })
            app.store.save(next); meeting = next; moving = null
        }) { Box(Modifier.size(8.dp).clip(CircleShape).background(Palette.speaker(s.label))); Spacer(Modifier.width(8.dp)); Text(s.name) } }
    }, confirmButton = { TextButton({ moving = null }) { Text("取消") } }) }
}

private enum class AudioState { LOADING, READY, MISSING, UNPLAYABLE }

@Composable
private fun SheetAction(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 会后的一句话：左侧说话人色条，点了从这句开始播放，长按复制 / 改说话人 / 起名字。分人视图里不重复写名字。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SavedLineRow(l: SavedLine, s: ai.fourhz.meeting.data.SavedSpeaker?, highlighted: Boolean, showName: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val color = s?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min).clip(ControlShape)
        .background(if (highlighted) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(PillShape).background(color))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(if (showName) "${s?.name ?: "未确认说话人"}  ${MeetingReducer.clock(l.start)}" else MeetingReducer.clock(l.start),
                style = MaterialTheme.typography.labelMedium, color = if (showName) color else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(l.text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
