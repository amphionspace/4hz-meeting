package ai.fourhz.meeting.ui.device

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.device.PenButtonPolicy
import ai.fourhz.meeting.device.RecorderAction
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.ui.ImportSheet
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

/*
 * 设备管理页的 Android 宿主：WebView 加载共享页面 web/device/，页面通过 window.Devices.send({action, id})
 * 回调，这里只做权限申请、系统文件选择和把动作转给 DeviceManager。
 */

private const val DEVICE_ORIGIN = "https://appassets.androidplatform.net/device/"

// 仅提供随 APK 签名的三个静态文件。页面不能加载外部脚本或导航到其他站点。
private class DeviceAssets(private val ready: () -> Unit) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val name = request.url.toString().removePrefix(DEVICE_ORIGIN).substringBefore('?') // 页面带 ?lang= 语言参数
        val mime = when (name) {
            "native.html" -> "text/html"
            "device-page.js" -> "application/javascript"
            "device-page.css" -> "text/css"
            else -> return WebResourceResponse("text/plain", "utf-8", null)
        }
        return WebResourceResponse(mime, "utf-8", view.context.assets.open("device/$name"))
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (url.substringBefore('?') == DEVICE_ORIGIN + "native.html") ready()
    }
}

private val bluetoothPermissions = if (Build.VERSION.SDK_INT >= 31)
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

private fun Context.hasBluetoothPermission() = bluetoothPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun DevicePage(app: MeetingApp, onConnect: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val devices = app.devices
    val state by devices.state.collectAsState()
    DisposableEffect(devices) { onDispose { devices.stopScan() } }
    // 打开设备页时，已保存的背贴若未连接就进入等待唤醒：按一下背贴按键即自动连上。
    LaunchedEffect(devices) { if (context.hasBluetoothPermission()) devices.awaitKnown() }

    var denied by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    var penButton by remember { mutableStateOf(devices.store.penButton) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        denied = bluetoothPermissions.any { result[it] != true }
        if (!denied) pending?.let(devices::connect) ?: devices.scan()
        pending = null
    }
    /** [address] 为 null 时搜索，否则连接该设备；缺权限先申请。 */
    fun start(address: String?) {
        denied = false
        if (context.hasBluetoothPermission()) {
            if (address == null) devices.scan() else devices.connect(address)
        } else {
            pending = address
            request.launch(bluetoothPermissions)
        }
    }

    val pulled = state.pulled
    val mime = pulled?.takeIf { it.playable }?.let {
        val extension = it.name.substringAfterLast('.', "").lowercase()
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.takeIf { type -> type.startsWith("audio/") }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime ?: "application/octet-stream")) {
        if (it != null) devices.save(it)
    }
    var showImport by remember(pulled) { mutableStateOf(false) }
    val handle by rememberUpdatedState<(String, String) -> Unit> { action, id ->
        when (action) {
            // 这几项任何时候都能做：断开/取消等待、取消下载、改设置。
            "disconnect" -> devices.disconnect()
            "cancel" -> devices.cancelDownload()
            "penButton" -> PenButtonPolicy.entries.firstOrNull { it.key == id }?.let { devices.store.penButton = it; penButton = it }
            "settings" -> context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            "scan" -> start(null)
            "connect", "reconnect" -> start(id)
            "forget" -> devices.forget(id)
            "refresh" -> devices.refresh()
            "usb" -> devices.setUsb(id == "1")
            "control" -> id.toIntOrNull()?.let { RecorderAction.entries.getOrNull(it) }?.let(devices::control)
            "list" -> devices.listFiles()
            "fetch" -> devices.fetch(id)
            "save" -> pulled?.let { save.launch(it.name.substringAfterLast('/').substringAfterLast('\\')) }
            "import" -> if (app.settings.configured) showImport = true else onConnect()
        }
    }
    var ready by remember { mutableStateOf(false) }
    val address = state.device?.address
    val json = state.toPageJson(denied, app.settings.configured, penButton.key) { f -> address != null && devices.store.isTranscribed(address, f) }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            webViewClient = DeviceAssets { ready = true }
            addJavascriptInterface(object {
                @JavascriptInterface fun send(payload: String) {
                    val message = runCatching { JSONObject(payload) }.getOrNull() ?: return
                    post { if (isAttachedToWindow) handle(message.optString("action"), message.optString("id")) }
                }
            }, "Devices")
            // 页面默认中文；英文界面时带 lang=en
            loadUrl(DEVICE_ORIGIN + "native.html" + (if (Lang.zh) "" else "?lang=en"))
        }
    }, onRelease = { it.removeJavascriptInterface("Devices"); it.destroy() }) { view ->
        if (ready) view.evaluateJavascript("window.renderDevices($json)", null)
    }
    if (showImport && pulled?.saved != null && pulled.playable) {
        ImportSheet(app, pulled.saved, pulled.name.substringBeforeLast('.'), false,
            onDismiss = { showImport = false }, onOpenSettings = onOpenSettings)
    }
}
