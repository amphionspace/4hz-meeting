package ai.fourhz.meeting.ui.device

import ai.fourhz.meeting.device.DeviceState
import ai.fourhz.meeting.device.Link
import ai.fourhz.meeting.device.Notice
import ai.fourhz.meeting.device.Problem
import ai.fourhz.meeting.device.RecordingFile
import ai.fourhz.meeting.device.Task
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/*
 * 设备状态 → 共享设备页（web/device/device-page.js）的状态 JSON。
 * 中文文案只在这里出现；字段契约见 docs/ui-redesign.md 第 8 节。
 */

internal val DeviceState.connectionText get() = when (val l = link) {
    is Link.Connected -> if (l.responsive) "已连接" else "无响应"
    is Link.Waiting -> "等待唤醒"
    is Link.Connecting -> "连接中"
    Link.Idle -> "未连接"
}

private fun Task.label() = when (this) {
    Task.CONNECT -> "正在连接背贴"
    Task.REFRESH -> "正在读取状态"
    Task.START -> "正在开始录音"
    Task.STOP -> "正在停止录音"
    Task.PAUSE -> "正在暂停"
    Task.RESUME -> "正在继续录音"
    Task.LIST -> "正在读取录音列表"
    Task.DOWNLOAD -> "正在下载录音"
    Task.CONFIRM_SYNC -> "正在确认同步结果"
    Task.USB_ON -> "正在开启 USB"
    Task.USB_OFF -> "正在关闭 USB"
    Task.SAVE -> "正在保存录音"
}

private fun Problem.text() = when (this) {
    Problem.BLUETOOTH_OFF -> "无法使用蓝牙，请打开手机蓝牙后重试"
    Problem.PERMISSION -> "请允许蓝牙权限后重试"
    Problem.SCAN_FAILED -> "搜索失败，请稍后重试并检查蓝牙权限"
    Problem.NOT_FOUND -> "没有发现背贴，请唤醒设备并断开其他手机或应用后重试"
    Problem.ASLEEP -> "背贴已休眠或离开范围"
    Problem.DROPPED -> "连接已断开"
    Problem.INTERRUPTED -> "操作中断，请检查背贴电量和距离后重新连接"
    Problem.UNRESPONSIVE -> "背贴长时间无响应，已断开"
    Problem.STATUS_UNREADABLE -> "已连接，但暂时读不到录音状态，稍后会自动重试"
    Problem.LOW_BATTERY -> "背贴电量不足，请充电后再录音"
    Problem.STORAGE_FULL -> "背贴存储已满，请先下载并清理录音"
    Problem.REJECTED -> "背贴未执行操作，请重试"
    Problem.NOT_SWITCHED -> "背贴还没切换到新状态，请看背贴指示灯或刷新状态"
    Problem.LIST_INCOMPLETE -> "录音列表接收不完整，请重新读取"
    Problem.LINK_TOO_SMALL -> "蓝牙传输包太小，请重新连接后再下载"
    Problem.FILE_INVALID -> "文件名过长或录音为空，请换一条录音"
    Problem.PHONE_FULL -> "手机剩余空间不足，请清理空间后重试"
    Problem.TRANSFER_NOT_STARTED -> "背贴没有开始传输，请稍后重试"
    Problem.SYNC_UNCONFIRMED -> "文件已下载，背贴未确认关闭热点"
    Problem.USB_UNCONFIRMED -> "背贴未确认 USB 设置，请刷新状态后重试"
    Problem.SAVE_FAILED -> "保存失败，请换一个位置重试"
}

private fun Notice.text(waiting: Boolean) = buildString {
    append(problem.text())
    if (recordingContinues) append("。背贴上的录音会继续")
    if (waiting && (problem == Problem.ASLEEP || problem == Problem.DROPPED)) append("。按一下背贴按键会自动重新连接")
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
    val permission = if (Build.VERSION.SDK_INT >= 31) "附近的设备" else "位置"
    page.put("error", if (denied) "请在应用设置中允许访问$permission" else notice?.text(waiting).orEmpty())
    if (Build.VERSION.SDK_INT < 31) page.put("help", "请开启定位，唤醒背贴并靠近手机。")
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
