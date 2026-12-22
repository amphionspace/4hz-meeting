package ai.fourhz.meeting.device

/** 多台背贴时的选择规则（纯函数，便于单测）。 */
internal object PenChoice {
    /**
     * 后台等哪些背贴唤醒：有背贴会议在进行时只等这场会议用的那台（不让别的背贴占住唯一的连接）；
     * 否则等所有已保存的，最近用过的在前。会议用的背贴已被移除时，退回等所有的。
     */
    fun toAwait(known: List<SavedDevice>, owner: String?): List<SavedDevice> =
        owner?.let { o -> known.filter { it.address == o }.ifEmpty { null } } ?: known
}
