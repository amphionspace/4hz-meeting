package ai.fourhz.meeting.ui.device

import ai.fourhz.meeting.MeetingApp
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
        Hint(penLabel?.let { "用 $it 录音" } ?: "用录音背贴录音")
        Gap(12)
        // 连着别的背贴时手机不会去等会议那台（同一时间只连一台）：给一个切回的按钮
        if (live != null && device.connected && !ours) Banner(
            "现在连着的是另一台背贴（${device.device?.label}），这场会议用的是${penLabel?.let { "「$it」" } ?: "另一台"}。切回后按一下它的按键，连上后接着控制和取回。",
            "切回会议背贴", { app.devices.disconnect(); app.devices.awaitKnown() }, tone = Tone.WARN, inset = 0)
        else if (live != null && !connected) Banner(when {
            live.stopping -> "背贴未连接。背贴重新连上后会自动停止录音并取回；也可以直接按背贴按键结束。"
            !live.recorded -> "正在等背贴连接，按一下背贴按键唤醒。"
            device.link is Link.Waiting -> "背贴暂时断开，录音会在背贴上继续。靠近手机后会自动重新连接。"
            else -> "背贴未连接，录音会在背贴上继续。"
        }, tone = Tone.WARN, inset = 0)

        if (live != null) {
            Card {
                val pulse by rememberInfiniteTransition(label = "rec").animateFloat(1f, 0.35f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "dot")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).alpha(if (paused || live.stopping) 1f else pulse).clip(CircleShape)
                        .background(if (paused) MaterialTheme.colorScheme.outline else Palette.recording))
                    Spacer(Modifier.width(8.dp))
                    Text(when {
                        live.stopping -> "正在结束…"
                        !live.recorded -> "正在开始…"
                        paused -> "已暂停"
                        else -> "背贴录音中"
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
                        enabled = connected && !busy && live.recorded && !live.stopping) { Text(if (paused) "继续" else "暂停") }
                    // 断开时也能结束：重连后补发停止
                    Button({ confirmEnd = true }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !live.stopping,
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.danger, contentColor = Palette.paper)) { Text("结束会议") }
                }
            }
            Gap(12)
            Hint("背贴录音不出实时文字。结束后会自动从背贴取回录音并转写，不用操作背贴。")
            Gap(4)
            TextButton({ app.penMeetings.hide() }, Modifier.heightIn(min = 48.dp)) { Text("先回首页，录音继续") }
        } else if (handoff != null) {
            Card {
                when (handoff.phase) {
                    SyncPhase.FAILED -> {
                        val fetch = handoff.failure != ai.fourhz.meeting.service.SyncFailure.TRANSCRIBE
                        Text(if (fetch) "没能从背贴取回录音" else "录音已取回，但没能开始转写", fontWeight = FontWeight.SemiBold)
                        Hint(if (fetch) "录音仍保存在背贴上。请靠近手机后重试。" else "录音已保存在手机上，重试不用再从背贴取回。")
                        Gap(12)
                        Button({ app.penMeetings.retry(handoff.id) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("重试") }
                    }
                    SyncPhase.WAITING_TRANSCRIBE -> {
                        Text("录音已取回，等待转写", fontWeight = FontWeight.SemiBold)
                        Hint("正在进行的会议或导入结束后自动开始。")
                    }
                    else -> {
                        val progress = handoff.progress
                        Text(if (handoff.phase == SyncPhase.DOWNLOADING) "正在从背贴取回录音" else "准备取回录音", fontWeight = FontWeight.SemiBold)
                        Gap(8)
                        if (progress != null) LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        Gap(6)
                        val left = ((1f - (progress ?: 0f)) * handoff.file.size / 30_000).toInt()
                        Hint(if (progress == null) "请保持背贴在手机旁边" else "${(progress * 100).toInt()}% · 还要约 ${if (left < 60) "$left 秒" else "${left / 60} 分钟"}，请保持背贴在手机旁边")
                        if (!connected) { Gap(8); Banner("背贴已断开，按一下背贴按键后会继续取回", tone = Tone.WARN, inset = 0) }
                    }
                }
            }
            Gap(4)
            TextButton({ app.penMeetings.hide() }, Modifier.heightIn(min = 48.dp)) { Text("回到首页，后台继续") }
        }
    }

    if (confirmEnd) AlertDialog(onDismissRequest = { confirmEnd = false },
        title = { Text("结束会议？") }, text = { Text(if (connected) "背贴会停止录音，然后自动取回录音并转写。" else "背贴重新连上后会停止录音，然后自动取回并转写。") },
        confirmButton = { TextButton({ confirmEnd = false; app.penMeetings.finish() }) { Text("结束") } },
        dismissButton = { TextButton({ confirmEnd = false }) { Text("继续录音") } })
}

@Composable
private fun LevelMeter(level: Float) {
    val shown by animateFloatAsState(level, tween(120), label = "level")
    Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(shown).clip(RoundedCornerShape(4.dp)).background(Palette.recording))
    }
}
