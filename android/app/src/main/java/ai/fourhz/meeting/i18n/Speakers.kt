package ai.fourhz.meeting.i18n

import ai.fourhz.meeting.R
import ai.fourhz.meeting.stream.MeetingReducer

/**
 * 说话人名字的显示。会议文件里存的默认名是语言无关的标记（「说话人N」、「未确认说话人」，老版本就这样存），
 * 显示时按当前语言换成「说话人 N / Speaker N」；用户起的名字原样显示。存储和比较一律用原始值，只在显示时调用这里。
 */
object Speakers {
    private val defaultName = Regex("^说话人\\s*(\\d+)$")

    fun display(name: String?, label: Int? = null): String {
        val n = name?.trim().orEmpty()
        if (n == MeetingReducer.UNASSIGNED) return tr(R.string.speaker_unassigned)
        defaultName.matchEntire(n)?.let { return tr(R.string.speaker_n, it.groupValues[1].toInt()) }
        if (n.isNotEmpty()) return n
        return if (label != null) tr(R.string.speaker_n, label) else tr(R.string.speaker_unassigned)
    }

    /** 是不是还没起过名字（默认名或空）。 */
    fun isDefault(name: String?) = name.isNullOrBlank() || defaultName.matches(name.trim())

    val unassigned get() = tr(R.string.speaker_unassigned)
}
