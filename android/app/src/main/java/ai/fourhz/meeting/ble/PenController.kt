package ai.fourhz.meeting.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream

internal data class PenCandidate(val label: String, val device: BluetoothDevice, val pen: Boolean = false)
internal data class Download(
    val source: String,
    val item: PenFile,
    val file: File,
    val playable: Boolean,
    val offset: Long,
    val saved: Uri? = null
)

@SuppressLint("MissingPermission")
internal class PenController(private val context: Context, private val scope: CoroutineScope) {
    private val saved = context.getSharedPreferences("pen_devices", Context.MODE_PRIVATE)
    private fun savedDevices() = saved.all.mapValues { it.value.toString() }
    var known by mutableStateOf(savedDevices())
        private set
    var connected by mutableStateOf(false)
        private set
    val connectionText get() = when {
        connected -> "已连接"
        device != null -> "连接中"
        else -> "未连接"
    }
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var scanCallback: ScanCallback? = null
    private var job: Job? = null
    private var link: PenLink? = null
    private var transfer: PenFile? = null
    var scanning by mutableStateOf(false)
    var candidates by mutableStateOf(listOf<PenCandidate>())
    var device by mutableStateOf<String?>(null)
    var busy by mutableStateOf("")
    var error by mutableStateOf("")
    var info by mutableStateOf("")
    var status by mutableStateOf<PenStatus?>(null)
    var usb by mutableStateOf<Boolean?>(null)
    var files by mutableStateOf<List<PenFile>?>(null)
    var progress by mutableStateOf<Float?>(null)
    var download by mutableStateOf<Download?>(null)
    var saving by mutableStateOf(false)
        private set

    fun scan() {
        if (scanning || link != null || saving) return
        error = ""
        candidates = emptyList()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (scanCallback !== this) return
                val adv = result.scanRecord ?: return
                val name = adv.deviceName.orEmpty()
                val manufacturer = adv.getManufacturerSpecificData(0x4c57)?.toString(Charsets.US_ASCII).orEmpty()
                val prefix = manufacturer.startsWith("oHhVtr")
                if (!prefix && !name.contains("AI PEN", ignoreCase = true) &&
                    adv.serviceUuids?.any { it.uuid == penUuid(0xfff0) } != true) return
                val serial = if (prefix) manufacturer.drop(6).take(16).takeWhile { it.isLetterOrDigit() } else ""
                val suffix = serial.ifEmpty { result.device.address.takeLast(5) }
                if (candidates.none { it.device == result.device }) {
                    val pen = prefix || name.contains("AI PEN", ignoreCase = true)
                    val item = PenCandidate("${name.ifBlank { "录音背贴" }} · $suffix", result.device, pen)
                    // 文档允许只按 FFF0 识别，附近其他设备也会出现；带 AI PEN 名称或厂商前缀的排在前面。
                    candidates = (candidates + item).sortedByDescending { it.pen }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                if (scanCallback !== this) return
                stopScan()
                error = "搜索失败，请稍后重试并检查蓝牙权限"
            }
        }
        try {
            val scanner = adapter?.bluetoothLeScanner
            if (scanner == null) {
                error = "无法使用蓝牙，请打开手机蓝牙后重试"
                return
            }
            scanning = true
            scanCallback = callback
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            job = scope.launch {
                delay(12000)
                stopScan()
                if (candidates.isEmpty()) error = "没有发现背贴，请唤醒设备并断开其他手机或应用后重试"
            }
        } catch (_: RuntimeException) {
            stopScan()
            error = "请允许蓝牙权限后重试"
        }
    }

    fun stopScan() {
        val callback = scanCallback ?: return
        scanCallback = null
        scanning = false
        job?.cancel()
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    fun disconnect(message: String = "") {
        stopScan()
        job?.cancel()
        link?.close(transfer)
        link = null
        transfer = null
        connected = false
        progress = null
        candidates = emptyList()
        device = null
        status = null
        usb = null
        files = null
        info = ""
        busy = ""
        error = message
    }

    fun forget(address: String) {
        if (device != null) return
        saved.edit().remove(address).apply()
        known = savedDevices()
        error = ""
    }

    fun reconnect(address: String) {
        val label = known[address] ?: return
        val remote = runCatching { adapter?.takeIf { it.isEnabled }?.getRemoteDevice(address) }.getOrNull()
        if (remote == null) {
            error = "请打开蓝牙并允许访问附近的设备"
            return
        }
        connect(PenCandidate(label, remote))
    }

    private fun runAction(label: String, block: suspend PenLink.() -> Unit) {
        val pen = link ?: return
        if (busy.isNotEmpty() || saving) return
        error = ""
        busy = label
        job = scope.launch {
            try {
                pen.block()
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                Log.w(PenLink.TAG, "$label failed: ${e.javaClass.simpleName}")
                disconnect("操作中断，请检查背贴电量和距离后重新连接")
            } finally {
                if (link === pen) busy = ""
            }
        }
    }

    fun connect(candidate: PenCandidate) {
        if (link != null || saving) return
        stopScan()
        device = candidate.label
        link = PenLink({ disconnect("连接已断开，请重新搜索背贴") }, { status = it })
        runAction("正在连接背贴") {
            open(context, candidate.device)
            readInfo()
            if (status == null) {
                disconnect("未读到背贴状态，请唤醒后重试")
                return@runAction
            }
            connected = true
            syncClock()
            saved.edit().putString(candidate.device.address, candidate.label).apply()
            known = savedDevices()
            if (status?.mode == 0) requestFiles()
        }
    }

    fun refresh() = runAction("正在读取状态") { readInfo() }

    val downloading get() = transfer?.name

    /** 只取消当前下载，保留连接；背贴按协议收到取消参数后停止推送。 */
    fun cancelDownload() {
        val item = transfer ?: return
        val pen = link ?: return
        job?.cancel()
        transfer = null
        progress = null
        busy = ""
        scope.launch { runCatching { pen.command(0x84, item.request(cancel = true), reply = false) } }
    }

    private suspend fun PenLink.syncClock() {
        val now = java.time.LocalDateTime.now()
        val data = PenProtocol.clock(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second)
        if (command(0x91, data)?.singleOrNull()?.unsigned() != 1) Log.w(PenLink.TAG, "clock sync not confirmed")
    }

    fun setUsb(on: Boolean) = runAction(if (on) "正在开启 USB" else "正在关闭 USB") {
        // 固件 1.2.5 开启 USB 时不一定按文档回 A5 00，以随后 0x73 读回的实际状态为准。
        command(0xa5, byteArrayOf(if (on) 1 else 0))
        usb = command(0x73)?.let(PenProtocol::usb)
        if (usb != on) error = "背贴未确认 USB 设置，请刷新状态后重试"
    }

    private suspend fun PenLink.readInfo() {
        status = command(7)?.let(PenProtocol::status)
        var battery = command(1)?.let(PenProtocol::battery)
        val version = command(9)?.takeIf { it.size == 3 }?.toString(Charsets.US_ASCII)
        val id = command(0x14)
        val capacity = command(0x71)?.let(PenProtocol::capacity)
        usb = command(0x73)?.let(PenProtocol::usb)
        if (battery == 0) {
            delay(800)
            battery = command(1)?.let(PenProtocol::battery)
        }
        info = listOfNotNull(
            battery?.let { "电量 $it%" }, version?.let { "固件 ${it.toList().joinToString(".")}" },
            id?.getOrNull(16)?.let { formatName(it.unsigned()) }, capacity
        ).joinToString(" · ")
        if (status == null) error = "未读到录音状态，请刷新后重试"
    }

    fun control(action: Int) = runAction("正在等待背贴确认") {
        val data = command(0x80, byteArrayOf(action.toByte()))
        val result = data?.takeIf { it.size == 15 && it[0].unsigned() == action }?.get(1)?.unsigned()
        error = when (result) {
            1 -> ""
            254 -> "背贴电量不足，请充电后再录音"
            255 -> "背贴存储已满"
            null -> "未收到操作确认，请核对录音状态"
            else -> "背贴未执行操作，请重试"
        }
        status = command(7)?.let(PenProtocol::status)
        if (status == null && error.isEmpty()) error = "请刷新以确认当前录音状态"
        if (result == 1 && action == 0 && status?.mode == 0) requestFiles()
    }

    fun listFiles() = runAction("正在读取录音列表") { requestFiles() }

    private suspend fun PenLink.requestFiles() {
        files = null
        val directory = PenDirectory()
        try {
            files = withTimeoutOrNull(30000L) {
                receive(0x13, byteArrayOf()) { packets ->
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
            files = null
        }
        if (files == null) error = "录音列表接收不完整，请重新读取"
    }

    fun fetch(item: PenFile) = runAction("正在下载录音") {
        val source = device ?: return@runAction
        error = when {
            mtu < 488 -> "蓝牙传输包太小，请重新连接后再下载"
            item.name.length > 233 || item.size <= 0 -> "文件名过长或录音为空，请换一条录音"
            context.cacheDir.usableSpace < item.size -> "手机剩余空间不足，请清理空间后重试"
            else -> ""
        }
        if (error.isNotEmpty()) return@runAction
        val temp = File.createTempFile("pen-", ".part", context.cacheDir)
        try {
            transfer = item
            progress = 0f
            val started = receive(0x84, item.request()) { packets ->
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
                            val length = PenProtocol.audioLength(packet, item.size - written)
                            out.write(packet, 6, length)
                            written += length
                            val percent = (written * 100 / item.size).toInt()
                            if (percent != lastPercent) {
                                withContext(Dispatchers.Main) { progress = written.toFloat() / item.size }
                                lastPercent = percent
                            }
                        }
                    }
                    check(temp.length() == item.size)
                }
                true
            }
            if (!started) {
                command(0x84, item.request(cancel = true), reply = false)
                transfer = null
                progress = null
                error = "背贴没有开始传输，请稍后重试"
                return@runAction
            }
            transfer = null
            progress = null
            val result = withContext(Dispatchers.IO) { inspect(source, item, temp) }
            download?.file?.delete()
            download = result
            busy = "正在确认同步结果"
            val wifi = command(0x87, byteArrayOf(0))
            command(0xb1, byteArrayOf(1), reply = false)
            if (wifi?.contentEquals(byteArrayOf(0, 1)) != true) error = "文件已下载，背贴未确认关闭热点"
            requestFiles()
        } finally {
            if (download?.file != temp) temp.delete()
        }
    }

    private fun inspect(source: String, item: PenFile, file: File): Download {
        val extractor = MediaExtractor()
        var offset = 0L
        val playable = try {
            FileInputStream(file).use { input ->
                val marker = ByteArray(4)
                if (input.read(marker) == 4 && marker.contentEquals("mark".toByteArray()) && item.size > 512) offset = 512
                extractor.setDataSource(input.fd, offset, item.size - offset)
                (0 until extractor.trackCount).any {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                }
            }
        } catch (_: Exception) {
            false
        } finally {
            extractor.release()
        }
        return Download(source, item, file, playable, if (playable) offset else 0)
    }

    fun save(uri: Uri) {
        val pending = download ?: return
        if (busy.isNotEmpty() || saving) return
        saving = true
        error = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    pending.file.inputStream().use { input ->
                        input.channel.position(pending.offset)
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                            check(input.copyTo(output) == pending.item.size - pending.offset)
                        }
                    }
                }
                download = pending.copy(saved = uri)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                error = "保存失败，请换一个位置重试"
            } finally {
                saving = false
            }
        }
    }
}
