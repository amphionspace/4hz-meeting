package ai.fourhz.meeting.ui.device

import ai.fourhz.meeting.device.DeviceState
import ai.fourhz.meeting.device.Link
import ai.fourhz.meeting.device.Notice
import ai.fourhz.meeting.device.Problem
import ai.fourhz.meeting.device.RecordingFile
import ai.fourhz.meeting.device.Task
import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.tr
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/*
 * 设备状态 → 共享设备页（web/device/device-page.js）的状态 JSON。
 * 文案只在这里出现（按界面语言取字符串资源）；字段契约见 docs/ui-redesign.md 第 8 节。
 */

internal val DeviceState.connectionText get() = when (val l = link) {
    is Link.Connected -> if (l.responsive) tr(R.string.pen_link_connected) else tr(R.string.pen_link_unresponsive)
    is Link.Waiting -> tr(R.string.pen_link_waiting)
    is Link.Connecting -> tr(R.string.pen_link_connecting)
    Link.Idle -> tr(R.string.pen_link_idle)
}

private fun Task.label() = when (this) {
    Task.CONNECT -> tr(R.string.pen_task_connect)
    Task.REFRESH -> tr(R.string.pen_task_refresh)
    Task.START -> tr(R.string.pen_task_start)
    Task.STOP -> tr(R.string.pen_task_stop)
    Task.PAUSE -> tr(R.string.pen_task_pause)
    Task.RESUME -> tr(R.string.pen_task_resume)
    Task.LIST -> tr(R.string.pen_task_list)
    Task.DOWNLOAD -> tr(R.string.pen_task_download)
    Task.CONFIRM_SYNC -> tr(R.string.pen_task_confirm_sync)
    Task.USB_ON -> tr(R.string.pen_task_usb_on)
    Task.USB_OFF -> tr(R.string.pen_task_usb_off)
    Task.SAVE -> tr(R.string.pen_task_save)
}

private fun Problem.text() = when (this) {
    Problem.BLUETOOTH_OFF -> tr(R.string.pen_problem_bluetooth_off)
    Problem.PERMISSION -> tr(R.string.pen_problem_permission)
    Problem.SCAN_FAILED -> tr(R.string.pen_problem_scan_failed)
    Problem.NOT_FOUND -> tr(R.string.pen_problem_not_found)
    Problem.ASLEEP -> tr(R.string.pen_problem_asleep)
    Problem.DROPPED -> tr(R.string.pen_problem_dropped)
    Problem.INTERRUPTED -> tr(R.string.pen_problem_interrupted)
    Problem.UNRESPONSIVE -> tr(R.string.pen_problem_unresponsive)
    Problem.STATUS_UNREADABLE -> tr(R.string.pen_problem_status_unreadable)
    Problem.LOW_BATTERY -> tr(R.string.pen_problem_low_battery)
    Problem.STORAGE_FULL -> tr(R.string.pen_problem_storage_full)
    Problem.REJECTED -> tr(R.string.pen_problem_rejected)
    Problem.NOT_SWITCHED -> tr(R.string.pen_problem_not_switched)
    Problem.LIST_INCOMPLETE -> tr(R.string.pen_problem_list_incomplete)
    Problem.LINK_TOO_SMALL -> tr(R.string.pen_problem_link_too_small)
    Problem.FILE_INVALID -> tr(R.string.pen_problem_file_invalid)
    Problem.PHONE_FULL -> tr(R.string.pen_problem_phone_full)
    Problem.TRANSFER_NOT_STARTED -> tr(R.string.pen_problem_transfer_not_started)
    Problem.SYNC_UNCONFIRMED -> tr(R.string.pen_problem_sync_unconfirmed)
    Problem.USB_UNCONFIRMED -> tr(R.string.pen_problem_usb_unconfirmed)
    Problem.SAVE_FAILED -> tr(R.string.pen_problem_save_failed)
}

private fun Notice.text(waiting: Boolean) = buildString {
    append(problem.text())
    if (recordingContinues) append(tr(R.string.pen_notice_continues))
    if (waiting && (problem == Problem.ASLEEP || problem == Problem.DROPPED)) append(tr(R.string.pen_notice_reconnect))
}

/** [synced]：这条背贴录音是否已取回并转写过（列表上标「已转写」）。 */
internal fun DeviceState.toPageJson(denied: Boolean, configured: Boolean, penButton: String, synced: (RecordingFile) -> Boolean = { false }): String {
    fun row(id: String, label: String) = JSONObject().put("id", id).put("label", label)
    val waiting = link is Link.Waiting
    val op = operation
    val busy = op?.task?.label() ?: if (link is Link.Connecting) Task.CONNECT.label() else ""
    val page = JSONObject()
        .put("device", device?.label).put("connected", connected).put("waiting", waiting).put("scanning", scanning)
        .put("configured", configured).put("settings", denied).put("busy", busy).put("penButton", penButton)
        .put("known", JSONArray(known.map { row(it.address, it.label) }))
        // 保存了多台背贴时同时等它们唤醒
        .put("waitingFor", JSONArray((link as? Link.Waiting)?.let { w -> (listOf(w.device) + w.others).map { it.label } }.orEmpty()))
        .put("candidates", JSONArray(candidates.map { row(it.device.address, it.device.label).put("pen", it.isPen) }))
        .put("cancel", true)
        .put("responsive", (link as? Link.Connected)?.responsive ?: true)
    if (op?.task == Task.DOWNLOAD) page.put("downloading", op.file).put("progress", op.progress ?: 0f)
    val permission = if (Build.VERSION.SDK_INT >= 31) tr(R.string.pen_permission_nearby) else tr(R.string.pen_permission_location)
    page.put("error", if (denied) tr(R.string.pen_permission_error, permission) else notice?.text(waiting).orEmpty())
    if (Build.VERSION.SDK_INT < 31) page.put("help", tr(R.string.pen_help_location))
    info?.let { i ->
        i.battery?.let { page.put("battery", it) }
        i.firmware?.let { page.put("firmware", it) }
        i.format?.let { page.put("format", it) }
        i.usb?.let { page.put("usb", it) }
        if (i.totalBytes != null && i.freeBytes != null) page.put("storage", JSONObject().put("free", i.freeBytes).put("total", i.totalBytes))
    }
    recorder?.let { r ->
        r.switchingTo?.let { page.put("switching", it.ordinal) }
        page.put("status", JSONObject().put("mode", r.mode.ordinal).put("seconds", r.seconds).put("source", r.source).put("at", r.receivedAt))
    }
    files?.let { list ->
        page.put("files", JSONArray(list.map {
            JSONObject().put("name", it.name).put("format", it.format).put("time", it.time).put("seconds", it.seconds).put("size", it.size)
                .put("synced", synced(it))
        }))
    }
    pulled?.let {
        page.put("download", JSONObject().put("name", it.name).put("source", it.source).put("saved", it.saved != null).put("playable", it.playable))
    }
    return page.toString()
}
