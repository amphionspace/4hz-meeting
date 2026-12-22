package ai.fourhz.meeting.ui.device

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.device.Link
import ai.fourhz.meeting.device.RecorderMode
import ai.fourhz.meeting.service.SyncPhase
import ai.fourhz.meeting.ui.Banner
import ai.fourhz.meeting.ui.Tone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/** 首页底栏上方的一行说明：这次「开始会议」会用什么录。 */
@Composable
internal fun recordingSource(app: MeetingApp): String? {
    val device by app.devices.state.collectAsState()
    val name = device.device?.label?.substringBefore(" · ") ?: "背贴"
    return when (device.link) {
        is Link.Connected -> "$name 已连接，将用背贴录音"
        is Link.Waiting -> if ((device.link as Link.Waiting).others.isNotEmpty()) "背贴未唤醒：按一下任意一台背贴的按键即可用它录音，否则用手机录音"
            else "$name 未唤醒：按一下背贴按键即可用背贴录音，否则用手机录音"
        is Link.Connecting -> "正在连接 $name"
        Link.Idle -> null
    }
}

/** 首页的背贴状态：在背贴上按键开始的录音、正在同步的录音（取回 → 转写）、同步失败可重试。 */
@Composable
internal fun PenSyncBanners(app: MeetingApp) {
    val pen by app.penMeetings.state.collectAsState()
    val device by app.devices.state.collectAsState()
    val recorder = device.recorder
    pen.notice?.let { Banner("背贴没有开始录音，请检查背贴电量和存储空间后再试", "知道了", { app.penMeetings.clearNotice() }, tone = Tone.ERROR) }
    pen.live?.takeIf { it.hidden }?.let { live ->
        Banner(if (live.stopping) "「${live.title}」正在结束，等背贴连上" else "「${live.title}」背贴录音中", "回到会议", { app.penMeetings.show() }, tone = Tone.BRAND)
    }
    if (pen.live == null && device.connected && recorder != null && recorder.mode != RecorderMode.IDLE) {
        Banner(if (recorder.mode == RecorderMode.PAUSED) "背贴上的录音已暂停" else "背贴正在录音（在背贴上开始的）",
            "作为会议", { app.penMeetings.begin() }, tone = Tone.BRAND)
    }
    for (sync in pen.syncs) {
        if (sync.fromLive && sync.phase != SyncPhase.TRANSCRIBING) continue // 会议页在显示
        when (sync.phase) {
            SyncPhase.QUEUED -> {
                // 录音在别的背贴上时写明是哪一台
                val label = device.known.firstOrNull { it.address == sync.address }?.label
                val here = device.connected && device.device?.address == sync.address
                Banner("「${sync.title}」等待从背贴取回" + when {
                    here -> ""
                    device.known.size > 1 && label != null -> "，按一下「$label」的按键继续"
                    else -> "，按一下背贴按键继续"
                }, tone = Tone.BRAND)
            }
            SyncPhase.DOWNLOADING -> Banner("正在从背贴取回「${sync.title}」${sync.progress?.let { " ${(it * 100).toInt()}%" }.orEmpty()}", tone = Tone.BRAND)
            SyncPhase.WAITING_TRANSCRIBE -> Banner("「${sync.title}」已取回，当前转写结束后自动开始", tone = Tone.BRAND)
            SyncPhase.TRANSCRIBING -> Unit // 导入转写页在显示
            SyncPhase.FAILED -> Banner(if (sync.failure == ai.fourhz.meeting.service.SyncFailure.TRANSCRIBE) "「${sync.title}」已取回，没能开始转写" else "「${sync.title}」没能从背贴取回",
                "重试", { app.penMeetings.retry(sync.id) }, tone = Tone.ERROR)
        }
    }
}
