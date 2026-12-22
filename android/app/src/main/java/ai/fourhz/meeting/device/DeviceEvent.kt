package ai.fourhz.meeting.device

/** 设备侧发生、上层可能要响应的事件（会议联动、按键录音策略在 service 层订阅）。 */
internal sealed interface DeviceEvent {
    /** 设备开始录音（App 控制或用户按键都会产生）。 */
    data class RecordingStarted(val file: String?) : DeviceEvent
    /** 设备停止录音；[file] 是刚结束的那段录音，可据此取回。 */
    data class RecordingStopped(val file: String?) : DeviceEvent
    /** 链路意外断开；[asleep] 为 true 表示设备休眠或离开范围（链路超时）。 */
    data class Dropped(val asleep: Boolean) : DeviceEvent
    /** 用户移除了这台设备（它排队中的取回不会再有机会完成）。 */
    data class Forgotten(val address: String) : DeviceEvent
}
