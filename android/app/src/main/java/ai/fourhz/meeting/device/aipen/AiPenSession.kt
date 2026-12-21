package ai.fourhz.meeting.device.aipen

import ai.fourhz.meeting.device.DeviceInfo
import ai.fourhz.meeting.device.Problem
import ai.fourhz.meeting.device.RecorderAction
import ai.fourhz.meeting.device.RecorderMode
import ai.fourhz.meeting.device.RecordingFile
import ai.fourhz.meeting.device.aipen.AiPenCodec.Cmd
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 与一台 AI PEN 的一次连接：握手、状态归并、看门狗、录音控制确认、列表、下载。
 * 只返回结果和 [Problem]，不持有界面状态；状态由 [ai.fourhz.meeting.device.DeviceManager] 汇总。
 * 断开后实例作废，重连新建。
 */
internal class AiPenSession(
    private val context: Context,
    private val device: BluetoothDevice,
    private val scope: CoroutineScope,
    private val log: FrameLog,
    private val listener: Listener,
) : AiPenTransport.Listener {
    interface Listener {
        fun onStatus(status: PenStatus)
        /** 看门狗判断链路是否还有应答。 */
        fun onResponsive(responsive: Boolean)
        /** 连续多次无应答，应主动断开。 */
        fun onUnresponsive()
        fun onDropped(code: Int)
        fun onLevel(level: Float) {}
    }

    sealed interface Download {
        data class Done(val file: File, val playable: Boolean, val offset: Long, val size: Long) : Download
        data class Failed(val problem: Problem) : Download
    }

    private val transport = AiPenTransport(this, log)
    private var watchdog: Job? = null
    private var files = emptyMap<String, PenFile>()
    /** 正在下载的文件；断开时据此通知背贴停止推送。 */
    private var transfer: PenFile? = null

    /** 最近一次读到的状态（主动上报、查询应答都会更新）。 */
    @Volatile var latest: PenStatus? = null
        private set

    override fun onStatus(status: PenStatus) {
        latest = status
        listener.onStatus(status)
    }

    override fun onDisconnected(code: Int) = listener.onDropped(code)

    override fun onLevel(level: Float) = listener.onLevel(level)

    suspend fun open(waitForWake: Boolean) {
        log.event("connect ${device.address} wait=$waitForWake")
        transport.open(context, device, waitForWake)
    }

    fun close() {
        watchdog?.cancel()
        transport.close(transfer)
        transfer = null
    }

    /** 读一次状态；应答同样经 [onStatus] 归并。 */
    suspend fun queryStatus(): PenStatus? =
        transport.command(Cmd.STATUS)?.let(AiPenCodec::status)?.also(::onStatus)

    suspend fun readInfo(): DeviceInfo {
        queryStatus()
        var battery = transport.command(Cmd.BATTERY)?.let(AiPenCodec::battery)
        val firmware = transport.command(Cmd.VERSION)?.let(AiPenCodec::firmware)
        val format = transport.command(Cmd.DEVICE_ID)?.let(AiPenCodec::format)
        val capacity = transport.command(Cmd.CAPACITY)?.let(AiPenCodec::capacity)
        val usb = transport.command(Cmd.SWITCHES)?.let(AiPenCodec::usb)
        // 实测首次读电量可能为 0，稍后复读正常。
        if (battery == 0) {
            delay(800)
            battery = transport.command(Cmd.BATTERY)?.let(AiPenCodec::battery)
        }
        return DeviceInfo(battery, firmware, format, capacity?.first, capacity?.second, usb)
    }

    suspend fun syncClock() {
        val now = java.time.LocalDateTime.now()
        val data = AiPenCodec.clock(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second)
        if (transport.command(Cmd.CLOCK, data)?.singleOrNull()?.unsigned() != 1) log.event("clock sync not confirmed")
    }

    /** 固件 1.2.5 开启 USB 时不一定按文档回 A5 00，以随后 0x73 读回的实际状态为准。 */
    suspend fun setUsb(on: Boolean): Boolean? {
        transport.command(Cmd.USB, byteArrayOf(if (on) 1 else 0))
        return transport.command(Cmd.SWITCHES)?.let(AiPenCodec::usb)
    }

    /** 发出 0x80 后以背贴实际进入的模式为准：等主动上报或补查 0x07，最多约 6 秒。成功返回 null。 */
    suspend fun control(action: RecorderAction): Problem? {
        val code = action.ordinal
        val data = transport.command(Cmd.RECORD, byteArrayOf(code.toByte()), wait = 4000L)
        when (data?.takeIf { it.size >= 2 && it[0].unsigned() == code }?.get(1)?.unsigned()) {
            254 -> return Problem.LOW_BATTERY
            255 -> return Problem.STORAGE_FULL
            0 -> return Problem.REJECTED
        }
        var tries = 0
        while (latest?.recorderMode != action.target && tries < 8) {
            delay(if (tries == 0) 300L else 700L)
            queryStatus()
            tries++
        }
        return if (latest?.recorderMode == action.target) null else Problem.NOT_SWITCHED
    }

    /** 读录音列表，新的在前；接收不完整返回 null。 */
    suspend fun list(): List<RecordingFile>? {
        val directory = PenDirectory()
        val result = try {
            withTimeoutOrNull(30000L) {
                transport.receive(Cmd.LIST, byteArrayOf()) { packets ->
                    var first = true
                    while (true) {
                        val packet = withTimeoutOrNull(if (first) 4000L else 1500L) { packets.receive() } ?: break
                        if (directory.append(packet)) break
                        first = false
                    }
                    directory.files().sortedByDescending { it.timestamp }
                }
            }
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        files = result.associateBy { it.name }
        return result.map(AiPenCodec::recording)
    }

    /** 下载一条录音到 [dir]；[onProgress] 在主线程回调 0..1。传输失败抛异常（链路问题），前置条件不满足返回 [Download.Failed]。 */
    suspend fun download(name: String, dir: File, onProgress: (Float) -> Unit): Download {
        val item = files[name] ?: return Download.Failed(Problem.LIST_INCOMPLETE)
        when {
            transport.mtu < 488 -> return Download.Failed(Problem.LINK_TOO_SMALL)
            item.name.length > 233 || item.size <= 0 -> return Download.Failed(Problem.FILE_INVALID)
            dir.usableSpace < item.size -> return Download.Failed(Problem.PHONE_FULL)
        }
        val temp = File.createTempFile("pen-", ".part", dir)
        var done = false
        try {
            transfer = item
            onProgress(0f)
            val started = transport.receive(Cmd.DOWNLOAD, item.request()) { packets ->
                // 背贴收到请求后要先打开文件，首包可能晚于 5 秒；没开始传输时保留连接，提示重试。
                val first = withTimeoutOrNull(15000L) { packets.receive() } ?: return@receive false
                withContext(Dispatchers.IO) {
                    temp.outputStream().buffered().use { out ->
                        var written = 0L
                        var lastPercent = -1
                        var next: ByteArray? = first
                        while (written < item.size) {
                            val packet = next ?: withTimeout(5500L) { packets.receive() }
                            next = null
                            val length = AiPenCodec.audioLength(packet, item.size - written)
                            out.write(packet, 6, length)
                            written += length
                            val percent = (written * 100 / item.size).toInt()
                            if (percent != lastPercent) {
                                withContext(Dispatchers.Main) { onProgress(written.toFloat() / item.size) }
                                lastPercent = percent
                            }
                        }
                    }
                    check(temp.length() == item.size)
                }
                true
            }
            transfer = null
            if (!started) {
                transport.command(Cmd.DOWNLOAD, item.request(cancel = true), reply = false)
                return Download.Failed(Problem.TRANSFER_NOT_STARTED)
            }
            val (playable, offset) = withContext(Dispatchers.IO) { ai.fourhz.meeting.device.RecordingFiles.inspect(temp, item.size) }
            done = true
            return Download.Done(temp, playable, offset, item.size)
        } finally {
            transfer = null
            if (!done) temp.delete()
        }
    }

    /** 下载完成后按协议关闭热点（0x87 → 00 01）并回执同步完成（0xB1）。返回背贴是否确认。 */
    suspend fun confirmSync(): Boolean {
        val wifi = transport.command(Cmd.WIFI, byteArrayOf(0))
        transport.command(Cmd.SYNC_RECEIPT, byteArrayOf(1), reply = false)
        return wifi?.contentEquals(byteArrayOf(0, 1)) == true
    }

    /** 只取消当前下载，保留连接；背贴按协议收到取消参数后停止推送。 */
    fun cancelDownload(name: String) {
        val item = files[name] ?: return
        scope.launch { runCatching { transport.command(Cmd.DOWNLOAD, item.request(cancel = true), reply = false) } }
    }

    /**
     * 看门狗：一段时间没收到任何帧才查询 0x07（录音中 3 秒、待机 5 秒）。录音中背贴约每 0.5 秒主动上报，
     * 正常情况下不会发查询。有操作占用链路时让路。连续 2 次无应答标为无响应，6 次通知断开。
     */
    fun startWatchdog() {
        watchdog?.cancel()
        watchdog = scope.launch {
            var misses = 0
            var lastQuery = 0L
            while (true) {
                delay(1000L)
                val quiet = if (latest?.recorderMode == RecorderMode.RECORDING) 3000L else 5000L
                val now = SystemClock.elapsedRealtime()
                if (!transport.idle || now - maxOf(transport.lastActivity, lastQuery) < quiet) continue
                lastQuery = now
                if (runCatching { queryStatus() }.getOrNull() == null) {
                    misses++
                    log.event("watchdog miss $misses")
                    if (misses >= 2) listener.onResponsive(false)
                    if (misses >= 6) { listener.onUnresponsive(); break }
                } else {
                    misses = 0
                    listener.onResponsive(true)
                }
            }
        }
    }
}
