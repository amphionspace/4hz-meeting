package ai.fourhz.meeting.device

import ai.fourhz.meeting.device.aipen.AiPenScanner
import ai.fourhz.meeting.device.aipen.PenRadio
import android.content.Context

/** 正式包只用真机蓝牙；模拟背贴只在调试包里（src/debug）。 */
internal object PenRadios {
    fun create(context: Context): PenRadio = AiPenScanner(context)
}
