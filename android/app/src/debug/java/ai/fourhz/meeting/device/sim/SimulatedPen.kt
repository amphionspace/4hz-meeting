package ai.fourhz.meeting.device.sim

import ai.fourhz.meeting.device.Candidate
import ai.fourhz.meeting.device.SavedDevice
import ai.fourhz.meeting.device.aipen.AiPenCodec
import ai.fourhz.meeting.device.aipen.AiPenCodec.Cmd
import ai.fourhz.meeting.device.aipen.FrameLog
import ai.fourhz.meeting.device.aipen.PenFile
import ai.fourhz.meeting.device.aipen.PenLink
import ai.fourhz.meeting.device.aipen.PenRadio
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.sin

/**
 * 调试用模拟背贴（仅 debug 包）：按固件 1.2.5 实测行为发出同样的字节帧——0x07 状态（录音中带文件名、约 0.5 秒主动上报）、
 * 0xA8 电平、FF+总长分包的列表、488 字节的 FFFFFF 音频包、空闲自动休眠（断开码 8）、休眠时不广播。
 * 背贴状态和录音文件落盘：App 被杀后背贴上的录音和录音进度仍在，和真机一致。
 *
 * 用 adb 广播操作「背贴」：
 *   adb shell am broadcast -a ai.fourhz.meeting.debug.PEN --es do button   按键：休眠时唤醒并开始录音；录音中停止；待机时开始
 *   ... --es do wake | sleep | drop | pause | reset
 *   ... --es do away | near             离开 / 回到范围（离开时录音继续，不广播）
 *   ... --es do stop                    在背贴上停止录音（不唤醒、不连接）
 *   ... --es do files --ei n 5          预置 n 条历史录音
 *   ... --es do rate --ei bps 30000     下载速率（字节/秒）
 *   ... --es do sleepAfter --ei s 300   空闲多少秒后休眠
 * 录音内容取 pen/sim.wav（可用 adb push 放一段说话的 WAV），没有就生成提示音；文件前面加 512 字节 "mark" 私有头。
 * 多台背贴：[SimulatedPens] 同时模拟两台，广播加 --ei pen 2 操作第二台（默认第一台）。
 */
internal class SimulatedPen(private val context: Context, private val index: Int = 1) : PenRadio {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val address = "5A:1A:00:00:00:%02X".format(index)
    private val serial = "SIM%07d".format(index)
    private val dir = File(context.getExternalFilesDir("pen"), if (index == 1) "sim" else "sim$index").apply { mkdirs() }
    private val stateFile = File(dir, "state.json")

    private val awake = MutableStateFlow(true)
    private var mode = 0
    /** 录音累计秒数（不含当前这段）与当前这段开始时刻（墙钟毫秒，暂停时为 0）。 */
    private var accumulated = 0L
    private var segmentStart = 0L
    private var recording: String? = null
    private val files = mutableListOf<SimFile>()
    private var usb = false
    private var bytesPerSecond = 30_000
    private var sleepAfterMs = 300_000L
    private var lastInteraction = SystemClock.elapsedRealtime()
    private var link: SimLink? = null

    private data class SimFile(val name: String, val timestamp: Long, val seconds: Long)

    init {
        load()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { if (intent.getIntExtra("pen", 1) == index) control(intent) }
        }
        val filter = IntentFilter(ACTION)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
        scope.launch { tick() }
        Log.i(TAG, "simulated pen $index ready awake=${awake.value} mode=$mode files=${files.size}")
    }

    // ---------- PenRadio ----------

    override val available = true

    override fun start(onFound: (Candidate) -> Unit, onFailed: () -> Unit): Boolean {
        scope.launch {
            delay(800)
            if (awake.value) onFound(Candidate(SavedDevice(address, "AI PEN · $serial"), true))
        }
        return true
    }

    override fun stop() = Unit

    override fun connector(address: String, log: FrameLog): ((PenLink.Listener) -> PenLink)? =
        if (address == this.address) { listener -> SimLink(listener, log) } else null

    // ---------- 背贴行为 ----------

    private val seconds get() = accumulated + if (segmentStart > 0) (System.currentTimeMillis() - segmentStart) / 1000 else 0

    private fun control(intent: Intent) {
        val action = intent.getStringExtra("do") ?: return
        Log.i(TAG, "pen $index control $action")
        touch()
        when (action) {
            "button" -> {
                if (!awake.value) { awake.value = true; if (mode == 0) startRecording() }
                else if (mode == 0) startRecording() else stopRecording()
            }
            "pause" -> if (mode == 1) pauseRecording() else if (mode == 2) resumeRecording()
            "wake", "near" -> awake.value = true
            // 离开范围：断开且不广播，但录音继续（真机录音中不休眠）
            "away" -> { awake.value = false; link?.drop(8) }
            // 在背贴上按键停止，不改变是否在范围内
            "stop" -> stopRecording()
            "sleep" -> sleep()
            "drop" -> link?.drop(8)
            "files" -> {
                val n = intent.getIntExtra("n", 5)
                val now = System.currentTimeMillis()
                repeat(n) { i -> files += SimFile(fileName(now - (n - i) * 3_600_000L), wallClock(now - (n - i) * 3_600_000L), 30L + i) }
            }
            "rate" -> bytesPerSecond = intent.getIntExtra("bps", bytesPerSecond).coerceAtLeast(1000)
            "sleepAfter" -> sleepAfterMs = intent.getIntExtra("s", 300) * 1000L
            "reset" -> { link?.drop(8); files.clear(); mode = 0; recording = null; accumulated = 0; segmentStart = 0; awake.value = true }
        }
        save()
        pushStatus()
    }

    private fun startRecording() {
        mode = 1
        accumulated = 0
        segmentStart = System.currentTimeMillis()
        recording = fileName(segmentStart)
        save()
    }

    private fun pauseRecording() {
        accumulated = seconds
        segmentStart = 0
        mode = 2
        save()
    }

    private fun resumeRecording() {
        segmentStart = System.currentTimeMillis()
        mode = 1
        save()
    }

    private fun stopRecording() {
        val name = recording ?: return
        val total = seconds
        files += SimFile(name, wallClock(System.currentTimeMillis() - total * 1000), total)
        mode = 0
        recording = null
        accumulated = 0
        segmentStart = 0
        save()
    }

    private fun sleep() {
        if (mode != 0) return // 真机录音中不休眠
        awake.value = false
        link?.drop(8)
    }

    private fun touch() { lastInteraction = SystemClock.elapsedRealtime() }

    /** 录音中约 0.5 秒上报一次状态、约每秒 10 次电平；空闲超时休眠。 */
    private suspend fun tick() {
        var n = 0
        while (scope.isActive) {
            delay(100)
            n++
            val current = link
            if (mode == 1 && current != null) {
                current.push(Cmd.LEVEL, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(levelDb(n)).array())
            }
            if (mode != 0 && n % 5 == 0) pushStatus()
            if (mode == 0 && awake.value && SystemClock.elapsedRealtime() - lastInteraction > sleepAfterMs) sleep()
        }
    }

    /** 模拟说话的起伏：-40 ~ -8 dBFS。 */
    private fun levelDb(n: Int) = (-24 + 14 * sin(n / 3.0) + 4 * sin(n * 1.7)).toFloat()

    private fun pushStatus() = link?.push(Cmd.STATUS, statusData())

    private fun statusData(): ByteArray {
        val s = seconds.toInt().coerceAtMost(65535)
        val head = byteArrayOf(mode.toByte(), 1, (s shr 8).toByte(), s.toByte())
        val name = recording?.takeIf { mode != 0 }?.toByteArray(Charsets.US_ASCII) ?: return head + byteArrayOf(0)
        return head + name + byteArrayOf(1)
    }

    private fun fileName(time: Long) = "REC_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(time)) + "_$serial.WAV"

    /** 背贴把本地墙钟时间按 UTC 编码（实测）。 */
    private fun wallClock(time: Long) = (time + TimeZone.getDefault().getOffset(time)) / 1000

    // ---------- 文件内容 ----------

    private val audio: ByteArray by lazy {
        val custom = File(context.getExternalFilesDir("pen"), "sim.wav")
        val wav = if (custom.isFile) custom.readBytes() else tone()
        ByteArray(512).also { "mark".toByteArray().copyInto(it) } + wav
    }

    /** 没有提供 sim.wav 时生成 3 秒 440Hz 提示音（16k 单声道 16 位）。 */
    private fun tone(): ByteArray {
        val rate = 16000
        val samples = rate * 3
        val pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(samples) { pcm.putShort((sin(2 * PI * 440 * it / rate) * 8000).toInt().toShort()) }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples * 2)
        }
        return header.array() + pcm.array()
    }

    private fun penFiles() = files.map { PenFile(it.name, 1, it.timestamp, audio.size.toLong(), it.seconds) }

    /** 按固件 1.2.5 格式编列表：每个通知 FF + 两字节总长 + 类型（13/1D/2D），首包带两字节数量，末尾 2 字节校尾。 */
    private fun listPackets(): List<ByteArray> {
        val body = ByteArrayOutputStream()
        val list = penFiles()
        body.write(list.size shr 8); body.write(list.size)
        for (f in list) {
            val name = f.name.toByteArray(Charsets.US_ASCII)
            body.write(name.size); body.write(name); body.write(f.format); body.write(0)
            body.write(ByteBuffer.allocate(14).putInt(f.timestamp.toInt()).putInt(f.size.toInt()).putInt(f.seconds.toInt()).putShort(0).array())
        }
        body.write(0x12); body.write(0x34) // 校尾
        val content = body.toByteArray()
        val chunk = 246
        val pieces = content.toList().chunked(chunk).map { it.toByteArray() }
        // 总长 = 首包去掉前 3 字节（剩类型 + 内容）+ 后续包去掉前 4 字节 = 1 + 内容长度
        val total = 1 + content.size
        return pieces.mapIndexed { i, piece ->
            val type = when { i == 0 -> 0x13; i == pieces.lastIndex -> 0x2d; else -> 0x1d }
            byteArrayOf(0xff.toByte(), (total shr 8).toByte(), total.toByte(), type.toByte()) + piece
        }
    }

    // ---------- 持久化 ----------

    private fun save() {
        val json = JSONObject()
            .put("awake", awake.value).put("mode", mode).put("accumulated", accumulated).put("segmentStart", segmentStart)
            .put("recording", recording).put("usb", usb)
            .put("files", JSONArray(files.map { JSONObject().put("name", it.name).put("timestamp", it.timestamp).put("seconds", it.seconds) }))
        stateFile.writeText(json.toString())
    }

    private fun load() {
        val json = runCatching { JSONObject(stateFile.readText()) }.getOrNull() ?: return
        awake.value = json.optBoolean("awake", true)
        mode = json.optInt("mode")
        accumulated = json.optLong("accumulated")
        segmentStart = json.optLong("segmentStart")
        recording = json.optString("recording").takeIf { it.isNotEmpty() && it != "null" }
        usb = json.optBoolean("usb")
        val array = json.optJSONArray("files") ?: JSONArray()
        for (i in 0 until array.length()) array.getJSONObject(i).let { files += SimFile(it.getString("name"), it.getLong("timestamp"), it.getLong("seconds")) }
    }

    // ---------- 链路 ----------

    private inner class SimLink(private val listener: PenLink.Listener, private val log: FrameLog) : PenLink {
        private val lock = Mutex()
        private var expected = -1
        private var response: kotlinx.coroutines.CompletableDeferred<ByteArray>? = null
        private var stream: Channel<ByteArray>? = null
        private var producer: Job? = null
        private var open = false

        override val mtu = 512
        override val idle get() = !lock.isLocked
        @Volatile override var lastActivity = SystemClock.elapsedRealtime()
            private set

        override suspend fun open(waitForWake: Boolean) {
            log.event("sim connect wait=$waitForWake")
            if (!awake.value) {
                if (!waitForWake) { delay(3000); throw IllegalStateException("not advertising") }
                awake.first { it }
            }
            delay(600)
            link?.takeIf { it !== this }?.drop(8)
            link = this
            open = true
            touch()
            log.event("ready mtu=$mtu secondary=true (simulated)")
        }

        override suspend fun command(code: Int, data: ByteArray, reply: Boolean, wait: Long): ByteArray? = lock.withLock {
            exchange(code, data, reply, wait)
        }

        private suspend fun exchange(code: Int, data: ByteArray, reply: Boolean, wait: Long): ByteArray? {
            check(open) { "closed" }
            expected = code
            val pending = kotlinx.coroutines.CompletableDeferred<ByteArray>()
            response = pending
            try {
                log.frame("tx", ai.fourhz.meeting.device.aipen.penUuid(0xfff1), AiPenCodec.frame(code, data))
                touch()
                scope.launch { delay(40); handle(code, data) }
                return if (reply) kotlinx.coroutines.withTimeoutOrNull(wait) { pending.await() } else null
            } finally {
                expected = -1
            }
        }

        override suspend fun <T> receive(code: Int, data: ByteArray, read: suspend (Channel<ByteArray>) -> T): T = lock.withLock {
            val inbox = Channel<ByteArray>(512)
            stream = inbox
            try {
                exchange(code, data, reply = false, wait = 0)
                read(inbox)
            } finally {
                stream = null
                producer?.cancel()
                inbox.cancel()
            }
        }

        override fun close(cancel: PenFile?) {
            open = false
            producer?.cancel()
            if (link === this) link = null
        }

        /** 背贴侧断开（休眠或离开范围）。 */
        fun drop(code: Int) {
            if (!open) return
            close(null)
            scope.launch { listener.onDisconnected(code) }
        }

        /** 背贴主动上报一帧，按真机传输层的分流规则交给上层。 */
        fun push(code: Int, data: ByteArray) = deliver(AiPenCodec.frame(code, data))

        private fun deliver(bytes: ByteArray) {
            if (!open) return
            lastActivity = SystemClock.elapsedRealtime()
            if (AiPenCodec.isList(bytes) || AiPenCodec.isAudio(bytes)) {
                stream?.trySend(bytes)
                return
            }
            val frame = AiPenCodec.reply(bytes) ?: return
            if (frame.code == Cmd.STATUS) AiPenCodec.status(frame.data)?.let(listener::onStatus)
            if (frame.code == Cmd.LEVEL) AiPenCodec.level(frame.data)?.let(listener::onLevel)
            if (frame.code == expected) response?.complete(frame.data)
        }

        private fun handle(code: Int, data: ByteArray) {
            when (code) {
                Cmd.STATUS -> push(code, statusData())
                Cmd.BATTERY -> push(code, byteArrayOf(80))
                Cmd.VERSION -> push(code, "125".toByteArray())
                Cmd.DEVICE_ID -> push(code, ByteArray(17).also { it[16] = 1 })
                Cmd.CAPACITY -> push(code, byteArrayOf(1, 32, 0, 0, 30, 0, 0))
                Cmd.SWITCHES -> push(code, byteArrayOf(if (usb) 1 else 0, 1, 1, 1))
                Cmd.USB -> { usb = data.firstOrNull()?.toInt() == 1; save() } // 1.2.5 不回 A5
                Cmd.CLOCK -> push(code, byteArrayOf(1))
                Cmd.WIFI -> push(code, byteArrayOf(0, 1))
                Cmd.SYNC_RECEIPT -> Unit
                Cmd.RECORD -> record(data.firstOrNull()?.toInt() ?: -1)
                Cmd.LIST -> producer = scope.launch { for (p in listPackets()) { delay(30); deliver(p) } }
                Cmd.DOWNLOAD -> download(data)
            }
        }

        private fun record(action: Int) {
            val ok = when (action) {
                1 -> mode == 0
                0 -> mode != 0
                2 -> mode == 1
                3 -> mode == 2
                else -> false
            }
            push(Cmd.RECORD, byteArrayOf(action.toByte(), if (ok) 1 else 0))
            if (!ok) return
            scope.launch {
                delay(400)
                when (action) { 1 -> startRecording(); 0 -> stopRecording(); 2 -> pauseRecording(); 3 -> resumeRecording() }
                pushStatus()
            }
        }

        private fun download(request: ByteArray) {
            val cancel = request.lastOrNull()?.toInt() == 1
            producer?.cancel()
            if (cancel) return
            val name = request.dropLast(4).toByteArray().toString(Charsets.US_ASCII)
            if (files.none { it.name == name }) return // 真机：没有该文件时不推送
            val content = audio
            producer = scope.launch(Dispatchers.Default) {
                delay(1500) // 背贴打开文件
                var sent = 0
                var seq = 0
                val started = SystemClock.elapsedRealtime()
                while (sent < content.size) {
                    val payload = minOf(480, content.size - sent)
                    val packet = ByteArray(488)
                    packet[0] = -1; packet[1] = -1; packet[2] = -1
                    packet[3] = (seq shr 16).toByte(); packet[4] = (seq shr 8).toByte(); packet[5] = seq.toByte()
                    content.copyInto(packet, 6, sent, sent + payload)
                    sent += payload
                    seq++
                    // 按设定速率节流
                    val due = started + sent * 1000L / bytesPerSecond
                    val wait = due - SystemClock.elapsedRealtime()
                    if (wait > 0) delay(wait)
                    kotlinx.coroutines.withContext(Dispatchers.Main) { touch(); deliver(packet) }
                }
            }
        }
    }

    companion object {
        private const val TAG = "SimulatedPen"
        const val ACTION = "ai.fourhz.meeting.debug.PEN"
    }
}

/** 同时模拟两台背贴（验证多台背贴的等待、会议归属和取回）。 */
internal class SimulatedPens(context: Context) : PenRadio {
    private val pens = listOf(SimulatedPen(context, 1), SimulatedPen(context, 2))
    override val available = true
    override fun start(onFound: (Candidate) -> Unit, onFailed: () -> Unit): Boolean { pens.forEach { it.start(onFound, onFailed) }; return true }
    override fun stop() = pens.forEach { it.stop() }
    override fun connector(address: String, log: FrameLog) = pens.firstNotNullOfOrNull { it.connector(address, log) }
}
