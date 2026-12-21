package ai.fourhz.meeting

import ai.fourhz.meeting.data.MeetingStore
import ai.fourhz.meeting.device.DeviceManager
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.service.MeetingController
import android.app.Application
import kotlinx.coroutines.MainScope

class MeetingApp : Application() {
    internal val devices by lazy { DeviceManager(this, MainScope(), ai.fourhz.meeting.device.PenRadios.create(this)) }
    internal val penMeetings by lazy { ai.fourhz.meeting.service.PenMeetings(this, MainScope()) }
    lateinit var settings: Settings
        private set
    lateinit var store: MeetingStore
        private set
    /** 启动时找回的、上次意外中断的会议数。 */
    var recovered = 0

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        store = MeetingStore(this)
        DebugHooks.install(this)
        if (!MeetingController.busy) recovered = store.recoverInterrupted().size
        devices.start()
        penMeetings.start()
    }
}
