package ai.fourhz.meeting.ui.device

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import ai.fourhz.meeting.device.Link
import ai.fourhz.meeting.device.RecorderMode
import ai.fourhz.meeting.service.SyncPhase
import ai.fourhz.meeting.stream.MeetingReducer
import ai.fourhz.meeting.ui.Banner
import ai.fourhz.meeting.ui.Card
import ai.fourhz.meeting.ui.Gap
import ai.fourhz.meeting.ui.Hint
import ai.fourhz.meeting.ui.Palette
import ai.fourhz.meeting.ui.Tone
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * 用背贴录音的会议页。背贴不能边录边传音频，这里不出实时文字：显示背贴计时、电平和控制；
 * 结束后接着显示取回进度，取回完成交给导入转写（ImportScreen 接管）。
 */
@Composable
internal fun PenMeetingScreen(app: MeetingApp) {
    val pen by app.penMeetings.state.collectAsState()
    val device by app.devices.state.collectAsState()
    val level by app.devices.level.collectAsState()
    val live = pen.live
    val handoff = pen.handoff
    // 保存了多台背贴时，连着的可能不是这场会议用的那台：只显示会议那台的状态
    val penAddress = live?.address ?: handoff?.address
    val ours = penAddress == null || device.device?.address == penAddress
    val penLabel = device.known.firstOrNull { it.address == penAddress }?.label ?: device.device?.label?.takeIf { ours }
    val connected = device.link is Link.Connected && ours
    // 断开后设备层没有录音状态了，但背贴还在录：沿用最后一次读到的状态继续走秒。
    var lastRecorder by remember { mutableStateOf(device.recorder?.takeIf { ours }) }
    LaunchedEffect(device.recorder) { device.recorder?.takeIf { ours }?.let { lastRecorder = it } }
    val recorder = device.recorder?.takeIf { ours } ?: lastRecorder?.takeIf { live?.recorded == true }
    val busy = device.operation != null || recorder?.switchingTo != null
    var confirmEnd by remember { mutableStateOf(false) }
    // 返回 = 先回首页：录音在背贴上继续、取回在后台继续，首页可以回来。
    BackHandler(enabled = true) { app.penMeetings.hide() }

    // 本地走秒：录音中按背贴给的时长 + 收到后经过的时间；暂停时停住。
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(500); now = System.currentTimeMillis() } }
    val seconds = recorder?.let { r ->
        if (r.mode == RecorderMode.RECORDING) r.seconds + ((now - r.receivedAt) / 1000).toInt() else r.seconds
    } ?: live?.takeIf { it.recorded }?.let { ((now - it.startedAt) / 1000).toInt().coerceAtLeast(0) } ?: 0 // 还没读到会议那台的状态：按开始时间估
    val paused = recorder?.mode == RecorderMode.PAUSED

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
        Gap(12)
        Text(live?.title ?: handoff?.title.orEmpty(), style = MaterialTheme.typography.titleLarge, maxLines = 2)
        Hint(penLabel?.let { stringResource(R.string.pen_meeting_using, it) } ?: stringResource(R.string.pen_meeting_using_default))
        Gap(12)
        // 连着别的背贴时手机不会去等会议那台（同一时间只连一台）：给一个切回的按钮
        if (live != null && device.connected && !ours) Banner(
            stringResource(R.string.pen_meeting_other_connected, device.device?.label.orEmpty(),
                penLabel?.let { stringResource(R.string.pen_meeting_named, it) } ?: stringResource(R.string.pen_meeting_another)),
            stringResource(R.string.pen_meeting_switch_back), { app.devices.disconnect(); app.devices.awaitKnown() }, tone = Tone.WARN, inset = 0)
        else if (live != null && !connected) Banner(when {
            live.stopping -> stringResource(R.string.pen_meeting_stopping_offline)
            !live.recorded -> stringResource(R.string.pen_meeting_waiting_start)
            device.link is Link.Waiting -> stringResource(R.string.pen_meeting_dropped)
            else -> stringResource(R.string.pen_meeting_offline)
        }, tone = Tone.WARN, inset = 0)

        if (live != null) {
            Card {
                val pulse by rememberInfiniteTransition(label = "rec").animateFloat(1f, 0.35f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "dot")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).alpha(if (paused || live.stopping) 1f else pulse).clip(CircleShape)
                        .background(if (paused) MaterialTheme.colorScheme.outline else Palette.recording))
                    Spacer(Modifier.width(8.dp))
                    Text(when {
                        live.stopping -> stringResource(R.string.pen_meeting_ending)
                        !live.recorded -> stringResource(R.string.pen_meeting_starting)
                        paused -> stringResource(R.string.pen_meeting_paused)
                        else -> stringResource(R.string.pen_meeting_recording)
                    }, fontWeight = FontWeight.SemiBold)
                }
                Gap(8)
                Text(MeetingReducer.clock(seconds.toDouble()), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    fontSize = 48.sp, fontWeight = FontWeight.Light, color = if (paused) MaterialTheme.colorScheme.onSurfaceVariant else Palette.recording)
                Gap(8)
                LevelMeter(if (paused || !connected) 0f else level)
                Gap(16)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton({ if (paused) app.penMeetings.resume() else app.penMeetings.pause() }, Modifier.weight(1f).heightIn(min = 48.dp),
                        enabled = connected && !busy && live.recorded && !live.stopping) { Text(stringResource(if (paused) R.string.pen_action_resume else R.string.pen_action_pause)) }
                    // 断开时也能结束：重连后补发停止
                    Button({ confirmEnd = true }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !live.stopping,
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.danger, contentColor = Palette.paper)) { Text(stringResource(R.string.pen_action_end_meeting)) }
                }
            }
            Gap(12)
            Hint(stringResource(R.string.pen_meeting_hint))
            Gap(4)
            TextButton({ app.penMeetings.hide() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pen_meeting_hide)) }
        } else if (handoff != null) {
            Card {
                when (handoff.phase) {
                    SyncPhase.FAILED -> {
                        val fetch = handoff.failure != ai.fourhz.meeting.service.SyncFailure.TRANSCRIBE
                        Text(stringResource(if (fetch) R.string.pen_fetch_failed else R.string.pen_transcribe_failed), fontWeight = FontWeight.SemiBold)
                        Hint(stringResource(if (fetch) R.string.pen_fetch_failed_hint else R.string.pen_transcribe_failed_hint))
                        Gap(12)
                        Button({ app.penMeetings.retry(handoff.id) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.pen_action_retry)) }
                    }
                    SyncPhase.WAITING_TRANSCRIBE -> {
                        Text(stringResource(R.string.pen_waiting_transcribe), fontWeight = FontWeight.SemiBold)
                        Hint(stringResource(R.string.pen_waiting_transcribe_hint))
                    }
                    else -> {
                        val progress = handoff.progress
                        Text(stringResource(if (handoff.phase == SyncPhase.DOWNLOADING) R.string.pen_downloading else R.string.pen_preparing), fontWeight = FontWeight.SemiBold)
                        Gap(8)
                        if (progress != null) LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        Gap(6)
                        val left = ((1f - (progress ?: 0f)) * handoff.file.size / 30_000).toInt()
                        Hint(when {
                            progress == null -> stringResource(R.string.pen_keep_close)
                            left < 60 -> stringResource(R.string.pen_progress_seconds, (progress * 100).toInt(), left)
                            else -> stringResource(R.string.pen_progress_minutes, (progress * 100).toInt(), left / 60)
                        })
                        if (!connected) { Gap(8); Banner(stringResource(R.string.pen_disconnected_resume), tone = Tone.WARN, inset = 0) }
                    }
                }
            }
            Gap(4)
            TextButton({ app.penMeetings.hide() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pen_hide_background)) }
        }
    }

    if (confirmEnd) AlertDialog(onDismissRequest = { confirmEnd = false },
        title = { Text(stringResource(R.string.pen_end_title)) }, text = { Text(stringResource(if (connected) R.string.pen_end_body_connected else R.string.pen_end_body_offline)) },
        confirmButton = { TextButton({ confirmEnd = false; app.penMeetings.finish() }) { Text(stringResource(R.string.pen_action_end)) } },
        dismissButton = { TextButton({ confirmEnd = false }) { Text(stringResource(R.string.pen_action_keep_recording)) } })
}

@Composable
private fun LevelMeter(level: Float) {
    val shown by animateFloatAsState(level, tween(120), label = "level")
    Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(shown).clip(RoundedCornerShape(4.dp)).background(Palette.recording))
    }
}
