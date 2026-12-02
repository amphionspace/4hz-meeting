package ai.fourhz.meeting.ui

import ai.fourhz.meeting.MeetingApp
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 页面：欢迎 → 连接服务 → 首页（会议 / 设置）；会议中、会议详情盖在首页之上。 */
sealed interface Route {
    data object Welcome : Route
    data class Connect(val fromSettings: Boolean) : Route
    data object Home : Route
    data class Detail(val id: String, val remembered: Int = 0) : Route
}

@Composable
fun AppRoot(app: MeetingApp) {
    val context = LocalContext.current
    val live by MeetingController.state.collectAsStateWithLifecycle()
    var route by remember { mutableStateOf(if (!app.settings.privacyAccepted) Route.Welcome else Route.Home as Route) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var ask by remember { mutableStateOf<Ask?>(null) }

    // 录音时屏幕常亮（设置里可关）
    val activity = context as Activity
    DisposableEffect(live.phase) {
        if (live.phase != Phase.IDLE && app.settings.keepScreenOn) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { }
    }
    // 保存好了：跳到这场会议的详情
    LaunchedEffect(live.savedId) {
        live.savedId?.let { route = Route.Detail(it, live.remembered); refresh++; MeetingController.consumeSaved() }
    }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) beginMeeting(app, context, onAsk = { ask = it })
        else if (!activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) ask = Ask.MicDenied
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) ask = Ask.ConfirmImport(uri, displayName(context, uri))
    }

    fun startMeeting() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (!app.settings.configured) { route = Route.Connect(fromSettings = false); return }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) mic.launch(Manifest.permission.RECORD_AUDIO)
        else beginMeeting(app, context, onAsk = { ask = it })
    }
    fun startImport() {
        if (!app.settings.configured) { route = Route.Connect(fromSettings = false); return }
        pickFile.launch(arrayOf("audio/*"))
    }

    if (live.phase != Phase.IDLE) {
        LiveScreen(live, app.settings.readySeconds, app.settings)
    } else when (val r = route) {
        Route.Welcome -> WelcomeScreen { app.settings.privacyAccepted = true; route = if (app.settings.configured) Route.Home else Route.Connect(false) }
        is Route.Connect -> ConnectScreen(app.settings, canSkip = !r.fromSettings, onBack = { route = Route.Home }, onDone = { route = Route.Home })
        is Route.Detail -> DetailScreen(app, r.id, r.remembered, onBack = { route = Route.Home; refresh++ }, onRetranscribe = { uri, title ->
            ask = Ask.ConfirmImport(uri, title)
        }, onOpenSettings = { tab = 2; route = Route.Home; refresh++ })
        Route.Home -> Scaffold(contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0), bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Outlined.Forum, null) }, label = { Text("会议") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Outlined.People, null) }, label = { Text("人物") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Icon(Icons.Outlined.Settings, null) }, label = { Text("设置") })
            }
        }) { padding ->
            if (tab == 0) MeetingListScreen(app, refresh, Modifier.padding(padding), error = live.error, onDismissError = MeetingController::clearError,
                onStart = ::startMeeting, onImport = ::startImport, onOpen = { route = Route.Detail(it) })
            else if (tab == 1) PeopleScreen(app, Modifier.padding(padding))
            else SettingsScreen(app, Modifier.padding(padding), onConnect = { route = Route.Connect(fromSettings = true) }, onCleared = { refresh++ })
        }
    }

    when (val a = ask) {
        null -> Unit
        Ask.MicDenied -> AlertDialog(onDismissRequest = { ask = null },
            title = { Text("需要麦克风权限") }, text = { Text("开会录音要用麦克风。请在系统设置里打开「麦克风」权限后再试。") },
            confirmButton = { TextButton({ ask = null; context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }) { Text("去系统设置") } },
            dismissButton = { TextButton({ ask = null }) { Text("取消") } })
        Ask.Offline -> AlertDialog(onDismissRequest = { ask = null },
            title = { Text("现在连不上转写服务") }, text = { Text("可以先只录音，之后可以在会议详情里用「重新转写」补上文字（需要和录音一样长的时间）。") },
            confirmButton = { TextButton({ ask = null; MeetingService.startMeeting(context) }) { Text("只录音") } },
            dismissButton = { TextButton({ ask = null }) { Text("取消") } })
        is Ask.ConfirmImport -> AlertDialog(onDismissRequest = { ask = null },
            title = { Text("导入转写") },
            text = { Text("「${a.title}」会按原速转写，需要和录音一样长的时间。期间可以锁屏或做别的事，完成后会通知你。") },
            confirmButton = { TextButton({ ask = null; MeetingService.startImport(context, a.uri, a.title) }) { Text("开始") } },
            dismissButton = { TextButton({ ask = null }) { Text("取消") } })
    }
}

sealed interface Ask {
    data object MicDenied : Ask
    data object Offline : Ask
    data class ConfirmImport(val uri: Uri, val title: String) : Ask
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
    } ?: "导入的录音"
}
