package ai.fourhz.meeting.ui

import ai.fourhz.meeting.BuildConfig

import androidx.compose.ui.res.stringResource
import ai.fourhz.meeting.R
import ai.fourhz.meeting.MeetingApp
import androidx.compose.foundation.lazy.rememberLazyListState
import ai.fourhz.meeting.service.MeetingController
import ai.fourhz.meeting.service.MeetingService
import ai.fourhz.meeting.service.Phase
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 页面：欢迎 → 连接服务 → 会议列表；设置、会议详情从列表进入，会议中盖在最上面。 */
sealed interface Route {
    data object Welcome : Route
    data class Connect(val fromSettings: Boolean) : Route
    data object Home : Route
    data object Settings : Route
    /** [line]/[query]：从搜索打开，定位到这句并只播这一句；[back] 为返回去处（默认首页）。 */
    data class Detail(val id: String, val summaryTab: Boolean = false, val line: Int? = null, val query: String? = null, val back: Route? = null) : Route
    data class Search(val query: String = "") : Route
}

@Composable
fun AppRoot(app: MeetingApp, offerReturns: Int = 0) {
    val context = LocalContext.current
    val live by MeetingController.state.collectAsStateWithLifecycle()
    fun accountRoute(): Route = when {
        MeetingController.busy -> Route.Home
        !app.settings.configured || app.settings.globalSession() == null -> Route.Connect(false)
        else -> Route.Home
    }
    var route by remember { mutableStateOf(if (app.settings.privacyAccepted) accountRoute() else Route.Welcome) }
    LaunchedEffect(offerReturns) {
        if (offerReturns > 0 && app.settings.privacyAccepted && !MeetingController.busy &&
            app.settings.globalSession() != null && route !is Route.Connect) {
            route = Route.Connect(fromSettings = false)
        }
    }
    val history = rememberLazyListState()
    var refresh by remember { mutableIntStateOf(0) }
    var ask by remember { mutableStateOf<Ask?>(null) }

    // 欢迎页和未登录表单固定白底，其余界面跟随系统深浅色。
    val activity = context as Activity
    val lightBars = !Palette.dark || (live.phase == Phase.IDLE &&
        (route == Route.Welcome || (route is Route.Connect && app.settings.globalSession() == null)))
    LaunchedEffect(activity, lightBars) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        bars.isAppearanceLightStatusBars = lightBars
        bars.isAppearanceLightNavigationBars = lightBars
    }

    // 录音时屏幕常亮（设置里可关）
    DisposableEffect(live.phase) {
        if (live.phase != Phase.IDLE && app.settings.keepScreenOn) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { }
    }
    // 保存好了：跳到这场会议的详情
    LaunchedEffect(live.savedId) {
        live.savedId?.let { route = Route.Detail(it, summaryTab = ai.fourhz.meeting.summary.SummaryJobs.running(it)); refresh++; MeetingController.consumeSaved() }
    }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val phonePermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        // 通知可选，麦克风授权成功即可开会。
        if (grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) beginMeeting(app, context, onAsk = { ask = it })
        else if (!activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) ask = Ask.MicDenied
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) ask = Ask.ConfirmImport(uri, displayName(context, uri), retranscribe = false)
    }

    // 设备功能关闭时不创建设备层（不碰蓝牙），状态恒为空闲。
    val pen = if (BuildConfig.DEVICES) app.penMeetings.state.collectAsState().value else ai.fourhz.meeting.service.PenMeetingState()
    val device = if (BuildConfig.DEVICES) app.devices.state.collectAsState().value else ai.fourhz.meeting.device.DeviceState()

    /** 用手机麦克风开会（原来的流程）。 */
    fun startPhoneMeeting() {
        if (!app.settings.configured) { route = Route.Connect(fromSettings = false); return }
        val missing = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) beginMeeting(app, context, onAsk = { ask = it })
        else phonePermissions.launch(missing.toTypedArray())
    }

    /** 开始会议：背贴连着就用背贴录（不需要麦克风权限、联网或已配置转写）；背贴在等唤醒就提示按键；否则用手机。 */
    fun startMeeting() {
        if (!BuildConfig.DEVICES) return startPhoneMeeting()
        when (device.link) {
            is ai.fourhz.meeting.device.Link.Connected -> {
                if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                app.penMeetings.begin()
            }
            is ai.fourhz.meeting.device.Link.Waiting, is ai.fourhz.meeting.device.Link.Connecting -> ask = Ask.PenAsleep
            else -> startPhoneMeeting()
        }
    }
    fun startImport() {
        if (!app.settings.configured) { route = Route.Connect(fromSettings = false); return }
        pickFile.launch(arrayOf("audio/*"))
    }

    if (live.phase != Phase.IDLE) {
        if (live.imported) ImportScreen(live) else LiveScreen(live, app.settings.readySeconds, app.settings)
    } else if (BuildConfig.DEVICES && pen.showing) {
        ai.fourhz.meeting.ui.device.PenMeetingScreen(app)
    } else when (val r = route) {
        Route.Welcome -> WelcomeScreen { app.settings.privacyAccepted = true; route = accountRoute() }
        is Route.Connect -> {
            val parent = if (r.fromSettings) Route.Settings else Route.Home
            ConnectScreen(app.settings, canSkip = !r.fromSettings, onBack = { route = parent }, onDone = { route = parent })
        }
        is Route.Detail -> DetailScreen(app, r.id, r.summaryTab, r.line, r.query, onBack = { route = r.back ?: Route.Home; refresh++ }, onRetranscribe = { uri, title ->
            ask = Ask.ConfirmImport(uri, title, retranscribe = true)
        }, onOpenSettings = { route = Route.Settings })
        Route.Home -> MeetingListScreen(app, refresh, Modifier.navigationBarsPadding(), error = live.error, onDismissError = MeetingController::clearError,
            history = history,
            onStart = ::startMeeting, onImport = ::startImport, onOpen = { route = Route.Detail(it) }, onSettings = { route = Route.Settings },
            onConnect = { route = Route.Connect(fromSettings = false) }, onSearch = { route = Route.Search() })
        is Route.Search -> SearchScreen(app, r.query, Modifier.navigationBarsPadding(), onBack = { route = Route.Home },
            onOpen = { id, line, query -> route = Route.Detail(id, line = line, query = query, back = Route.Search(query)) })
        Route.Settings -> SettingsScreen(app, Modifier.navigationBarsPadding(), onStart = ::startMeeting, onBack = { route = Route.Home; refresh++ },
            onConnect = { route = Route.Connect(fromSettings = true) }, onCleared = { refresh++ })
    }

    when (val a = ask) {
        null -> Unit
        Ask.MicDenied -> AlertDialog(onDismissRequest = { ask = null },
            title = { Text(stringResource(R.string.app_mic_title)) }, text = { Text(stringResource(R.string.app_mic_text)) },
            confirmButton = { TextButton({ ask = null; context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }) { Text(stringResource(R.string.app_open_settings)) } },
            dismissButton = { TextButton({ ask = null }) { Text(stringResource(R.string.app_cancel)) } })
        Ask.Offline -> AlertDialog(onDismissRequest = { ask = null },
            title = { Text(stringResource(R.string.app_offline_title)) }, text = { Text(stringResource(R.string.app_offline_text)) },
            confirmButton = { TextButton({ ask = null; MeetingService.startMeeting(context) }) { Text(stringResource(R.string.app_record_only)) } },
            dismissButton = { TextButton({ ask = null }) { Text(stringResource(R.string.app_cancel)) } })
        Ask.PenAsleep -> {
            // 背贴连上就直接开始，不用再点一次。
            LaunchedEffect(device.link) { if (device.connected) { ask = null; app.penMeetings.begin() } }
            AlertDialog(onDismissRequest = { ask = null },
                title = { Text(stringResource(R.string.app_pen_title)) }, text = { Text(stringResource(R.string.app_pen_text)) },
                confirmButton = { TextButton({ ask = null; startPhoneMeeting() }) { Text(stringResource(R.string.app_use_phone)) } },
                dismissButton = { TextButton({ ask = null }) { Text(stringResource(R.string.app_cancel)) } })
        }
        is Ask.ConfirmImport -> ImportSheet(app, a.uri, a.title, a.retranscribe, onDismiss = { ask = null }, onOpenSettings = { ask = null; route = Route.Settings })
    }
}

sealed interface Ask {
    data object MicDenied : Ask
    data object Offline : Ask
    data object PenAsleep : Ask
    data class ConfirmImport(val uri: Uri, val title: String, val retranscribe: Boolean) : Ask
}

private fun beginMeeting(app: MeetingApp, context: android.content.Context, onAsk: (Ask) -> Unit) {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    if (!online) onAsk(Ask.Offline) else MeetingService.startMeeting(context)
}

private fun displayName(context: android.content.Context, uri: Uri): String {
    try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: SecurityException) {}
    return context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
    } ?: context.getString(R.string.import_default_title)
}
