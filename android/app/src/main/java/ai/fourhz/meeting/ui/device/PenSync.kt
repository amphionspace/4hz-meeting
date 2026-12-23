package ai.fourhz.meeting.ui.device

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import ai.fourhz.meeting.device.Link
import ai.fourhz.meeting.device.RecorderMode
import ai.fourhz.meeting.service.SyncPhase
import ai.fourhz.meeting.ui.Banner
import ai.fourhz.meeting.ui.Tone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource

/** 首页底栏上方的一行说明：这次「开始会议」会用什么录。 */
@Composable
internal fun recordingSource(app: MeetingApp): String? {
    val device by app.devices.state.collectAsState()
    val name = device.device?.label?.substringBefore(" · ") ?: stringResource(R.string.pen_default_short)
    return when (device.link) {
        is Link.Connected -> stringResource(R.string.pen_source_connected, name)
        is Link.Waiting -> if ((device.link as Link.Waiting).others.isNotEmpty()) stringResource(R.string.pen_source_waiting_many)
            else stringResource(R.string.pen_source_waiting, name)
        is Link.Connecting -> stringResource(R.string.pen_source_connecting, name)
        Link.Idle -> null
    }
}

/** 首页的背贴状态：在背贴上按键开始的录音、正在同步的录音（取回 → 转写）、同步失败可重试。 */
@Composable
internal fun PenSyncBanners(app: MeetingApp) {
    val pen by app.penMeetings.state.collectAsState()
    val device by app.devices.state.collectAsState()
    val recorder = device.recorder
    pen.notice?.let { Banner(stringResource(R.string.pen_notice_not_started), stringResource(R.string.pen_action_got_it), { app.penMeetings.clearNotice() }, tone = Tone.ERROR) }
    pen.live?.takeIf { it.hidden }?.let { live ->
        Banner(stringResource(if (live.stopping) R.string.pen_live_stopping else R.string.pen_live_recording, live.title), stringResource(R.string.pen_action_back_to_meeting), { app.penMeetings.show() }, tone = Tone.BRAND)
    }
    if (pen.live == null && device.connected && recorder != null && recorder.mode != RecorderMode.IDLE) {
        Banner(stringResource(if (recorder.mode == RecorderMode.PAUSED) R.string.pen_device_paused else R.string.pen_device_recording),
            stringResource(R.string.pen_action_as_meeting), { app.penMeetings.begin() }, tone = Tone.BRAND)
    }
    for (sync in pen.syncs) {
        if (sync.fromLive && sync.phase != SyncPhase.TRANSCRIBING) continue // 会议页在显示
        when (sync.phase) {
            SyncPhase.QUEUED -> {
                // 录音在别的背贴上时写明是哪一台
                val label = device.known.firstOrNull { it.address == sync.address }?.label
                val here = device.connected && device.device?.address == sync.address
                Banner(when {
                    here -> stringResource(R.string.pen_sync_queued, sync.title)
                    device.known.size > 1 && label != null -> stringResource(R.string.pen_sync_queued_named, sync.title, label)
                    else -> stringResource(R.string.pen_sync_queued_press, sync.title)
                }, tone = Tone.BRAND)
            }
            SyncPhase.DOWNLOADING -> Banner(stringResource(R.string.pen_sync_downloading, sync.title) + "${sync.progress?.let { " ${(it * 100).toInt()}%" }.orEmpty()}", tone = Tone.BRAND)
            SyncPhase.WAITING_TRANSCRIBE -> Banner(stringResource(R.string.pen_sync_waiting, sync.title), tone = Tone.BRAND)
            SyncPhase.TRANSCRIBING -> Unit // 导入转写页在显示
            SyncPhase.FAILED -> Banner(stringResource(if (sync.failure == ai.fourhz.meeting.service.SyncFailure.TRANSCRIBE) R.string.pen_sync_transcribe_failed else R.string.pen_sync_fetch_failed, sync.title),
                stringResource(R.string.pen_action_retry), { app.penMeetings.retry(sync.id) }, tone = Tone.ERROR)
        }
    }
}
