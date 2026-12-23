package ai.fourhz.meeting.ui

import androidx.compose.ui.res.stringResource
import ai.fourhz.meeting.i18n.tr
import ai.fourhz.meeting.i18n.Speakers
import ai.fourhz.meeting.R
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight

import ai.fourhz.meeting.service.LiveState
import ai.fourhz.meeting.service.MeetingController
import ai.fourhz.meeting.service.Phase
import ai.fourhz.meeting.service.Transcribing
import ai.fourhz.meeting.stream.Line
import ai.fourhz.meeting.stream.MeetingReducer
import ai.fourhz.meeting.stream.Notice
import ai.fourhz.meeting.stream.Speaker
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import android.os.SystemClock
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.fourhz.meeting.service.MeetingService

/** 会议中 / 导入转写中 / 收尾：转写占主要空间，录音状态固定在顶部。 */
@Composable
fun LiveScreen(live: LiveState, readySeconds: Double, settings: ai.fourhz.meeting.data.Settings) {
    val context = LocalContext.current
    val snap = live.snapshot
    var confirmEnd by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var hintClosed by remember { mutableStateOf(false) }
    var pickingInput by remember { mutableStateOf(false) }
    val names = live.matchedNames + live.names
    val speakers = snap?.speakers.orEmpty()
    // 原始名字（可能是「说话人N」标记）用于存储和比较；显示时按当前语言换成「说话人 N / Speaker N」
    fun rawName(s: Speaker) = names[s.id]?.takeIf { it.isNotBlank() } ?: s.displayName()
    fun name(s: Speaker) = Speakers.display(rawName(s), s.label)
    // 查看方式：对话（按时间）/ 分人（竖屏一人一页，宽屏一人一栏）
    var byPerson by remember { mutableStateOf(settings.transcriptByPerson) }
    val wide = isWideLayout()
    // 暂稿放在底部「正在说」，转写列表只放定稿；刚定稿的先在「正在说」停一下再进列表
    val allLines = snap?.lines.orEmpty()
    val board = remember { SpeakingBoard() }
    var tick by remember { mutableStateOf(0) }
    // 转写停了（断开太久、服务中断）就不会再定稿：暂稿放回列表，不一直挂在「正在说」
    val streaming = live.transcribing == Transcribing.ON || live.transcribing == Transcribing.RECONNECTING
    val speaking = remember(allLines, tick, streaming) { if (streaming) board.update(allLines, SystemClock.uptimeMillis()) else emptyList() }
    LaunchedEffect(speaking) { board.nextChange()?.let { delay((it - SystemClock.uptimeMillis()).coerceAtLeast(16)); tick++ } }
    val held = if (streaming) board.holding() else emptySet()
    val lines = if (streaming) allLines.filter { !SpeakingBoard.draft(it) && it.key !in held } else allLines
    val unclaimedColor = MaterialTheme.colorScheme.outline
    val groups = groupByPerson(lines, { it.speakerId }, speakers.map { Triple(it.id, name(it), Palette.speaker(it.label)) }, unclaimedColor)
    val pager = androidx.compose.foundation.pager.rememberPagerState { groups.size }
    val pagerScope = rememberCoroutineScope()
    // 有新的人加入时，保持停在原来那个人的页上
    var pageId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pager.currentPage) { pageId = groups.getOrNull(pager.currentPage)?.id }
    LaunchedEffect(groups.map { it.id }) { val i = groups.indexOfFirst { it.id == pageId }; if (i >= 0 && i != pager.currentPage) pager.scrollToPage(i) }
    val tabs = byPerson && !wide
    val compact = isShortLayout()

    BackHandler(enabled = live.phase == Phase.LIVE) { leaving = true }

    if (live.phase == Phase.FINISHING) { FinishingScreen(live); return }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        StatusBar(live, onEnd = { confirmEnd = true }, onInput = { pickingInput = true })
        // 顶部状态区下方的提示统一用 Banner：错误（转写中断、密钥无效）> 警告 > 信息
        transcribingNote(live)?.let { Banner(it, tone = transcribingTone(live)) }
        live.inputNotice?.let { Banner(it, stringResource(R.string.live_got_it), MeetingController::clearInputNotice) }
        snap?.notices?.let { n ->
            if (Notice.SERVICE_ERROR in n) Banner(stringResource(R.string.live_speaker_update_failed))
        }
        if (live.voiceError) Banner(stringResource(R.string.live_voice_match_failed), tone = Tone.BRAND)
        if (speakers.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) { LazyRow(Modifier.weight(1f).padding(vertical = 6.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(speakers, key = { it.id }) { s ->
                // 分人竖屏时名字就是页签：点别人切页，点当前这个人打开改名 / 合并
                val selected = tabs && groups.getOrNull(pager.currentPage)?.id == s.id
                SpeakerChip(s, name(s), readySeconds, selected) {
                    val i = groups.indexOfFirst { it.id == s.id }
                    if (tabs && !selected && i >= 0) pagerScope.launch { pager.animateScrollToPage(i) } else sheet = s.id
                }
            }
            if (tabs) groups.lastOrNull()?.takeIf { it.id == UNCLAIMED_GROUP }?.let { g ->
                item(key = "unclaimed") { PersonPill(g.name, g.color, g.items.size, pager.currentPage == groups.lastIndex, { pagerScope.launch { pager.animateScrollToPage(groups.lastIndex) } }) }
            }
        }
            // 横屏手机：切换按钮放在名字行末尾，不单占一行
            if (compact && groups.size >= 2) Box(Modifier.padding(end = 12.dp)) { ViewSwitch(byPerson) { byPerson = it; settings.transcriptByPerson = it } }
        }
        val transcribing = live.transcribing == Transcribing.ON || live.transcribing == Transcribing.CONNECTING || live.transcribing == Transcribing.RECONNECTING
        if (!hintClosed && transcribing && speakers.none { it.enrolled })
            Banner(stringResource(R.string.live_ready_hint, readySeconds.toInt()), stringResource(R.string.live_got_it), { hintClosed = true }, tone = Tone.BRAND)
        if (groups.size >= 2 && !compact) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 2.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(when { !byPerson -> R.string.live_view_by_time; wide -> R.string.live_view_columns; else -> R.string.live_view_pages }),
                Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            ViewSwitch(byPerson) { byPerson = it; settings.transcriptByPerson = it }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val empty = stringResource(if (transcribing) R.string.live_empty_transcribing else R.string.live_empty_audio_only)
        // 所有识别出的文字都在列表里：没分到人的按段一行（「未确认说话人 · 识别中」），文字原地更新，分到人后让位
        if (byPerson && groups.size >= 2) ByPersonContent(groups, pager, live = true, Modifier.weight(1f), itemKey = { it.key }, tail = { it.text },
            onHeader = { g -> if (g.id != UNCLAIMED_GROUP) sheet = g.id }) { line -> LineRow(line, line.speakerId?.let { id -> speakers.firstOrNull { it.id == id } }, ::name, showName = false) }
        else Transcript(lines, speakers.associateBy { it.id }, ::name, Modifier.weight(1f), empty)
        SpeakingNow(speaking, speakers.associateBy { it.id }, ::name, compact)
    }

    if (pickingInput) InputDeviceDialog(settings, onDismiss = { pickingInput = false }) { MeetingController.selectInput(it) }
    if (confirmEnd) AlertDialog(onDismissRequest = { confirmEnd = false },
        title = { Text(stringResource(if (live.imported) R.string.live_stop_import_title else R.string.live_end_title)) },
        text = { Text(stringResource(if (live.imported) R.string.live_stop_import_text else R.string.live_end_text)) },
        confirmButton = { TextButton({ confirmEnd = false; MeetingService.stop(context) }) { Text(stringResource(if (live.imported) R.string.live_stop else R.string.live_end)) } },
        dismissButton = { TextButton({ confirmEnd = false }) { Text(stringResource(if (live.imported) R.string.live_keep_transcribing else R.string.live_keep_recording)) } })
    if (leaving) AlertDialog(onDismissRequest = { leaving = false },
        title = { Text(stringResource(if (live.imported) R.string.live_importing else R.string.live_still_recording)) },
        text = { Text(stringResource(R.string.live_leave_text)) },
        confirmButton = { TextButton({ leaving = false; (context as Activity).moveTaskToBack(true) }) { Text(stringResource(R.string.live_continue_background)) } },
        dismissButton = { Row {
            TextButton({ leaving = false; confirmEnd = true }) { Text(stringResource(if (live.imported) R.string.live_stop else R.string.live_end_meeting)) }
            TextButton({ leaving = false }) { Text(stringResource(R.string.app_cancel)) }
        } })
    sheet?.let { id -> speakers.firstOrNull { it.id == id }?.let { s -> SpeakerSheet(s, rawName(s), speakers.filter { it.id != id }, ::name, readySeconds, settings) { sheet = null } } ?: run { sheet = null } }
}

private fun transcribingNote(live: LiveState): String? = when (live.transcribing) {
    Transcribing.CONNECTING, Transcribing.ON -> null
    Transcribing.RECONNECTING -> tr(R.string.live_reconnecting)
    Transcribing.PAUSED_NETWORK -> tr(R.string.live_paused_network)
    Transcribing.SERVICE_DOWN -> tr(R.string.live_service_down)
    Transcribing.AUTH_FAILED -> tr(R.string.live_auth_failed)
    Transcribing.AUDIO_ONLY -> tr(R.string.live_audio_only)
}

/** 网络暂停是警告（会自己恢复），服务中断和密钥无效是错误。 */
internal fun transcribingTone(live: LiveState): Tone = when (live.transcribing) {
    Transcribing.SERVICE_DOWN, Transcribing.AUTH_FAILED -> Tone.ERROR
    else -> Tone.WARN
}

@Composable
private fun StatusBar(live: LiveState, onEnd: () -> Unit, onInput: () -> Unit) {
    val pulse by rememberInfiniteTransition(label = "rec").animateFloat(1f, 0.35f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "dot")
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).alpha(if (live.imported) 1f else pulse).clip(CircleShape).background(Palette.recording))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            val state = stringResource(when {
                live.imported -> R.string.live_state_importing
                live.transcribing == Transcribing.ON || live.transcribing == Transcribing.CONNECTING || live.transcribing == Transcribing.RECONNECTING -> R.string.live_state_recording
                else -> R.string.live_state_audio_only
            })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text(MeetingReducer.clock(live.elapsed) + (live.total?.let { " / " + MeetingReducer.clock(it) } ?: ""), color = Palette.recording, style = MaterialTheme.typography.titleMedium)
                if (live.transcribing == Transcribing.CONNECTING) Text(stringResource(R.string.live_connecting), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            live.input?.let { input ->
                Text(stringResource(R.string.live_input, input), Modifier.clip(ControlShape).clickable(onClick = onInput).heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(end = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            live.total?.let { total ->
                val left = ((total - live.elapsed) / 60).toInt().coerceAtLeast(0)
                LinearProgressIndicator(progress = { (live.elapsed / total).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
                Text(if (left < 1) stringResource(R.string.live_less_than_minute) else stringResource(R.string.live_minutes_left, left), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Button(onEnd, Modifier.heightIn(min = 48.dp), colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Palette.danger, contentColor = Palette.paper)) { Text(stringResource(if (live.imported) R.string.live_stop else R.string.live_end_meeting)) }
    }
}

@Composable
private fun SpeakerChip(s: Speaker, name: String, readySeconds: Double, selected: Boolean = false, onClick: () -> Unit) {
    val color = Palette.speaker(s.label)
    Row(Modifier.clip(PillShape).background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).border(1.dp, MaterialTheme.colorScheme.outlineVariant, PillShape)
        .clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = IntrinsicWidthLimit))
        Spacer(Modifier.width(6.dp))
        when {
            !s.enrolled -> {
                CircularProgressIndicator(progress = { (s.progress / readySeconds).toFloat().coerceIn(0f, 1f) }, Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.live_progress, s.progress.coerceAtMost(readySeconds), readySeconds.toInt()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> Text("✓", color = Palette.ok)
        }
    }
}

private val IntrinsicWidthLimit = 96.dp

/** 转写区：按时间排序，自动跟随最新；用户上滑后停止跟随，出现「回到最新」。 */
@Composable
private fun Transcript(lines: List<Line>, speakers: Map<String, Speaker>, name: (Speaker) -> String, modifier: Modifier, empty: String) {
    FollowingList(lines.size, lines.lastOrNull()?.text, live = true, focus = null, modifier.fillMaxWidth(), empty) {
        for (line in lines) item(key = line.key) { Box(Modifier.animateItem()) { LineRow(line, line.speakerId?.let(speakers::get), name) } }
    }
}

@Composable
fun LineRow(line: Line, speaker: Speaker?, name: (Speaker) -> String, showName: Boolean = true) {
    val color = speaker?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.outline
    Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(PillShape).background(if (line.preliminary) color.copy(alpha = 0.4f) else color))
        Spacer(Modifier.width(10.dp))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 分人视图里每页 / 每栏只有一个人，不重复写名字，只留时间和状态
                if (showName) Text(if (speaker == null) stringResource(R.string.speaker_unassigned) else name(speaker), style = MaterialTheme.typography.labelLarge, color = if (speaker == null) MaterialTheme.colorScheme.onSurfaceVariant else color)
                if (line.start != Double.MAX_VALUE) { if (showName) Spacer(Modifier.width(8.dp)); Text(MeetingReducer.clock(line.start), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (line.preliminary) { Spacer(Modifier.width(6.dp)); StatusTag(stringResource(R.string.live_tentative)) }
                else if (speaker == null && line.partial) { Spacer(Modifier.width(6.dp)); StatusTag(stringResource(R.string.live_recognizing)) }
            }
            Spacer(Modifier.height(2.dp))
            if (line.failed) Text(stringResource(R.string.live_line_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else Text(line.text, style = MaterialTheme.typography.bodyLarge, color = if (line.partial || line.preliminary) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** 说话人面板：改名（只在本机）、注册声纹、合并到别人。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeakerSheet(s: Speaker, current: String, others: List<Speaker>, name: (Speaker) -> String, readySeconds: Double, settings: ai.fourhz.meeting.data.Settings, onDismiss: () -> Unit) {
    var registering by remember(s.id) { mutableStateOf(false) }
    var auto by remember(s.id) { mutableStateOf(false) }
    // current 是原始名字；输入框和标题用显示名，没改动时保存仍用原始值，不把「Speaker N」存进去
    val shown = Speakers.display(current, s.label)
    var newName by remember(s.id) { mutableStateOf(shown) }
    val typed = if (newName.trim() == shown) current else newName
    val canRegister = settings.supportsVoices && settings.configured
    var alsoRegister by remember(s.id) { mutableStateOf(settings.nameRegisters) }
    if (registering) RegisterVoice(settings, (if (auto) typed.trim() else current).takeUnless { it == "说话人${s.label}" }.orEmpty(), sample = {
        MeetingController.registrationSamples(s.id)
    }, allowMic = false, auto = auto, onDismiss = { registering = false; auto = false }) {
        MeetingController.rename(s.id, it.name)
        onDismiss()
    }
    var mergeInto by remember { mutableStateOf<Speaker?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(Palette.speaker(s.label)))
                Spacer(Modifier.width(8.dp))
                Text(shown, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (s.enrolled) R.string.live_enrolled else R.string.live_enrolling), color = if (s.enrolled) Palette.ok else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!s.enrolled) {
                Text(stringResource(R.string.live_need_more, (readySeconds - s.progress).coerceAtLeast(0.1)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            if (canRegister) TextButton({ auto = false; registering = true }) { Text(stringResource(R.string.live_register_voice)) }
            OutlinedTextField(newName, { newName = it.take(20) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.live_name)) }, singleLine = true,
                trailingIcon = { TextButton(enabled = newName.isNotBlank() && (newName != shown || (canRegister && alsoRegister)), onClick = {
                    MeetingController.rename(s.id, typed)
                    if (canRegister) settings.nameRegisters = alsoRegister
                    if (canRegister && alsoRegister) { auto = true; registering = true } else onDismiss()
                }) { Text(stringResource(R.string.live_save)) } })
            if (canRegister) Row(Modifier.fillMaxWidth().clickable { alsoRegister = !alsoRegister }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Checkbox(alsoRegister, { alsoRegister = it })
                Column {
                    Text(stringResource(R.string.live_also_register))
                    Text(stringResource(R.string.live_also_register_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (others.any { it.enrolled }) {
                Text(stringResource(R.string.live_same_person), style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(others.filter { it.enrolled }, key = { it.id }) { o ->
                        OutlinedButton({ mergeInto = o }) { Box(Modifier.size(8.dp).clip(CircleShape).background(Palette.speaker(o.label))); Spacer(Modifier.width(6.dp)); Text(name(o)) }
                    }
                }
            }
        }
    }
    mergeInto?.let { o ->
        AlertDialog(onDismissRequest = { mergeInto = null }, title = { Text(stringResource(R.string.live_merge_title, shown, name(o))) },
            text = { Text(stringResource(R.string.live_merge_text, name(o))) },
            confirmButton = { TextButton({ MeetingController.merge(s.id, o.id); mergeInto = null; onDismiss() }) { Text(stringResource(R.string.live_merge)) } },
            dismissButton = { TextButton({ mergeInto = null }) { Text(stringResource(R.string.app_cancel)) } })
    }
}

@Composable
private fun FinishingScreen(live: LiveState) {
    val pending = live.snapshot?.pendingTargets
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.live_ended), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.live_recording_saved, MeetingReducer.clock(live.elapsed)), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Card {
            Step(stringResource(R.string.live_step_save), stringResource(R.string.live_step_saved), StepState.DONE)
            Step(stringResource(R.string.live_step_finalize), if (pending != null && pending > 0) stringResource(R.string.live_segments_left, pending) else stringResource(R.string.live_almost_done), StepState.ACTIVE, last = live.summaryPlan == null)
            live.summaryPlan?.let { Step(stringResource(R.string.live_step_summary), stringResource(R.string.live_summary_detail, it), StepState.WAITING, last = true) }
            if (live.canSkipWait) TextButton(MeetingController::skipWaiting, Modifier.padding(start = 26.dp)) { Text(stringResource(R.string.live_skip_wait)) }
        }
    }
}
