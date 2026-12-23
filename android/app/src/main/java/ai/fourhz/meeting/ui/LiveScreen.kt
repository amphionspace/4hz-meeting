package ai.fourhz.meeting.ui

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
    fun name(s: Speaker) = names[s.id]?.takeIf { it.isNotBlank() } ?: s.displayName()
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
        live.inputNotice?.let { Banner(it, "知道了", MeetingController::clearInputNotice) }
        snap?.notices?.let { n ->
            if (Notice.SERVICE_ERROR in n) Banner("说话人信息更新失败，请核对姓名和发言归属")
        }
        if (live.voiceError) Banner("部分声纹比对失败，可在会后核对姓名", tone = Tone.BRAND)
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
            Banner("每个人说满约 ${readySeconds.toInt()} 秒清晰的话后，才会开始按人出文字。", "知道了", { hintClosed = true }, tone = Tone.BRAND)
        if (groups.size >= 2 && !compact) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 2.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(when { !byPerson -> "按时间显示所有人的话"; wide -> "每人一栏，点名字可以改名或合并"; else -> "左右滑动切换人，再点一次名字可以改名或合并" },
                Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            ViewSwitch(byPerson) { byPerson = it; settings.transcriptByPerson = it }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val empty = if (transcribing) "说完一句后会出现在这里" else "这场只录音，会后可以在详情里重新转写"
        // 所有识别出的文字都在列表里：没分到人的按段一行（「未确认说话人 · 识别中」），文字原地更新，分到人后让位
        if (byPerson && groups.size >= 2) ByPersonContent(groups, pager, live = true, Modifier.weight(1f), itemKey = { it.key }, tail = { it.text },
            onHeader = { g -> if (g.id != UNCLAIMED_GROUP) sheet = g.id }) { line -> LineRow(line, line.speakerId?.let { id -> speakers.firstOrNull { it.id == id } }, ::name, showName = false) }
        else Transcript(lines, speakers.associateBy { it.id }, ::name, Modifier.weight(1f), empty)
        SpeakingNow(speaking, speakers.associateBy { it.id }, ::name, compact)
    }

    if (pickingInput) InputDeviceDialog(settings, onDismiss = { pickingInput = false }) { MeetingController.selectInput(it) }
    if (confirmEnd) AlertDialog(onDismissRequest = { confirmEnd = false },
        title = { Text(if (live.imported) "停止导入转写？" else "结束会议？") },
        text = { Text(if (live.imported) "已转写的部分会保存，这场会标为「转写不完整」。" else "录音会立即停止并保存，之后整理最后几句话。") },
        confirmButton = { TextButton({ confirmEnd = false; MeetingService.stop(context) }) { Text(if (live.imported) "停止" else "结束") } },
        dismissButton = { TextButton({ confirmEnd = false }) { Text(if (live.imported) "继续转写" else "继续录") } })
    if (leaving) AlertDialog(onDismissRequest = { leaving = false },
        title = { Text(if (live.imported) "正在导入转写" else "会议还在录音") },
        text = { Text("可以退到后台继续，通知栏能看到进度，也能从那里结束。") },
        confirmButton = { TextButton({ leaving = false; (context as Activity).moveTaskToBack(true) }) { Text("后台继续") } },
        dismissButton = { Row {
            TextButton({ leaving = false; confirmEnd = true }) { Text(if (live.imported) "停止" else "结束会议") }
            TextButton({ leaving = false }) { Text("取消") }
        } })
    sheet?.let { id -> speakers.firstOrNull { it.id == id }?.let { s -> SpeakerSheet(s, name(s), speakers.filter { it.id != id }, ::name, readySeconds, settings) { sheet = null } } ?: run { sheet = null } }
}

private fun transcribingNote(live: LiveState): String? = when (live.transcribing) {
    Transcribing.CONNECTING, Transcribing.ON -> null
    Transcribing.RECONNECTING -> "网络断了，正在重新连接；录音继续保存，连上后接着转写"
    Transcribing.PAUSED_NETWORK -> "网络断开太久，转写已停止，录音继续保存；会后可以重新转写"
    Transcribing.SERVICE_DOWN -> "转写中断（网络或服务问题），录音继续保存；会后可以重新转写"
    Transcribing.AUTH_FAILED -> "服务密钥无效，这场只录音；会后到设置里修改后可以重新转写"
    Transcribing.AUDIO_ONLY -> "没连上转写服务，这场只录音；会后可以重新转写"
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
            val state = when {
                live.imported -> "导入转写中"
                live.transcribing == Transcribing.ON || live.transcribing == Transcribing.CONNECTING || live.transcribing == Transcribing.RECONNECTING -> "录音中"
                else -> "只录音"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text(MeetingReducer.clock(live.elapsed) + (live.total?.let { " / " + MeetingReducer.clock(it) } ?: ""), color = Palette.recording, style = MaterialTheme.typography.titleMedium)
                if (live.transcribing == Transcribing.CONNECTING) Text("  · 正在连接", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            live.input?.let { input ->
                Text("收音：$input  ›", Modifier.clip(ControlShape).clickable(onClick = onInput).heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(end = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            live.total?.let { total ->
                val left = ((total - live.elapsed) / 60).toInt().coerceAtLeast(0)
                LinearProgressIndicator(progress = { (live.elapsed / total).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
                Text(if (left < 1) "还要不到 1 分钟" else "还要约 $left 分钟", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Button(onEnd, Modifier.heightIn(min = 48.dp), colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Palette.danger, contentColor = Palette.paper)) { Text(if (live.imported) "停止" else "结束会议") }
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
                Text(" %.1f/%d 秒".format(s.progress.coerceAtMost(readySeconds), readySeconds.toInt()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                if (showName) Text(if (speaker == null) "未确认说话人" else name(speaker), style = MaterialTheme.typography.labelLarge, color = if (speaker == null) MaterialTheme.colorScheme.onSurfaceVariant else color)
                if (line.start != Double.MAX_VALUE) { if (showName) Spacer(Modifier.width(8.dp)); Text(MeetingReducer.clock(line.start), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (line.preliminary) { Spacer(Modifier.width(6.dp)); StatusTag("待确认") }
                else if (speaker == null && line.partial) { Spacer(Modifier.width(6.dp)); StatusTag("识别中") }
            }
            Spacer(Modifier.height(2.dp))
            if (line.failed) Text("这段没有识别出来", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    var newName by remember(s.id) { mutableStateOf(current) }
    val canRegister = settings.supportsVoices && settings.configured
    var alsoRegister by remember(s.id) { mutableStateOf(settings.nameRegisters) }
    if (registering) RegisterVoice(settings, (if (auto) newName.trim() else current).takeUnless { it == "说话人${s.label}" }.orEmpty(), sample = {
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
                Text(current, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(8.dp))
                Text(if (s.enrolled) "已分人" else "正在分人", color = if (s.enrolled) Palette.ok else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!s.enrolled) {
                Text("还需要约 %.1f 秒清晰的话".format((readySeconds - s.progress).coerceAtLeast(0.1)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            if (canRegister) TextButton({ auto = false; registering = true }) { Text("注册声纹") }
            OutlinedTextField(newName, { newName = it.take(20) }, Modifier.fillMaxWidth(), label = { Text("名字") }, singleLine = true,
                trailingIcon = { TextButton(enabled = newName.isNotBlank() && (newName != current || (canRegister && alsoRegister)), onClick = {
                    MeetingController.rename(s.id, newName)
                    if (canRegister) settings.nameRegisters = alsoRegister
                    if (canRegister && alsoRegister) { auto = true; registering = true } else onDismiss()
                }) { Text("保存") } })
            if (canRegister) Row(Modifier.fillMaxWidth().clickable { alsoRegister = !alsoRegister }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Checkbox(alsoRegister, { alsoRegister = it })
                Column {
                    Text("同时存入声纹库，以后开会自动认出 TA")
                    Text("用 TA 在这场会里说的话注册，请先取得本人同意", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (others.any { it.enrolled }) {
                Text("和别人是同一个人？", style = MaterialTheme.typography.titleSmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(others.filter { it.enrolled }, key = { it.id }) { o ->
                        OutlinedButton({ mergeInto = o }) { Box(Modifier.size(8.dp).clip(CircleShape).background(Palette.speaker(o.label))); Spacer(Modifier.width(6.dp)); Text(name(o)) }
                    }
                }
            }
        }
    }
    mergeInto?.let { o ->
        AlertDialog(onDismissRequest = { mergeInto = null }, title = { Text("把「$current」并到「${name(o)}」？") },
            text = { Text("两人的话会合到「${name(o)}」名下，合并后不能撤销。") },
            confirmButton = { TextButton({ MeetingController.merge(s.id, o.id); mergeInto = null; onDismiss() }) { Text("合并") } },
            dismissButton = { TextButton({ mergeInto = null }) { Text("取消") } })
    }
}

@Composable
private fun FinishingScreen(live: LiveState) {
    val pending = live.snapshot?.pendingTargets
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("会议已结束", style = MaterialTheme.typography.headlineSmall)
        Text("${MeetingReducer.clock(live.elapsed)} · 录音已保存", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Card {
            Step("保存录音", "已保存在手机上", StepState.DONE)
            Step("整理最后几句", if (pending != null && pending > 0) "还剩 $pending 段" else "马上就好", StepState.ACTIVE, last = live.summaryPlan == null)
            live.summaryPlan?.let { Step("生成总结", "模板「$it」，完成后在详情页查看", StepState.WAITING, last = true) }
            if (live.canSkipWait) TextButton(MeetingController::skipWaiting, Modifier.padding(start = 26.dp)) { Text("不等了，先保存") }
        }
    }
}
