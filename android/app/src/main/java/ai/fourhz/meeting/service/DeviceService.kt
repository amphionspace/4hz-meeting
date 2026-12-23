package ai.fourhz.meeting.service

import ai.fourhz.meeting.MainActivity
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 前台服务：背贴录音进行中、或正在从背贴取回录音时保持进程存活（类型 connectedDevice，不占用手机麦克风）。
 * 没有需要保活的事情时自行结束。
 */
class DeviceService : Service() {
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(ai.fourhz.meeting.i18n.Locales.wrap(newBase))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as MeetingApp
        if (!started) {
            started = true
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.service_channel_pen), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            val first = notification(getString(R.string.service_channel_pen))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(NOTIFICATION, first)
            scope.launch {
                // 设备状态在下载时每秒变化多次：先算出通知文字（进度按 5% 取整），只在文字变化时更新通知。
                app.penMeetings.state.combine(app.devices.state) { pen, device ->
                    if (!pen.active) return@combine null
                    val downloading = pen.syncs.firstOrNull { it.phase == SyncPhase.DOWNLOADING }
                    when {
                        pen.live != null && device.recorder?.mode?.name == "PAUSED" -> getString(R.string.service_pen_paused)
                        pen.live != null && !device.connected -> getString(R.string.service_pen_disconnected)
                        pen.live != null -> getString(R.string.service_pen_recording)
                        downloading != null -> getString(R.string.service_pen_downloading, ((downloading.progress ?: 0f) * 20).toInt() * 5)
                        else -> getString(R.string.service_pen_waiting)
                    }
                }.distinctUntilChanged().collect { text ->
                    if (text == null) stopSelf()
                    else (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION, notification(text))
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "device"
        private const val NOTIFICATION = 2

        /** 有需要保活的事情时启动；在后台被系统拒绝启动前台服务时忽略（回到前台后会再次启动）。 */
        internal fun sync(context: Context) {
            if (!(context.applicationContext as MeetingApp).penMeetings.state.value.active) return
            runCatching { context.startForegroundService(Intent(context, DeviceService::class.java)) }
        }
    }
}
