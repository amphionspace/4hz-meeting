package ai.fourhz.meeting.device

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.FileInputStream

/** 取回的录音文件：检查能否播放、另存到用户选择的位置。 */
internal object RecordingFiles {
    /** 设备私有的 512 字节文件头以 "mark" 开头；跳过后若能识别出音轨即可播放。返回 (可播放, 音频起点)。 */
    fun inspect(file: File, size: Long): Pair<Boolean, Long> {
        val extractor = MediaExtractor()
        var offset = 0L
        val playable = try {
            FileInputStream(file).use { input ->
                val marker = ByteArray(4)
                if (input.read(marker) == 4 && marker.contentEquals("mark".toByteArray()) && size > 512) offset = 512
                extractor.setDataSource(input.fd, offset, size - offset)
                (0 until extractor.trackCount).any {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                }
            }
        } catch (_: Exception) {
            false
        } finally {
            extractor.release()
        }
        return playable to if (playable) offset else 0
    }

    fun save(context: Context, recording: PulledRecording, target: Uri) {
        recording.file.inputStream().use { input ->
            input.channel.position(recording.offset)
            checkNotNull(context.contentResolver.openOutputStream(target, "wt")).use { output ->
                check(input.copyTo(output) == recording.size - recording.offset)
            }
        }
    }
}
