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
        connected && !responsive -> "无响应"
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
        private set
    /** 收到 status 的本机时刻（毫秒），页面据此本地走秒。 */
    var statusAt by mutableStateOf(0L)
        private set
    /** 链路是否还有应答：心跳连续两次无回应即为 false，系统断开回调可能要 20 秒以上才到。 */
    var responsive by mutableStateOf(true)
        private set
    /** 已发出录音控制、正在等背贴进入的目标模式。 */
    var switching by mutableStateOf<Int?>(null)
        private set
    private var heartbeat: Job? = null
    /** 正在等背贴唤醒（系统 autoConnect 挂起中）。 */
    var waiting by mutableStateOf(false)
        private set
    /** 和背贴录音绑定的实时会议 id：会议开始时让背贴同步录音，结束时同步停止并取回原音。 */
    var linkedMeeting: String? = null
    /** 背贴开始录音（非 App 会议触发）时回调，参数为文件名。 */
    var onRecordingStarted: ((String?) -> Unit)? = null
    /** 背贴一段录音结束时回调：文件名、绑定的会议 id（没有则为 null）。 */
    var onRecordingFinished: ((String, String?) -> Unit)? = null
    private var currentFile: String? = null
    private val trace = PenTrace(context.getExternalFilesDir("pen"))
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
        waiting = false
        heartbeat?.cancel()
        heartbeat = null
        // 断开不影响背贴本身，正在进行的录音会在背贴上继续。
        val recording = status?.mode in 1..2
        link?.close(transfer)
        link = null
        transfer = null
        connected = false
        progress = null
        candidates = emptyList()
        device = null
        status = null
        statusAt = 0L
        responsive = true
        switching = null
        usb = null
        files = null
        info = ""
        busy = ""
        error = if (recording && message.isNotEmpty()) "$message。背贴上的录音会继续" else message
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

    /** 已保存的背贴不在线时挂起等待：用户按一下背贴按键，系统扫到广播就自动连上。 */
    fun awaitKnown() {
        if (link != null || saving || known.isEmpty()) return
        val (address, label) = known.entries.first()
        val remote = runCatching { adapter?.takeIf { it.isEnabled }?.getRemoteDevice(address) }.getOrNull() ?: return
        connect(PenCandidate(label, remote, true), waitForWake = true)
    }

    fun connect(candidate: PenCandidate, waitForWake: Boolean = false) {
        if (link != null || saving) return
        stopScan()
        device = candidate.label
        val pen = PenLink({ code -> dropped(code) }, ::applyStatus, trace)
        link = pen
        trace.event("connect ${candidate.label} wait=$waitForWake")
        waiting = waitForWake
        runAction(if (waitForWake) "等待背贴唤醒" else "正在连接背贴") {
            open(context, candidate.device, waitForWake)
            waiting = false
            busy = "正在连接背贴"
            // 已建立 GATT 即视为连接成功；录音状态读不到（如录音中固件帧与文档不符）也保留连接，由心跳继续补查。
            connected = true
            readInfo()
            syncClock()
            saved.edit().putString(candidate.device.address, candidate.label).apply()
            known = savedDevices()
            if (status?.mode == 0) requestFiles()
            startHeartbeat(pen)
        }
    }

    /** 意外断开：背贴空闲约 5 分钟会自动休眠（断开码 8，链路超时）。断开后转入等待唤醒，按键即自动重连。 */
    private fun dropped(code: Int) {
        trace.event("dropped code=$code")
        val hadDevice = known.isNotEmpty()
        val reason = if (code == 8) "背贴已休眠或离开范围" else "连接已断开"
        disconnect(reason)
        if (hadDevice) {
            awaitKnown()
            error = "$reason。按一下背贴按键会自动重新连接"
        }
    }

    /** 主动上报、查询应答和心跳都走这里，保证只用最新的一份状态。 */
    private fun applyStatus(next: PenStatus) {
        val before = status
        status = next
        statusAt = System.currentTimeMillis()
        responsive = true
        if (switching == next.mode) switching = null
        if (next.file != null) currentFile = next.file
        if (before == null) return
        if (before.mode == 0 && next.mode != 0 && linkedMeeting == null) onRecordingStarted?.invoke(next.file)
        if (before.mode != 0 && next.mode == 0) {
            val name = before.file ?: currentFile
            val meeting = linkedMeeting
            linkedMeeting = null
            currentFile = null
            val handler = onRecordingFinished
            if (name != null && handler != null) handler(name, meeting)
            // 在背贴上按键停止录音后，自动刷新列表把新录音带出来。
            else if (busy.isEmpty() && !saving) scope.launch { delay(600); if (status?.mode == 0) listFiles() }
        }
    }

    /** 等当前操作结束后，按文件名取回一段背贴录音（录音刚停止时列表可能稍晚出现，最多重试 3 次）。 */
    fun syncRecording(name: String, done: (Download?) -> Unit) {
        scope.launch {
            while (link != null && (busy.isNotEmpty() || saving)) delay(300)
            if (link == null) return@launch done(null)
            runAction("正在同步背贴录音") {
                var item: PenFile? = null
                for (attempt in 0 until 3) {
                    requestFiles()
                    item = files?.find { it.name == name }
                    if (item != null) break
                    delay(1200)
                }
                done(item?.let { fetchItem(it) })
            }
        }
    }

    private fun startHeartbeat(pen: PenLink) {
        heartbeat?.cancel()
        heartbeat = scope.launch {
            var misses = 0
            while (link === pen) {
                delay(if (status?.mode == 1) 3000L else 5000L)
                // 下载、控制等操作进行中时不插队；这些操作本身会确认链路。
                if (link !== pen || busy.isNotEmpty() || saving || !pen.idle) continue
                val reply = runCatching { pen.command(7) }.getOrNull()
                if (link !== pen) break
                if (reply == null) {
                    misses++
                    trace.event("heartbeat miss $misses")
                    if (misses >= 2) responsive = false
                    if (misses >= 6) disconnect("背贴长时间无响应，已断开")
                } else {
                    misses = 0
                    responsive = true
                    PenProtocol.status(reply)?.let(::applyStatus)
                }
            }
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
        command(7)?.let(PenProtocol::status)?.let(::applyStatus)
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
        if (status == null) error = "已连接，但暂时读不到录音状态，稍后会自动重试"
        else if (error.startsWith("已连接，但暂时")) error = ""
    }

    /** 发出 0x80 后以背贴实际进入的模式为准：等主动上报或补查 0x07，最多约 6 秒。 */
    fun control(action: Int) = runAction(listOf("正在停止录音", "正在开始录音", "正在暂停", "正在继续录音")[action]) {
        val target = listOf(0, 1, 2, 1)[action]
        switching = target
        try {
            val data = command(0x80, byteArrayOf(action.toByte()), wait = 4000L)
            val result = data?.takeIf { it.size >= 2 && it[0].unsigned() == action }?.get(1)?.unsigned()
            when (result) {
                254 -> { error = "背贴电量不足，请充电后再录音"; return@runAction }
                255 -> { error = "背贴存储已满，请先下载并清理录音"; return@runAction }
                0 -> { error = "背贴未执行操作，请重试"; return@runAction }
            }
            var tries = 0
            while (status?.mode != target && tries < 8) {
                delay(if (tries == 0) 300L else 700L)
                command(7)?.let(PenProtocol::status)?.let(::applyStatus)
                tries++
            }
            error = if (status?.mode == target) "" else "背贴还没切换到新状态，请看背贴指示灯或刷新状态"
            if (action == 0 && status?.mode == 0) requestFiles()
        } finally {
            switching = null
        }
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

    fun fetch(item: PenFile) = runAction("正在下载录音") { fetchItem(item) }

    private suspend fun PenLink.fetchItem(item: PenFile): Download? {
        val source = device ?: return null
        error = when {
            mtu < 488 -> "蓝牙传输包太小，请重新连接后再下载"
            item.name.length > 233 || item.size <= 0 -> "文件名过长或录音为空，请换一条录音"
            context.cacheDir.usableSpace < item.size -> "手机剩余空间不足，请清理空间后重试"
            else -> ""
        }
        if (error.isNotEmpty()) return null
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
                return null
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
            return result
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
