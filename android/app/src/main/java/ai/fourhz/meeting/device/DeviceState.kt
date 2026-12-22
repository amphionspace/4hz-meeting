package ai.fourhz.meeting.device

import android.net.Uri
import java.io.File

/**
 * 外接录音设备的对外状态：一份不可变快照，由 [DeviceManager] 独家写入，界面只读。
 * 这里不出现具体型号的协议细节，也不出现中文文案；文案在界面层由 [Problem] 映射。
 */
internal data class DeviceState(
    val link: Link = Link.Idle,
    val known: List<SavedDevice> = emptyList(),
    val scanning: Boolean = false,
    val candidates: List<Candidate> = emptyList(),
    val recorder: Recorder? = null,
    val info: DeviceInfo? = null,
    val files: List<RecordingFile>? = null,
    val operation: Operation? = null,
    val pulled: PulledRecording? = null,
    val notice: Notice? = null,
) {
    val device: SavedDevice? get() = link.device
    val connected get() = link is Link.Connected
}

internal data class SavedDevice(val address: String, val label: String)

/** 扫描到的设备；[isPen] 表示带型号名或厂商前缀，排在前面。 */
internal data class Candidate(val device: SavedDevice, val isPen: Boolean)

/** 连接链路。休眠的设备不广播，手机无法唤醒，只能 [Waiting] 等用户按键后由系统自动连上。 */
internal sealed interface Link {
    val device: SavedDevice? get() = null

    data object Idle : Link
    /** 等 [device] 唤醒；保存了多台时同时等 [others]，哪台先按键就连哪台。 */
    data class Waiting(override val device: SavedDevice, val others: List<SavedDevice> = emptyList()) : Link
    data class Connecting(override val device: SavedDevice) : Link
    /** [responsive] 为 false：链路还在，但连续几次查询没有应答（系统断开回调可能晚 20 秒以上）。 */
    data class Connected(override val device: SavedDevice, val responsive: Boolean = true) : Link
}

internal enum class RecorderMode { IDLE, RECORDING, PAUSED }

internal enum class RecorderAction(val target: RecorderMode) {
    STOP(RecorderMode.IDLE), START(RecorderMode.RECORDING), PAUSE(RecorderMode.PAUSED), RESUME(RecorderMode.RECORDING)
}

/**
 * 设备上的录音状态。[seconds] 是设备给的时长（暂停不计），[receivedAt] 是本机收到的时刻，界面据此本地走秒。
 * [switchingTo] 是已发出控制、等待设备真正进入的模式。
 */
internal data class Recorder(
    val mode: RecorderMode,
    val seconds: Int,
    val source: Int,
    val receivedAt: Long,
    val file: String? = null,
    val switchingTo: RecorderMode? = null,
)

internal data class DeviceInfo(
    val battery: Int? = null,
    val firmware: String? = null,
    val format: String? = null,
    val freeBytes: Long? = null,
    val totalBytes: Long? = null,
    val usb: Boolean? = null,
)

/** 设备上的一条录音。[time] 是录音开始的真实时刻（毫秒），设备时钟未校准时为 0。 */
internal data class RecordingFile(val name: String, val format: String, val time: Long, val seconds: Long, val size: Long)

/** 正在进行的操作；同一时刻只有一个。下载时 [file]、[progress] 有值。 */
internal data class Operation(val task: Task, val file: String? = null, val progress: Float? = null)

internal enum class Task { CONNECT, REFRESH, START, STOP, PAUSE, RESUME, LIST, DOWNLOAD, CONFIRM_SYNC, USB_ON, USB_OFF, SAVE }

/** 从设备取回到手机缓存的录音。[offset] 是有效音频在文件里的起点（跳过设备私有头）。 */
internal data class PulledRecording(
    val source: String,
    val name: String,
    val size: Long,
    val file: File,
    val playable: Boolean,
    val offset: Long,
    val saved: Uri? = null,
)

/** 需要告诉用户的问题。[recordingContinues]：断开时设备正在录音，录音会在设备上继续。 */
internal data class Notice(val problem: Problem, val recordingContinues: Boolean = false)

internal enum class Problem {
    BLUETOOTH_OFF, PERMISSION, SCAN_FAILED, NOT_FOUND,
    ASLEEP, DROPPED, INTERRUPTED, UNRESPONSIVE, STATUS_UNREADABLE,
    LOW_BATTERY, STORAGE_FULL, REJECTED, NOT_SWITCHED,
    LIST_INCOMPLETE, LINK_TOO_SMALL, FILE_INVALID, PHONE_FULL, TRANSFER_NOT_STARTED, SYNC_UNCONFIRMED,
    USB_UNCONFIRMED, SAVE_FAILED,
}
