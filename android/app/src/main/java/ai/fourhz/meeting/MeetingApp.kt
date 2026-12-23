package ai.fourhz.meeting

import ai.fourhz.meeting.data.MeetingStore
import ai.fourhz.meeting.device.DeviceManager
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.service.MeetingController
import ai.fourhz.meeting.i18n.Locales
import android.app.Application
import android.content.Context
import android.content.res.Configuration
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

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Locales.wrap(base))

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Locales.refresh(Locales.wrap(this))
    }

    override fun onCreate() {
        super.onCreate()
        Locales.init(this)
        settings = Settings(this)
        store = MeetingStore(this)
        DebugHooks.install(this)
        if (!MeetingController.busy) recovered = store.recoverInterrupted().size
        if (BuildConfig.DEVICES) {
            devices.start()
            penMeetings.start()
        }
    }
}
