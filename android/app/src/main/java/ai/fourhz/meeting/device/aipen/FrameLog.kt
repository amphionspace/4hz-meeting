package ai.fourhz.meeting.device.aipen

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * 收发帧诊断记录。vivo 等机型屏蔽第三方 App 的 logcat，真机排查靠这份文件。
 *
 * 默认关闭。开启：`adb shell touch /sdcard/Android/data/ai.fourhz.meeting/files/pen/trace.on`，
 * 重新连接背贴后生效；记录在同目录 trace.log（超过 1 MB 轮转为 trace.old.log）。
 * 只记十六进制帧，音频包只记包头，不含录音内容；写文件在单独线程，不占主线程。
 */
internal class FrameLog(dir: File?) {
    private val file = dir?.let { File(it, "trace.log") }?.takeIf { File(dir, "trace.on").exists() }
    private val writer = file?.let { Executors.newSingleThreadExecutor { r -> Thread(r, "device-log").apply { isDaemon = true } } }
    private val start = System.currentTimeMillis()
    val enabled get() = file != null

    fun event(text: String) = write { "-- $text" }

    fun frame(direction: String, uuid: UUID, bytes: ByteArray) = write {
        val channel = uuid.toString().substring(4, 8)
        val shown = if (AiPenCodec.isAudio(bytes)) bytes.copyOf(minOf(6, bytes.size)) else bytes
        "$direction $channel len=${bytes.size} " + shown.joinToString(" ") { "%02x".format(it) }
    }

    private fun write(line: () -> String) {
        val target = file ?: return
        val now = System.currentTimeMillis()
        val text = line()
        writer?.execute {
            runCatching {
                if (target.length() > 1_000_000) target.renameTo(File(target.parentFile, "trace.old.log"))
                val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date(now))
                target.appendText("$stamp +${now - start} $text\n")
            }
        }
    }
}
