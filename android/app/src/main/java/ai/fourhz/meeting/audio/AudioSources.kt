package ai.fourhz.meeting.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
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

/** 麦克风：AudioRecord 直接拿 16 kHz 单声道 16 位，不用重采样。 */
class MicSource @SuppressLint("MissingPermission") constructor() : AudioSource {
    private val record: AudioRecord
    init {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME_BYTES * 4))
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); throw IllegalStateException("mic unavailable") }
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) { record.release(); throw IllegalStateException("mic busy") }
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
    override fun close() { try { record.stop() } catch (_: Exception) {}; record.release() }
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
        while (position + 1 < samples.size) {
            val i = position.toInt(); val frac = position - i
            val v = (samples[i] + (samples[i + 1] - samples[i]) * frac).toInt().coerceIn(-32768, 32767)
            out.write(v and 0xff); out.write((v shr 8) and 0xff)
            position += step
        }
        position -= frames
        previous = samples[frames]
        return out.toByteArray()
    }
}
