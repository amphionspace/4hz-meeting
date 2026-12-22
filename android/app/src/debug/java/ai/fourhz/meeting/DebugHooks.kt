package ai.fourhz.meeting

import ai.fourhz.meeting.audio.AudioSource
import ai.fourhz.meeting.audio.FileSource
import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * 调试包启动钩子（仅 debug）：外部文件目录有 debug/connection.key 时，把它作为转写服务密钥保存（加密存储），随即删除文件。
 * 用于模拟器自动化验证：密钥只经 adb push 文件传入，不出现在命令行和日志里。
 */
internal object DebugHooks {
    fun install(app: MeetingApp) {
        val file = File(app.getExternalFilesDir("debug"), "connection.key")
        if (!file.isFile) return
        val key = runCatching { file.readText().trim() }.getOrDefault("")
        file.delete()
        if (key.isNotEmpty()) {
            app.settings.saveConnection(app.settings.streamUrl, key)
            Log.i("DebugHooks", "connection key installed")
        }
    }

    /** 外部文件目录有 debug/mic.wav 时，会议用它代替麦克风（按实时速度出帧），在模拟器上重复验证会中实时文字。 */
    fun micStandIn(context: Context): AudioSource? {
        val file = File(context.getExternalFilesDir("debug"), "mic.wav")
        if (!file.isFile) return null
        Log.i("DebugHooks", "meeting uses debug/mic.wav instead of the microphone")
        val source = FileSource.decode(context, Uri.fromFile(file))
        // 像麦克风一样：按实时速度出帧，不报总时长（断线时不暂停，音频照常进来）
        return object : AudioSource {
            private val begin = System.nanoTime()
            private var frames = 0L
            override val totalSeconds: Double? = null
            override fun close() = source.close()
            override fun read(frame: ByteArray): Int {
                val wait = begin + ++frames * 100_000_000L - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000)
                return source.read(frame)
            }
        }
    }
}
