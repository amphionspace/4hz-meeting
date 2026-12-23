package ai.fourhz.meeting.audio

import ai.fourhz.meeting.i18n.tr
import ai.fourhz.meeting.R
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder

/** 每帧 100 ms：16 kHz 单声道 s16le = 3200 字节。 */
const val FRAME_BYTES = 3200

/** 一个音频来源：麦克风或导入的文件。按 100 ms 一帧交出 PCM。 */
interface AudioSource {
    /** 读下一帧，返回读到的字节数；-1 表示结束。 */
    fun read(frame: ByteArray): Int
    fun close()
    /** 导入文件的总时长（秒）；麦克风为 null。 */
    val totalSeconds: Double?
}

/**
 * 麦克风：AudioRecord 直接拿 16 kHz 单声道 16 位，不用重采样。
 * 可以指定收音设备（录音笔、背贴、USB / 蓝牙麦克风），开会中也能换；选的设备断开时系统自动回到手机麦克风，
 * 再连上时切回去。[onInput] 报告实际在用的设备和要告诉用户的变化（主线程回调）。
 */
class MicSource @SuppressLint("MissingPermission") constructor(private val context: Context, preferredKey: String) : AudioSource {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val record: AudioRecord
    @Volatile private var wanted = preferredKey
    private var bluetooth = false
    private var savedMode = AudioManager.MODE_NORMAL
    private var lastLabel: String? = null
    private var stopWatching: () -> Unit = {}
    private var closed = false
    var onInput: (label: String, notice: String?) -> Unit = { _, _ -> }

    init {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME_BYTES * 4))
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); throw IllegalStateException("mic unavailable") }
        applyPreference()
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) { release(); throw IllegalStateException("mic busy") }
    }

    /** 开始报告：先报一次当前设备，之后跟着路由和插拔变化报。 */
    fun watch(listener: (label: String, notice: String?) -> Unit) {
        onInput = listener
        main.post {
            if (closed) return@post
            record.addOnRoutingChangedListener({ report(null) }, main)
            var known = InputDevices.list(context).map { it.key }.toSet()
            stopWatching = InputDevices.watch(context) {
                if (closed) return@watch
                val now = InputDevices.list(context)
                val keys = now.map { it.key }.toSet()
                val wantedDevice = now.firstOrNull { it.key == wanted }
                when {
                    wanted != InputDevices.AUTO && wanted in known && wanted !in keys -> { applyPreference(); report(tr(R.string.input_disconnected)) }
                    wantedDevice != null && wanted !in known -> { applyPreference(); report(tr(R.string.input_switched_back, wantedDevice.label)) }
                }
                known = keys
            }
            report(InputDevices.find(context, wanted).let { if (wanted != InputDevices.AUTO && it == null) tr(R.string.input_missing) else null })
        }
    }

    /** 开会中换设备。 */
    fun select(key: String) = main.post { if (!closed) { wanted = key; applyPreference(); report(null) } }

    private fun applyPreference() {
        val device = InputDevices.find(context, wanted)
        useBluetooth(device?.takeIf { it.kind == InputDevice.Kind.BLUETOOTH })
        record.setPreferredDevice(device?.info)
    }

    /** 蓝牙耳机的麦克风要走通话链路（SCO）才会出声，只在选了蓝牙时打开，换走或结束时关掉。 */
    private fun useBluetooth(device: InputDevice?) {
        try {
            if (device == null) {
                if (!bluetooth) return
                bluetooth = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) manager.clearCommunicationDevice()
                else @Suppress("DEPRECATION") { manager.isBluetoothScoOn = false; manager.stopBluetoothSco() }
                manager.mode = savedMode
                return
            }
            if (!bluetooth) savedMode = manager.mode
            bluetooth = true
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.availableCommunicationDevices.firstOrNull { it.type == device.info.type && it.productName == device.info.productName }
                    ?.let { manager.setCommunicationDevice(it) }
            } else @Suppress("DEPRECATION") { manager.startBluetoothSco(); manager.isBluetoothScoOn = true }
        } catch (_: Exception) { /* 个别机型不让切，留在系统默认设备上，界面显示实际在用的 */ }
    }

    private fun report(notice: String?) {
        val label = record.routedDevice?.let(InputDevices::describe)?.label ?: InputDevices.find(context, wanted)?.label ?: tr(R.string.input_builtin)
        if (label == lastLabel && notice == null) return
        lastLabel = label
        onInput(label, notice)
    }

    override val totalSeconds: Double? = null
    override fun read(frame: ByteArray): Int {
        var got = 0
        while (got < frame.size) {
            val n = record.read(frame, got, frame.size - got)
            if (n <= 0) return if (got > 0) got else -1
            got += n
        }
        return got
    }
    override fun close() { try { record.stop() } catch (_: Exception) {}; main.post { release() } }

    private fun release() {
        if (closed) return
        closed = true
        stopWatching()
        useBluetooth(null)
        record.release()
    }
}

/**
 * 导入的音频文件：先用 MediaCodec 整个解码成 16 kHz 单声道 PCM 存到缓存文件（下混、线性重采样），再按帧读出。
 * 解码在开始前完成，解不开的文件当场就能提示用户。
 */
class FileSource private constructor(private val pcm: File) : AudioSource {
    private val input = pcm.inputStream().buffered()
    override val totalSeconds: Double = pcm.length() / 32000.0
    override fun read(frame: ByteArray): Int {
        var got = 0
        while (got < frame.size) {
            val n = input.read(frame, got, frame.size - got)
            if (n <= 0) break
            got += n
        }
        return if (got == 0) -1 else got
    }
    override fun close() { input.close(); pcm.delete() }

    companion object {
        /** 最长 4 小时。 */
        const val MAX_SECONDS = 4 * 3600

        fun decode(context: Context, uri: Uri): FileSource {
            val out = File(context.cacheDir, "import-${System.currentTimeMillis()}.pcm")
            val extractor = MediaExtractor()
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IllegalArgumentException("no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val resampler = Resampler()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var written = 0L
            FileOutputStream(out).buffered().use { sink ->
                while (true) {
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        codec.outputFormat.let { rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                    } else if (o >= 0) {
                        val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val shorts = ShortArray(info.size / 2); buf.asShortBuffer().get(shorts)
                        val bytes = resampler.process(shorts, channels, rate)
                        sink.write(bytes); written += bytes.size
                        codec.releaseOutputBuffer(o, false)
                        if (written > MAX_SECONDS * 32000L) { out.delete(); throw IllegalArgumentException("too long") }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            codec.stop(); codec.release(); extractor.release()
            if (written < 32000) { out.delete(); throw IllegalArgumentException("too short") }
            return FileSource(out)
        }
    }
}

/** 下混成单声道并线性重采样到 16 kHz（跨块保持相位：上一块的最后一个采样接在这一块前面）。 */
class Resampler {
    private var position = 1.0 // 相对于 [上一块最后一个采样] + 这一块 的下标；第一块前面没有采样，从 1 开始
    private var previous = 0.0
    fun process(interleaved: ShortArray, channels: Int, rate: Int): ByteArray {
        val frames = interleaved.size / channels
        if (frames == 0) return ByteArray(0)
        val samples = DoubleArray(frames + 1)
        samples[0] = previous
        for (f in 0 until frames) { var s = 0.0; for (c in 0 until channels) s += interleaved[f * channels + c]; samples[f + 1] = s / channels }
        val step = rate / 16000.0
        val out = java.io.ByteArrayOutputStream(((frames / step) * 2 + 4).toInt())
        // 整数位置可直接输出末采样。16 kHz 恰好整帧的文件不能在结尾少一个采样。
        while (position <= frames) {
            val i = position.toInt(); val frac = position - i
            val v = (samples[i] + (samples[minOf(i + 1, frames)] - samples[i]) * frac).toInt().coerceIn(-32768, 32767)
            out.write(v and 0xff); out.write((v shr 8) and 0xff)
            position += step
        }
        position -= frames
        previous = samples[frames]
        return out.toByteArray()
    }
}
