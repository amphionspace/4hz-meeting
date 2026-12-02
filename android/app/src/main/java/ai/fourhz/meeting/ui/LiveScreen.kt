package ai.fourhz.meeting.ui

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
    val names = live.names
    val speakers = snap?.speakers.orEmpty()
    fun name(s: Speaker) = names[s.id]?.takeIf { it.isNotBlank() } ?: s.displayName()

    BackHandler(enabled = live.phase == Phase.LIVE) { leaving = true }

    if (live.phase == Phase.FINISHING) { FinishingScreen(live); return }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        StatusBar(live, onEnd = { confirmEnd = true }, onInput = { pickingInput = true })
        transcribingNote(live)?.let { Banner(it) }
        live.inputNotice?.let { Banner(it, "知道了", MeetingController::clearInputNotice) }
        snap?.notices?.let { n ->
            if (Notice.LLM_UNAVAILABLE in n) Text("自动认名字暂时不可用，转写不受影响", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (speakers.isNotEmpty()) LazyRow(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(speakers, key = { it.id }) { s -> SpeakerChip(s, name(s), readySeconds) { sheet = s.id } }
        }
        val transcribing = live.transcribing == Transcribing.ON || live.transcribing == Transcribing.CONNECTING
        if (!hintClosed && transcribing && speakers.none { it.enrolled }) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("每个人说满约 ${readySeconds.toInt()} 秒清晰的话后，才会开始按人出文字。", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ hintClosed = true }) { Text("知道了") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        // 不分人的实时结果会频繁改写、撤回，不插进列表，放在底部固定的「正在听」区域
        val all = snap?.lines.orEmpty()
        Transcript(all.filterNot { it.speakerId == null && it.partial }, speakers.associateBy { it.id }, ::name, Modifier.weight(1f),
            empty = if (transcribing) "说话后文字会出现在这里" else "这场只录音，会后可以在详情里重新转写")
        if (transcribing) Listening(all.lastOrNull { it.speakerId == null && it.partial }?.text)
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
    sheet?.let { id -> speakers.firstOrNull { it.id == id }?.let { s -> SpeakerSheet(s, name(s), speakers.filter { it.id != id }, ::name, readySeconds, s.suspectId?.let { live.knownNames[it] }) { sheet = null } } ?: run { sheet = null } }
}

private fun transcribingNote(live: LiveState): String? = when (live.transcribing) {
    Transcribing.CONNECTING, Transcribing.ON -> null
    Transcribing.PAUSED_NETWORK -> "网络不稳，转写已暂停，录音继续保存"
    Transcribing.SERVICE_DOWN -> "转写中断（网络或服务问题），录音继续保存；会后可以重新转写"
    Transcribing.AUTH_FAILED -> "API Key 无效，这场只录音；会后到设置里修改后可以重新转写"
    Transcribing.AUDIO_ONLY -> "没连上转写服务，这场只录音；会后可以重新转写"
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
                live.transcribing == Transcribing.ON || live.transcribing == Transcribing.CONNECTING -> "录音中"
                else -> "只录音"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(state, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text(MeetingReducer.clock(live.elapsed) + (live.total?.let { " / " + MeetingReducer.clock(it) } ?: ""), color = Palette.recording, style = MaterialTheme.typography.titleMedium)
                if (live.transcribing == Transcribing.CONNECTING) Text("  · 正在连接", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            live.input?.let { input ->
                Text("收音：$input  ›", Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onInput).padding(vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            live.total?.let { total ->
                val left = ((total - live.elapsed) / 60).toInt().coerceAtLeast(0)
                LinearProgressIndicator(progress = { (live.elapsed / total).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
                Text(if (left < 1) "还要不到 1 分钟" else "还要约 $left 分钟", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Button(onEnd, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Palette.danger)) { Text(if (live.imported) "停止" else "结束会议") }
    }
}

@Composable
private fun SpeakerChip(s: Speaker, name: String, readySeconds: Double, onClick: () -> Unit) {
    val color = Palette.speaker(s.label)
    val suspect = s.suspectId != null && s.knownId == null
    Row(Modifier.clip(RoundedCornerShape(50)).border(if (suspect) 2.dp else 1.dp, if (suspect) color else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(50))
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = IntrinsicWidthLimit))
        Spacer(Modifier.width(6.dp))
        when {
            !s.enrolled -> {
                CircularProgressIndicator(progress = { (s.progress / readySeconds).toFloat().coerceIn(0f, 1f) }, Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(" %.1f/%d 秒".format(s.progress.coerceAtMost(readySeconds), readySeconds.toInt()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            suspect -> Text("? 待确认", style = MaterialTheme.typography.bodySmall, color = color)
            else -> Text("✓", color = Palette.ok)
        }
    }
}

private val IntrinsicWidthLimit = 96.dp

/** 转写区：按时间排序，自动跟随最新；用户上滑后停止跟随，出现「回到最新」。 */
@Composable
private fun Transcript(lines: List<Line>, speakers: Map<String, Speaker>, name: (Speaker) -> String, modifier: Modifier, empty: String) {
    val list = rememberLazyListState()
    var follow by remember { mutableStateOf(true) }
    val atEnd by remember { derivedStateOf { val info = list.layoutInfo; info.visibleItemsInfo.lastOrNull()?.index?.let { it >= info.totalItemsCount - 1 } ?: true } }
    LaunchedEffect(list.isScrollInProgress, atEnd) { if (list.isScrollInProgress) follow = atEnd else if (atEnd) follow = true }
    LaunchedEffect(lines.size) { if (follow && lines.isNotEmpty()) list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }
    LaunchedEffect(lines.lastOrNull()?.text) { if (follow && lines.isNotEmpty() && !list.isScrollInProgress) list.scrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }
    Box(modifier.fillMaxWidth()) {
        if (lines.isEmpty()) Text(empty, Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var lastMinute = -1L
            for (line in lines) {
                val minute = if (line.start == Double.MAX_VALUE) lastMinute else (line.start / 60).toLong()
                if (minute != lastMinute && line.start != Double.MAX_VALUE) { lastMinute = minute; item(key = "m$minute") { Text(MeetingReducer.clock(minute * 60.0), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                item(key = line.key) { Box(Modifier.animateItem()) { LineRow(line, line.speakerId?.let(speakers::get), name) } }
            }
        }
        if (!follow && lines.isNotEmpty()) SmallFloatingActionButton(onClick = { follow = true }, Modifier.align(Alignment.BottomEnd).padding(16.dp)) { Text("↓ 回到最新", Modifier.padding(horizontal = 12.dp)) }
    }
}

@Composable
fun LineRow(line: Line, speaker: Speaker?, name: (Speaker) -> String) {
    val color = speaker?.let { Palette.speaker(it.label) } ?: MaterialTheme.colorScheme.outline
    Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(if (line.preliminary) color.copy(alpha = 0.4f) else color))
        Spacer(Modifier.width(10.dp))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (speaker == null) "未确认说话人" else name(speaker), style = MaterialTheme.typography.labelLarge, color = if (speaker == null) MaterialTheme.colorScheme.onSurfaceVariant else color)
                if (line.preliminary) { Spacer(Modifier.width(6.dp)); StatusTag("待确认") }
                if (line.start != Double.MAX_VALUE) { Spacer(Modifier.width(8.dp)); Text(MeetingReducer.clock(line.start), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Spacer(Modifier.height(2.dp))
            if (line.failed) Text("这段没有识别出来", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else Text(line.text, style = MaterialTheme.typography.bodyLarge, color = if (line.partial || line.preliminary) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        }
    }
}

/**
 * 底部固定的「正在听」：显示还没分到人的实时文字。高度固定，不推动列表；碎片（不到 2 个字）不显示；
 * 文字被撤回后再保留 1.5 秒，避免一闪而过。
 */
@Composable
private fun Listening(text: String?) {
    var shown by remember { mutableStateOf("") }
    LaunchedEffect(text) {
        val t = text?.trim().orEmpty()
        if (t.count { it.isLetterOrDigit() } >= 2) shown = t
        else { kotlinx.coroutines.delay(1500); shown = "" }
    }
    val pulse by rememberInfiniteTransition(label = "listen").animateFloat(1f, 0.3f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "dot")
    Row(Modifier.fillMaxWidth().height(64.dp).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).alpha(if (shown.isEmpty()) 1f else pulse).clip(CircleShape).background(if (shown.isEmpty()) MaterialTheme.colorScheme.outline else Palette.recording))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("正在听", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.animation.Crossfade(shown, label = "listen-text") { t ->
                Text(t.ifEmpty { "等待有人说话…" }.let { if (it.length > 40) "…" + it.takeLast(40) else it }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 说话人面板：改名（只在本机）、疑似确认、合并到别人。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeakerSheet(s: Speaker, current: String, others: List<Speaker>, name: (Speaker) -> String, readySeconds: Double, suspectName: String?, onDismiss: () -> Unit) {
    var newName by remember(s.id) { mutableStateOf(current) }
    var mergeInto by remember { mutableStateOf<Speaker?>(null) }
    var answered by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(Palette.speaker(s.label)))
                Spacer(Modifier.width(8.dp))
                Text(current, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.width(8.dp))
                Text(if (s.enrolled) "✓ 已注册" else "注册中", color = if (s.enrolled) Palette.ok else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!s.enrolled) {
                Text("还需要约 %.1f 秒清晰的话".format((readySeconds - s.progress).coerceAtLeast(0.1)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            if (s.suspectId != null && s.knownId == null) {
                Text(if (suspectName != null) "这是不是「$suspectName」？" else "这可能是你之前记住的某个人，是同一个人吗？")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !answered, onClick = { answered = true; MeetingController.confirmKnown(s.id, s.suspectId, true) }) { Text(if (answered) "正在确认…" else "是，就是他") }
                    OutlinedButton(enabled = !answered, onClick = { answered = true; MeetingController.confirmKnown(s.id, s.suspectId, false) }) { Text("不是") }
                }
            }
            OutlinedTextField(newName, { newName = it.take(20) }, Modifier.fillMaxWidth(), label = { Text("名字") }, singleLine = true,
                trailingIcon = { TextButton(enabled = newName.isNotBlank() && newName != current, onClick = { MeetingController.rename(s.id, newName); onDismiss() }) { Text("保存") } })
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
