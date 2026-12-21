package ai.fourhz.meeting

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
}
