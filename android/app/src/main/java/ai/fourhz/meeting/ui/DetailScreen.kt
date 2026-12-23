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
import kotlinx.coroutines.flow.first

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.audio.VoiceSample
import ai.fourhz.meeting.data.IncompleteReason
import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.MeetingStatus
import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.data.TranscriptSearch
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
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
import androidx.compose.foundation.layout.windowInsetsPadding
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

/**
 * 会议详情：回放（点一句从这句开始播）、按人筛选、改句子归属、导出、重新转写、删除；
 * 会议内搜索（命中处高亮、上一处/下一处、只播这一句）。
 * [focusLine]/[initialQuery] 由跨会议搜索传入：打开后定位到这句并只播这一句。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(app: MeetingApp, id: String, summaryTab: Boolean, focusLine: Int? = null, initialQuery: String? = null, onBack: () -> Unit, onRetranscribe: (Uri, String) -> Unit, onOpenSettings: () -> Unit) {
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
    var byPerson by remember { mutableStateOf(app.settings.transcriptByPerson) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var lineAction by remember { mutableStateOf<SavedLine?>(null) }
    // 会议内搜索：只在「文字」页、按时间顺序的视图里进行
    var searching by androidx.compose.runtime.saveable.rememberSaveable(id) { mutableStateOf(initialQuery != null) }
    var query by androidx.compose.runtime.saveable.rememberSaveable(id) { mutableStateOf(initialQuery.orEmpty()) }
    val hits = remember(m, query) { TranscriptSearch.find(m.lines, query) }
    var hitAt by remember(m, query) { mutableIntStateOf(hits.indexOfFirst { it.line == focusLine }.coerceAtLeast(0)) }
    fun closeSearch() { searching = false; query = "" }
    BackHandler(enabled = searching && initialQuery == null) { closeSearch() }
    var moving by remember { mutableStateOf<SavedLine?>(null) }
    var naming by remember { mutableStateOf<ai.fourhz.meeting.data.SavedSpeaker?>(null) }
    var namedNote by remember { mutableStateOf<String?>(null) }
    val voicesEnabled = app.settings.supportsVoices && app.settings.configured
    var pickingVoice by remember { mutableStateOf(false) }
    var registering by remember { mutableStateOf<ai.fourhz.meeting.data.SavedSpeaker?>(null) }
    var autoRegister by remember { mutableStateOf(false) }
    // 0 文字，1 总结：有总结或正在生成时先看总结
    var page by androidx.compose.runtime.saveable.rememberSaveable(id) { mutableStateOf(if (summaryTab || hasSummaries) 1 else 0) }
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
    // 只播一句时播到这里就停（秒）；手动播放、拖动、点句子都会清掉
    var stopAt by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(player, playing) {
        while (playing && player != null) {
            position = player.currentPosition / 1000f
            val stop = stopAt
            if (stop != null && position >= stop) { player.pause(); playing = false; stopAt = null }
            if (!player.isPlaying) playing = false
            delay(if (stop != null) 50 else 200)
        }
    }
    fun seek(seconds: Double) { player ?: return; stopAt = null; player.seekTo((seconds * 1000).toInt()); position = seconds.toFloat(); if (!playing) { player.start(); playing = true } }
    fun segmentOf(i: Int) = player?.let { p -> m.lines.getOrNull(i)?.let { TranscriptSearch.segment(it, p.duration / 1000.0) } }
    /** 只播第 [i] 句：从句首前一点播到句尾后一点。 */
    fun playLine(i: Int) {
        val p = player ?: return
        val seg = segmentOf(i) ?: return
        p.seekTo((seg.start * 1000).toInt()); position = seg.start.toFloat(); stopAt = seg.end
        if (!playing) { p.start(); playing = true }
    }
    // 从跨会议搜索打开：录音加载好后只播命中的那句（每次打开只自动播一次）
    var autoplayed by androidx.compose.runtime.saveable.rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(player) { if (player != null && focusLine != null && !autoplayed) { autoplayed = true; playLine(focusLine) } }

    val lines = m.lines
    val current = lines.indexOfLast { it.start <= position }
    val list = rememberLazyListState()
    LaunchedEffect(current, playing, byPerson, searching) { if (playing && current >= 0 && (!byPerson || searching)) list.animateScrollToItem(current) }
    val hit = hits.getOrNull(hitAt)
    // 切到搜索时列表可能刚从「分人」换成按时间的列表，还没布局：等列表有内容再滚，并在上面留一句当上下文
    LaunchedEffect(searching, hit) {
        if (!searching || hit == null) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > hit.line }
        list.animateScrollToItem((hit.line - 1).coerceAtLeast(0))
    }
    // 分人：按句子在 m.lines 里的位置分组，位置也当列表的 key
    val unclaimedColor = MaterialTheme.colorScheme.outlineVariant
    val groups = remember(m) { groupByPerson(m.lines.indices.toList(), { m.lines[it].speakerId }, m.speakers.map { Triple(it.id, it.name, Palette.speaker(it.label)) }, unclaimedColor) }
    val pager = androidx.compose.foundation.pager.rememberPagerState { groups.size }
    val showSwitch = groups.size >= 2
    val personView = byPerson && showSwitch && !searching
    // 横屏手机高度不够：提示收起，切换按钮和「文字 / 总结」放一行，日期行也收起
    val compact = isShortLayout()

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        if (searching) SearchBar(query, { query = it }, autoFocus = initialQuery == null,
            onClose = { if (initialQuery != null) onBack() else closeSearch() })
        else TopAppBar(title = { Text(m.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
            actions = {
                if (m.lines.isNotEmpty()) IconButton({ searching = true; page = 0 }) { Icon(Icons.Outlined.Search, "搜索这场会议") }
                Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "更多操作") }
                MeetingMenu(menu, { menu = false }, onRename = { renaming = true }, onExport = { shareTranscript(context, m) }, onDelete = { deleting = true }) {
                    if (voicesEnabled && m.speakers.isNotEmpty()) DropdownMenuItem(text = { Text("注册说话人声纹") }, onClick = { menu = false; pickingVoice = true })
                    if (audioState != AudioState.MISSING) DropdownMenuItem(text = { Text("重新转写") }, onClick = { menu = false; onRetranscribe(Uri.fromFile(audio), m.title + "（重新转写）") })
                }
            } })
        if (searching) SearchStatus(query, hits, hitAt, m,
            onMove = { step -> if (hits.isNotEmpty()) hitAt = (hitAt + step).mod(hits.size) },
            canPlay = hit != null && segmentOf(hit.line) != null,
            onPlay = { hit?.let { playLine(it.line) } })
        else if (!compact) Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(dateTimeLabel(m.createdAt) + " · " + durationLabel(m.durationSeconds) + (if (m.speakers.isNotEmpty()) " · ${m.speakers.size} 人" else ""),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (m.imported) StatusTag("导入")
        }
        opError?.let { Banner(it, "知道了", { opError = null }, tone = Tone.ERROR) }
        namedNote?.let { Banner(it, "知道了", { namedNote = null }, ok = true) }
        if (!searching) reasonText(m)?.let { Banner(it + if (audioState != AudioState.MISSING) "。可在右上角「重新转写」（需要和录音一样长的时间）" else "") }
        if (!searching) Row(verticalAlignment = Alignment.CenterVertically) {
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
        if (page == 1) { SummaryPane(app, m, Modifier.weight(1f), onOpenSettings); return@Column }
        if (m.speakers.isNotEmpty() && !compact && !searching) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (byPerson && showSwitch) "长按名字可以改名字" else "长按一句话可以复制、改说话人、改名字",
                Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
            if (showSwitch) ViewSwitch(byPerson) { byPerson = it; app.settings.transcriptByPerson = it }
        }
        val nameOf: (PersonGroup<Int>) -> Unit = { g -> m.speakers.firstOrNull { it.id == g.id }?.let { naming = it } }
        if (personView && !isWideLayout()) PersonTabs(groups, pager, onLongClick = nameOf)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (personView) ByPersonContent(groups, pager, live = false, Modifier.weight(1f), itemKey = { it },
            focus = { g -> if (playing) g.items.indexOfLast { lines[it].start <= position }.takeIf { it >= 0 } else null },
            onHeaderLong = nameOf) { i ->
            val l = lines[i]
            SavedLineRow(l, m.speakers.firstOrNull { it.id == l.speakerId }, playing && i == current, showName = false, onClick = { seek(l.start) }, onLongClick = { lineAction = l })
        }
        else Box(Modifier.weight(1f).fillMaxWidth()) {
            if (lines.isEmpty()) Text(if (m.status == MeetingStatus.COMPLETE) "没有识别到说话" else "这场没有文字", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(lines) { i, l ->
                    val marks = if (searching) hits.firstOrNull { it.line == i }?.ranges.orEmpty() else emptyList()
                    SavedLineRow(l, m.speakers.firstOrNull { it.id == l.speakerId }, i == current && playing, showName = true,
                        marks = marks, focused = searching && hit?.line == i,
                        onClick = { seek(l.start) }, onLongClick = { lineAction = l })
                }
            }
        }
        if (player != null) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.FilledIconButton({ stopAt = null; if (playing) { player.pause(); playing = false } else { player.start(); playing = true } }) {
                Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, if (playing) "暂停" else "播放")
            }
            Slider(position, { position = it; stopAt = null; player.seekTo((it * 1000).toInt()) }, Modifier.weight(1f).padding(horizontal = 4.dp), valueRange = 0f..(player.duration / 1000f).coerceAtLeast(1f))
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
                val reference = app.store.enrollments(id)[sp.id]
                listOfNotNull(reference?.let { VoiceSample.reference(it, 5) })
            }
        }, auto = autoRegister, onDismiss = { registering = null; autoRegister = false }) { voice ->
            registering = null
            autoRegister = false
            val updated = m.copy(speakers = m.speakers.map { if (it.id == sp.id) it.copy(name = voice.name) else it })
            app.store.save(updated)
            meeting = updated
            namedNote = if (voice.id in app.settings.voiceSelection) "「${voice.name}」已存入声纹库，以后开会会自动认出。可在「我的 → 声纹管理」查看"
                else "「${voice.name}」已存入声纹库。识别名单已满 8 人，要自动认出 TA 请到「我的 → 声纹管理」打开开关"
        }
    }
    // 说话人改名：改这场会议里的名字；勾选时接着用这场的发言注册声纹
    naming?.let { sp -> SpeakerNameDialog(app.settings, sp.name.takeUnless { it == "说话人${sp.label}" }.orEmpty(), canRegister = voicesEnabled,
        onDismiss = { naming = null }) { newName, register ->
        naming = null
        val next = m.copy(speakers = m.speakers.map { if (it.id == sp.id) it.copy(name = newName) else it })
        app.store.save(next); meeting = next
        namedNote = "已改名"
        if (register) {
            autoRegister = true
            registering = next.speakers.first { it.id == sp.id }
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
            val index = m.lines.indexOfFirst { it === l }
            if (segmentOf(index) != null) SheetAction(Icons.Outlined.PlayArrow, "只播放这一句") { playLine(index); lineAction = null }
            SheetAction(Icons.Outlined.ContentCopy, "复制这句话") { clipboard.setText(AnnotatedString(l.text)); lineAction = null }
            if (m.speakers.size > 1) SheetAction(Icons.Outlined.SwapHoriz, "改成其他人说的") { moving = l; lineAction = null }
            m.speakers.firstOrNull { it.id == l.speakerId }?.let { sp ->
                SheetAction(Icons.Outlined.Edit, "给「${sp.name}」改名字") { naming = sp; lineAction = null }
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
private fun SavedLineRow(l: SavedLine, s: ai.fourhz.meeting.data.SavedSpeaker?, highlighted: Boolean, showName: Boolean,
                         marks: List<IntRange> = emptyList(), focused: Boolean = false, onClick: () -> Unit, onLongClick: () -> Unit) {
    val color = s?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min).clip(ControlShape)
        .background(if (highlighted) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent)
        .then(if (focused) Modifier.background(Palette.mark.copy(alpha = 0.35f)) else Modifier)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(PillShape).background(color))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(if (showName) "${s?.name ?: "未确认说话人"}  ${MeetingReducer.clock(l.start)}" else MeetingReducer.clock(l.start),
                style = MaterialTheme.typography.labelMedium, color = if (showName) color else MaterialTheme.colorScheme.onSurfaceVariant)
            if (marks.isEmpty()) Text(l.text, style = MaterialTheme.typography.bodyLarge)
            else Text(marked(l.text, marks, if (focused) Palette.markCurrent else Palette.mark), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** 给 [ranges] 处加底色。 */
internal fun marked(text: String, ranges: List<IntRange>, background: Color) = buildAnnotatedString {
    var at = 0
    for (r in ranges) {
        if (r.first < at || r.last >= text.length) continue
        append(text.substring(at, r.first))
        withStyle(SpanStyle(background = background, color = Palette.ink, fontWeight = FontWeight.SemiBold)) { append(text.substring(r)) }
        at = r.last + 1
    }
    append(text.substring(at))
}

/**
 * 搜索时替换标题栏：返回 + 圆角输入框（放大镜、占位、清空）。
 * 高度和状态栏留白与 TopAppBar 一致；结果随输入实时更新，键盘「搜索」只收起键盘。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchBar(query: String, onQuery: (String) -> Unit, placeholder: String = "搜索这场会议的文字", autoFocus: Boolean = true, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    Row(Modifier.fillMaxWidth().windowInsetsPadding(androidx.compose.material3.TopAppBarDefaults.windowInsets).height(64.dp)
        .padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClose) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "关闭搜索") }
        Row(Modifier.weight(1f).height(48.dp).clip(PillShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable { runCatching { focus.requestFocus() }; keyboard?.show() }
            .padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                androidx.compose.foundation.text.BasicTextField(query, onQuery, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { keyboard?.hide() }))
            }
            if (query.isNotEmpty()) IconButton({ onQuery(""); runCatching { focus.requestFocus() } }) { Icon(Icons.Outlined.Close, "清空") }
        }
    }
    if (autoFocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** 会议内搜索的结果行：第几处、谁在几分几秒说的、上一处/下一处、只播这一句。 */
@Composable
private fun SearchStatus(query: String, hits: List<TranscriptSearch.Hit>, at: Int, m: Meeting, onMove: (Int) -> Unit, canPlay: Boolean, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val hit = hits.getOrNull(at)
        val text = when {
            query.isBlank() -> "输入要找的话"
            hit == null -> "没有找到「${query.trim()}」"
            else -> m.lines[hit.line].let { l -> "第 ${at + 1} / ${hits.size} 处 · ${m.speakerName(l.speakerId)} ${MeetingReducer.clock(l.start)}" }
        }
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (hits.size > 1) {
            IconButton({ onMove(-1) }) { Icon(Icons.Outlined.KeyboardArrowUp, "上一处") }
            IconButton({ onMove(1) }) { Icon(Icons.Outlined.KeyboardArrowDown, "下一处") }
        }
        if (hit != null) TextButton(onPlay, enabled = canPlay) {
            Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("播放这句")
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
