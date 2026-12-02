package ai.fourhz.meeting.service

import ai.fourhz.meeting.MainActivity
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import ai.fourhz.meeting.audio.FileSource
import ai.fourhz.meeting.audio.MicSource
import ai.fourhz.meeting.stream.MeetingReducer
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 前台服务：录音或导入转写期间保持运行，锁屏、切后台都不停（Android 14 起要声明 microphone 类型）。
 * 通知栏常驻进度和「结束」按钮。
 */
class MeetingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { MeetingController.requestStop(); return START_NOT_STICKY }
        if (MeetingController.busy) return START_NOT_STICKY
        val importUri = intent?.getStringExtra(EXTRA_IMPORT)?.let(Uri::parse)
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: ""
        createChannel()
        val type = if (importUri != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION, notification(if (importUri != null) "正在准备导入的录音" else "会议录音中", 0, 0), type)
        else startForeground(NOTIFICATION, notification("会议录音中", 0, 0))
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meeting:recording").apply { acquire(5 * 3600 * 1000L) }

        val app = application as MeetingApp
        Thread({
            try {
                val id = MeetingController.run(app.settings, app.store, app.people, importUri != null, title) {
                    if (importUri != null) FileSource.decode(this, importUri) else MicSource(this, app.settings.inputDevice)
                }
                ai.fourhz.meeting.summary.SummaryJobs.autoSummarize(app, id)
            } catch (e: Exception) {
                MeetingController.failed(e)
            } finally {
                scope.launch { stopSelf() }
            }
        }, "meeting").start()

        scope.launch {
            MeetingController.state.collect { s ->
                if (s.phase == Phase.IDLE) return@collect
                val text = when {
                    s.phase == Phase.FINISHING -> "正在整理最后几句"
                    s.imported -> "导入转写中 ${MeetingReducer.clock(s.elapsed)} / ${MeetingReducer.clock(s.total ?: 0.0)}"
                    else -> "会议录音中 ${MeetingReducer.clock(s.elapsed)}"
                }
                val total = s.total?.toInt() ?: 0
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION, notification(text, s.elapsed.toInt(), total))
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "会议录音", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
    }

    private fun notification(text: String, progress: Int, max: Int): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, MeetingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .apply { if (max > 0) setProgress(max, progress, false) }
            .addAction(Notification.Action.Builder(null, "结束", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "meeting"
        private const val NOTIFICATION = 1
        private const val ACTION_STOP = "stop"
        private const val EXTRA_IMPORT = "import"
        private const val EXTRA_TITLE = "title"

        fun startMeeting(context: Context) = context.startForegroundService(Intent(context, MeetingService::class.java))
        fun startImport(context: Context, uri: Uri, title: String) =
            context.startForegroundService(Intent(context, MeetingService::class.java).putExtra(EXTRA_IMPORT, uri.toString()).putExtra(EXTRA_TITLE, title))
        fun stop(context: Context) = context.startService(Intent(context, MeetingService::class.java).setAction(ACTION_STOP))
    }
}
