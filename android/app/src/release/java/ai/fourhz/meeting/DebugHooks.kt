package ai.fourhz.meeting

/** 正式包没有调试钩子。 */
internal object DebugHooks {
    @Suppress("UNUSED_PARAMETER")
    fun install(app: MeetingApp) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun micStandIn(context: android.content.Context): ai.fourhz.meeting.audio.AudioSource? = null
}
