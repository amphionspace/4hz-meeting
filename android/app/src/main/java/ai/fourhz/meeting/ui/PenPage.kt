package ai.fourhz.meeting.ui

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.ble.PenController
import ai.fourhz.meeting.ble.formatName
import android.Manifest
import android.annotation.SuppressLint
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject

private const val DEVICE_ORIGIN = "https://appassets.androidplatform.net/device/"

// 背贴把本地墙上时间按 UTC 编成 Unix 秒（实测 15:33 的录音记为 15:33Z），换回本机时区的真实时刻。
// 早于 2024 年说明背贴时钟未校准，交给页面按文件名解析。
private fun penTime(seconds: Long): Long {
    if (seconds <= 1_704_067_200L) return 0
    val wall = seconds * 1000
    return wall - java.util.TimeZone.getDefault().getOffset(wall)
}

private fun PenController.pageState(denied: Boolean, configured: Boolean): String {
    fun row(id: String, label: String) = JSONObject().put("id", id).put("label", label)
    val page = JSONObject()
        .put("device", device).put("connected", connected).put("scanning", scanning)
        .put("configured", configured).put("settings", denied).put("info", info)
        .put("busy", if (saving) "正在保存录音" else busy).put("progress", progress)
        .put("known", JSONArray(known.map { row(it.key, it.value) }))
        .put("candidates", JSONArray(candidates.map { row(it.device.address, it.label).put("pen", it.pen) }))
        .put("cancel", true).put("downloading", downloading)
    val permission = if (Build.VERSION.SDK_INT >= 31) "附近的设备" else "位置"
    page.put("error", if (denied) "请在应用设置中允许访问$permission" else error)
    if (Build.VERSION.SDK_INT < 31) page.put("help", "请开启定位，唤醒背贴并靠近手机。")
    usb?.let { page.put("usb", it) }
    page.put("responsive", responsive).put("waiting", waiting)
    switching?.let { page.put("switching", it) }
    status?.let {
        page.put("status", JSONObject().put("mode", it.mode).put("seconds", it.seconds).put("source", it.source)
            .put("at", statusAt))
    }
    files?.let { recordings ->
        page.put("files", JSONArray(recordings.map {
            JSONObject().put("name", it.name).put("format", formatName(it.format)).put("time", penTime(it.timestamp))
                .put("seconds", it.seconds).put("size", it.size)
        }))
    }
    download?.let {
        page.put("download", JSONObject().put("name", it.item.name).put("source", it.source)
            .put("saved", it.saved != null).put("playable", it.playable))
    }
    return page.toString()
}

// 仅提供随 APK 签名的三个静态文件。页面不能加载外部脚本或导航到其他站点。
private class DeviceAssets(private val ready: () -> Unit) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val name = request.url.toString().removePrefix(DEVICE_ORIGIN)
        val mime = when (name) {
            "native.html" -> "text/html"
            "device-page.js" -> "application/javascript"
            "device-page.css" -> "text/css"
            else -> return WebResourceResponse("text/plain", "utf-8", null)
        }
        return WebResourceResponse(mime, "utf-8", view.context.assets.open("device/$name"))
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (url == DEVICE_ORIGIN + "native.html") ready()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PenPage(app: MeetingApp, onConnect: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val pen = app.pen
    DisposableEffect(pen) { onDispose { pen.stopScan() } }
    // 打开设备页时，已保存的背贴若未连接就进入等待唤醒：按一下背贴按键即自动连上。
    androidx.compose.runtime.LaunchedEffect(pen) {
        val granted = (if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        if (granted && pen.device == null) pen.awaitKnown()
    }
    val permissions = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    var denied by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    var penButton by remember { mutableStateOf(app.settings.penButton) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        denied = permissions.any { result[it] != true }
        if (!denied) pending?.let(pen::reconnect) ?: pen.scan()
        pending = null
    }
    fun start(address: String?) {
        denied = false
        if (permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            if (address == null) pen.scan() else pen.reconnect(address)
        } else {
            pending = address
            request.launch(permissions)
        }
    }

    val download = pen.download
    val mime = download?.takeIf { it.playable }?.let {
        val extension = it.item.name.substringAfterLast('.', "").lowercase()
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.takeIf { type -> type.startsWith("audio/") }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime ?: "application/octet-stream")) {
        if (it != null) pen.save(it)
    }
    var showImport by remember(download) { mutableStateOf(false) }
    val handle by rememberUpdatedState<(String, String) -> Unit> { action, id ->
        if (action == "disconnect") pen.disconnect()
        else if (action == "cancel") pen.cancelDownload()
        else if (action == "penButton" && id in listOf("import", "ask", "none")) { app.settings.penButton = id; penButton = id }
        else if (pen.busy.isEmpty() && !pen.saving) when (action) {
            "scan" -> start(null)
            "settings" -> context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            "reconnect" -> start(id)
            "forget" -> pen.forget(id)
            "connect" -> pen.candidates.find { it.device.address == id }?.let { pen.connect(it) }
            "refresh" -> pen.refresh()
            "usb" -> pen.setUsb(id == "1")
            "control" -> id.toIntOrNull()?.takeIf { it in 0..3 }?.let(pen::control)
            "list" -> pen.listFiles()
            "fetch" -> pen.files?.find { it.name == id }?.let(pen::fetch)
            "save" -> download?.let { save.launch(it.item.name.substringAfterLast('/').substringAfterLast('\\')) }
            "import" -> if (app.settings.configured) showImport = true else onConnect()
        }
    }
    var ready by remember { mutableStateOf(false) }
    val state = JSONObject(pen.pageState(denied, app.settings.configured)).put("penButton", penButton).toString()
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
            loadUrl(DEVICE_ORIGIN + "native.html")
        }
    }, onRelease = { it.removeJavascriptInterface("Devices"); it.destroy() }) { view ->
        if (ready) view.evaluateJavascript("window.renderDevices($state)", null)
    }
    if (showImport && download?.saved != null && download.playable) {
        ImportSheet(app, download.saved, download.item.name.substringBeforeLast('.'), false,
            onDismiss = { showImport = false }, onOpenSettings = onOpenSettings)
    }
}
