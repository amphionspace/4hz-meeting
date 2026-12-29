package ai.fourhz.meeting.service

import ai.fourhz.meeting.MainActivity
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import ai.fourhz.meeting.audio.FileSource
import ai.fourhz.meeting.audio.MicSource
import ai.fourhz.meeting.stream.ImportStage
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
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(ai.fourhz.meeting.i18n.Locales.wrap(newBase))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { MeetingController.requestStop(); return START_NOT_STICKY }
        if (MeetingController.busy) return START_NOT_STICKY
        val importUri = intent?.getStringExtra(EXTRA_IMPORT)?.let(Uri::parse)
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: ""
        // 导入时用户可以单独选总结方式："off" 不总结，"模板id|模型id" 用指定的；没给就按设置里的会后自动总结
        val summary = intent?.getStringExtra(EXTRA_SUMMARY)
        val startedAt = intent?.getLongExtra(EXTRA_STARTED, 0L)?.takeIf { it > 0 }
        createChannel()
        val type = if (importUri != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTIFICATION, notification(getString(if (importUri != null) R.string.service_preparing_import else R.string.service_recording), 0, 0), type)
        else startForeground(NOTIFICATION, notification(getString(R.string.service_recording), 0, 0))
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meeting:recording").apply { acquire(5 * 3600 * 1000L) }

        val app = application as MeetingApp
        val s = app.settings
        val chosen = summary?.takeIf { it != "off" }?.split('|')?.let { (t, m) -> s.templates.firstOrNull { it.id == t }?.let { tpl -> s.models.firstOrNull { it.id == m }?.let { tpl to it } } }
        val auto = if (summary == null && s.summaryAuto) s.templates.firstOrNull { it.id == s.summaryTemplateId }?.let { tpl -> s.models.firstOrNull { it.id == s.summaryModelId }?.let { tpl to it } } else null
        val plan = chosen ?: auto
        MeetingController.accepting()
        Thread({
            try {
                // 只用当前应用中同一份录音的旧稿作比对。外部选择的文件即使同名也不能混入。
                val previous = importUri?.takeIf { it.scheme == "file" }?.path?.let { path ->
                    val file = java.io.File(path)
                    val sourceId = file.parentFile?.name ?: return@let null
                    if (file == app.store.audio(sourceId)) app.store.load(sourceId) else null
                }
                val id = MeetingController.run(s, app.store, importUri != null, title, plan?.first?.name, startedAt, previous) {
                    if (importUri != null) FileSource.decode(this, importUri) else ai.fourhz.meeting.DebugHooks.micStandIn(this) ?: MicSource(this, s.inputDevice)
                }
                if (plan != null && app.store.load(id)?.lines?.any { it.text.isNotBlank() } == true)
                    ai.fourhz.meeting.summary.SummaryJobs.start(app, id, plan.first, plan.second, auto = true)
            } catch (e: Exception) {
                MeetingController.failed(e)
            } finally {
                MeetingController.publishSaved()
                scope.launch { stopSelf() }
            }
        }, "meeting").start()

        scope.launch {
            MeetingController.state.collect { s ->
                if (s.phase == Phase.IDLE) return@collect
                val text = when {
                    s.phase == Phase.FINISHING -> getString(R.string.service_finishing)
                    s.imported -> getString(s.importStage.label())
                    else -> getString(R.string.service_recording_time, MeetingReducer.clock(s.elapsed))
                }
                val total = if (s.imported) 0 else s.total?.toInt() ?: 0
                // 状态每秒会发布多次，只在通知内容变化时更新，避免超过系统每秒 5 次的上限被丢弃
                val shown = Triple(text, s.elapsed.toInt(), total)
                if (shown == lastShown) return@collect
                lastShown = shown
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION, notification(text, s.elapsed.toInt(), total))
            }
        }
        return START_NOT_STICKY
    }

    private var lastShown: Triple<String, Int, Int>? = null

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.service_channel_meeting), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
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
            .addAction(Notification.Action.Builder(null, getString(R.string.service_end), stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "meeting"
        private const val NOTIFICATION = 1
        private const val ACTION_STOP = "stop"
        private const val EXTRA_IMPORT = "import"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUMMARY = "summary"
        private const val EXTRA_STARTED = "started"

        fun startMeeting(context: Context) = context.startForegroundService(Intent(context, MeetingService::class.java))
        /** [summary]："off" 不总结；"模板id|模型id" 转写完用它们总结；null 按设置里的「会后自动总结」。 */
        /** [startedAt]：录音实际开始的时刻，会议列表按它显示时间（背贴录音用）。 */
        fun startImport(context: Context, uri: Uri, title: String, summary: String?, startedAt: Long? = null) =
            context.startForegroundService(Intent(context, MeetingService::class.java).putExtra(EXTRA_IMPORT, uri.toString()).putExtra(EXTRA_TITLE, title)
                .apply { if (summary != null) putExtra(EXTRA_SUMMARY, summary) }
                .apply { if (startedAt != null) putExtra(EXTRA_STARTED, startedAt) })
        fun stop(context: Context) = context.startService(Intent(context, MeetingService::class.java).setAction(ACTION_STOP))
    }
}


internal fun ImportStage.label() = when (this) {
    ImportStage.PREPARING -> R.string.service_preparing_import
    ImportStage.UPLOADING -> R.string.import_uploading
    ImportStage.QUEUED -> R.string.import_queued
    ImportStage.RUNNING -> R.string.import_processing
    ImportStage.RETRYING -> R.string.import_retrying
    ImportStage.CANCELLING -> R.string.import_cancelling
    ImportStage.SAVING -> R.string.service_finishing
}
