package ai.fourhz.meeting.device

import ai.fourhz.meeting.device.aipen.AiPenScanner
import ai.fourhz.meeting.device.aipen.PenRadio
import ai.fourhz.meeting.device.sim.SimulatedPens
import android.content.Context
import java.io.File

/**
 * 调试包：外部文件目录下有 pen/simulate.on 时改用模拟背贴（模拟器上验证背贴流程），否则用真机蓝牙。
 * 开启：adb shell touch /sdcard/Android/data/ai.fourhz.meeting/files/pen/simulate.on，然后重启 App。
 */
internal object PenRadios {
    fun create(context: Context): PenRadio {
        val flag = File(context.getExternalFilesDir("pen"), "simulate.on")
        android.util.Log.i("PenRadios", "simulate flag ${flag.path} exists=${flag.exists()}")
        return if (flag.exists()) SimulatedPens(context) else AiPenScanner(context)
    }
}
