package ai.fourhz.meeting.device.aipen

import ai.fourhz.meeting.device.Candidate
import kotlinx.coroutines.channels.Channel

/**
 * 与一台背贴的帧级链路：连接、串行命令、接收列表/音频数据包。真机由 [AiPenTransport]（GATT）实现，
 * 调试包里另有模拟背贴，二者对上层发出同样的字节帧，会话、编解码和界面不区分。
 */
internal interface PenLink {
    interface Listener {
        /** 设备主动上报或应答里带的录音状态。 */
        fun onStatus(status: PenStatus)
        /** 链路断开；[code] 是系统断开码（8 = 链路超时，设备休眠或离开范围）。 */
        fun onDisconnected(code: Int)
        /** 录音中设备约每秒 11 次推送的电平（0..1）。 */
        fun onLevel(level: Float) {}
    }

    val mtu: Int
    /** 没有命令或传输占用链路。 */
    val idle: Boolean
    /** 最近一次收到任何通知的时刻（elapsedRealtime 毫秒）。 */
    val lastActivity: Long

    /** [waitForWake]：设备休眠不广播时挂起等待，唤醒后自动连上，不设超时。 */
    suspend fun open(waitForWake: Boolean)
    suspend fun command(code: Int, data: ByteArray = byteArrayOf(), reply: Boolean = true, wait: Long = 2200L): ByteArray?
    suspend fun <T> receive(code: Int, data: ByteArray, read: suspend (Channel<ByteArray>) -> T): T
    /** 断开；[cancel] 非空时先通知设备停止推送该文件。 */
    fun close(cancel: PenFile? = null)
}

/** 发现与建立链路：真机是 BLE 扫描（[AiPenScanner]），调试包可换成模拟背贴。 */
internal interface PenRadio {
    /** 蓝牙可用（已打开）。 */
    val available: Boolean
    /** 开始扫描；不可用返回 false，缺权限抛 [SecurityException]。 */
    fun start(onFound: (Candidate) -> Unit, onFailed: () -> Unit): Boolean
    fun stop()
    /** 已扫描到或已保存的设备的链路工厂（调用后尚未连接）；蓝牙不可用返回 null。 */
    fun connector(address: String, log: FrameLog): ((PenLink.Listener) -> PenLink)?
}
