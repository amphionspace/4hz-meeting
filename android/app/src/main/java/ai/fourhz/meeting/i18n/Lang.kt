package ai.fourhz.meeting.i18n

/**
 * 当前界面语言，给拿不到 Context 的纯逻辑用（总结提示词、内置模板、默认会议标题、转写整理里的标记）。
 * 由 [Locales] 在启动和切换语言时更新；单测里默认中文，和老行为一致。
 */
object Lang {
    @Volatile var zh: Boolean = true

    /** 按当前语言二选一。 */
    fun <T> pick(zh: T, en: T): T = if (this.zh) zh else en
}
