package ai.fourhz.meeting.audio

import ai.fourhz.meeting.data.MeetingStore
import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.data.VoiceError
import ai.fourhz.meeting.i18n.Lang
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

object VoiceSample {
    /** 解析服务返回的单声道 PCM16 WAV。参考音频可能含附加块或使用 48 kHz。 */
    fun reference(encoded: String, minSeconds: Int): ByteArray? = runCatching {
        val bytes = Base64.getDecoder().decode(encoded)
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (input.int != 0x46464952) return null
        input.int
        if (input.int != 0x45564157) return null
        var rate = 0
        while (input.remaining() >= 8) {
            val type = input.int
            val size = input.int
            if (size !in 0..input.remaining()) return null
            val start = input.position()
            when (type) {
                0x20746d66 -> { // fmt
                    if (size < 16 || input.short.toInt() != 1 || input.short.toInt() != 1) return null
                    rate = input.int
                    if (rate !in 8000..192000 || input.getShort(start + 14).toInt() != 16) return null
                }
                0x61746164 -> { // data
                    if (rate == 0 || size < minSeconds * rate * 2) return null
                    val n = minOf(size, 20 * rate)
                    return MeetingStore.wavHeader(n.toLong(), rate) + bytes.copyOfRange(start, start + n)
                }
            }
            input.position(start + size + size % 2)
        }
        null
    }.getOrNull()

    /** 没有足够长的独立参考时，从原始会议取属于本人的片段，跳过其他人说话的时间。 */
    fun meeting(audio: File, lines: List<SavedLine>, speaker: String, minSeconds: Int = 5, maxSeconds: Int = 10): ByteArray? {
        if (!audio.isFile || speaker.isBlank()) return null
        val sorted = lines.sortedBy { it.start }
        val pcm = ByteArrayOutputStream()
        val header = if (audio.extension == "pcm") 0 else 44
        val limit = maxSeconds * 32000
        RandomAccessFile(audio, "r").use { input ->
            var end = 0L
            for (line in sorted) {
                if (line.speakerId != speaker || line.end <= line.start) continue
                if (sorted.any { it.speakerId != speaker && it.start < line.end && it.end > line.start }) continue
                val start = maxOf(end, (line.start * 16000).toLong() * 2)
                end = minOf(input.length() - header, (line.end * 16000).toLong() * 2)
                if (end <= start) { end = start; continue }
                val length = minOf(end - start, limit.toLong() - pcm.size()).toInt()
                input.seek(header + start)
                val chunk = ByteArray(length)
                input.readFully(chunk)
                pcm.write(chunk)
                if (pcm.size() == limit) break
            }
        }
        if (pcm.size() < minSeconds * 32000) return null
        return MeetingStore.wavHeader(pcm.size().toLong()) + pcm.toByteArray()
    }

    /** 将本应用的 16 kHz WAV 拆成互不重叠的 5–6 秒片段。 */
    fun split(wav: ByteArray): List<ByteArray> {
        val count = ((wav.size - 44) / 160000).coerceIn(0, 3)
        if (count == 0) return emptyList()
        val size = minOf(192000, (wav.size - 44) / count / 2 * 2)
        return List(count) { index ->
            val start = 44 + index * size
            MeetingStore.wavHeader(size.toLong()) + wav.copyOfRange(start, start + size)
        }
    }

    /** 每段注册样本的长度：6 秒 16 kHz PCM16。 */
    const val CLIP_BYTES = 192000
    private const val MIN_BYTES = 160000

    /** 注册录音的控制：界面改 [paused] 暂停 / 继续，[finish] 提前结束并保留已录的整段。 */
    class Control {
        @Volatile var paused = false
        @Volatile var finish = false
    }

    /** 0–1 的音量（按 -60 dB 到 0 dB 线性映射），给录音电平条用。 */
    fun level(frame: ByteArray, n: Int): Float {
        var sum = 0.0
        var count = 0
        var i = 0
        while (i + 1 < n) {
            val v = ((frame[i + 1].toInt() shl 8) or (frame[i].toInt() and 0xff)).toShort().toDouble()
            sum += v * v; count++; i += 2
        }
        if (count == 0) return 0f
        val rms = kotlin.math.sqrt(sum / count) / 32768.0
        val db = 20 * kotlin.math.log10(rms.coerceAtLeast(1e-6))
        return ((db + 60) / 60).toFloat().coerceIn(0f, 1f)
    }

    /** 把录到的 PCM 切成 6 秒一段；末尾不足 6 秒但够 5 秒的也算一段。 */
    fun clips(pcm: ByteArray): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var start = 0
        while (pcm.size - start >= MIN_BYTES) {
            val size = minOf(CLIP_BYTES, (pcm.size - start) / 2 * 2)
            out += MeetingStore.wavHeader(size.toLong()) + pcm.copyOfRange(start, start + size)
            start += size
        }
        return out
    }

    /**
     * 用麦克风录 [need] 段（每段 6 秒），连续录、可暂停。暂停时照常读麦克风但不保存。
     * [onFrame] 收到已录秒数和当前音量。少于 5 秒就结束时抛 [VoiceError]。
     */
    fun record(source: AudioSource, need: Int, control: Control, active: () -> Boolean, onFrame: (Double, Float) -> Unit): List<ByteArray> {
        try {
            val pcm = ByteArrayOutputStream()
            val frame = ByteArray(FRAME_BYTES)
            val limit = need * CLIP_BYTES
            while (active() && !control.finish && pcm.size() < limit) {
                val n = source.read(frame)
                if (n <= 0) break
                if (!control.paused) pcm.write(frame, 0, minOf(n, limit - pcm.size()))
                onFrame(pcm.size() / 32000.0, if (control.paused) 0f else level(frame, n))
            }
            val result = clips(pcm.toByteArray())
            if (result.isEmpty()) throw VoiceError(Lang.pick("录到的不到 5 秒，这段没有保存，请再录一次", "Recorded less than 5 s, so nothing was saved. Please record again"))
            return result
        } finally {
            source.close()
        }
    }

    fun read(source: AudioSource, active: () -> Boolean, progress: (Int) -> Unit): List<ByteArray> {
        try {
            val pcm = ByteArrayOutputStream()
            val frame = ByteArray(FRAME_BYTES)
            val limit = if (source.totalSeconds == null) 192000 else 576000
            while (active() && pcm.size() < limit) {
                val n = source.read(frame)
                if (n <= 0) break
                pcm.write(frame, 0, minOf(n, limit - pcm.size()))
                progress(pcm.size() / 32000)
            }
            if (pcm.size() < 160000) throw VoiceError(Lang.pick("有效录音不足 5 秒，请重新录制或选择其他音频", "Less than 5 s of usable audio. Record again or choose other audio"))

            return split(MeetingStore.wavHeader(pcm.size().toLong()) + pcm.toByteArray())
        } finally {
            source.close()
        }
    }
}
