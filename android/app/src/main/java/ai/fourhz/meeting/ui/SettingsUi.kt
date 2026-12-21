package ai.fourhz.meeting.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect

import kotlinx.coroutines.launch
import ai.fourhz.meeting.BuildConfig
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.data.Settings
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import ai.fourhz.meeting.ui.device.connectionText
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** 设置的子页面。 */
private enum class SettingsPage(val title: String) { RECORDING("录音"), PEN("设备管理"), VOICES("声纹管理"), MODELS("大模型"), SUMMARY("会议总结"), TEMPLATE("模板"), PEOPLE("人物识别"), PRIVACY("数据与隐私"), ABOUT("关于"), CHANGELOG("更新记录") }

/**
 * 设置首页：分组列表，每行写清当前状态，点进去是子页面。
 * 首页只放状态和入口，具体的表单都在子页面里，避免一页铺满输入框。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: MeetingApp, modifier: Modifier, onStart: () -> Unit, onBack: () -> Unit, onConnect: () -> Unit, onCleared: () -> Unit) {
    val s = app.settings
    var pageName by rememberSaveable { mutableStateOf<String?>(null) }
    val page = pageName?.let { SettingsPage.valueOf(it) }
    /** 模板页打开的是哪个：模板 id；「new」新建；「copy:<id>」复制那个模板。 */
    var templateKey by rememberSaveable { mutableStateOf("") }
    var version by remember { mutableIntStateOf(0) } // 子页面返回后刷新首页的状态文字
    /** 子页面有没保存的修改时设置：返回前先问。 */
    var leaveGuard by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun open(p: SettingsPage) { pageName = p.name }
    fun openTemplate(key: String) { templateKey = key; open(SettingsPage.TEMPLATE) }
    fun leave() {
        leaveGuard = null
        when (page) {
            null -> onBack()
            SettingsPage.CHANGELOG -> pageName = SettingsPage.ABOUT.name
            SettingsPage.TEMPLATE -> pageName = SettingsPage.SUMMARY.name
            else -> pageName = null
        }
        version++
    }
    fun back() { leaveGuard?.invoke() ?: leave() }
    BackHandler { back() }
    val title = when (page) {
        null -> "我的"
        SettingsPage.TEMPLATE -> when {
            templateKey == "new" || templateKey.startsWith("copy:") -> "新建模板"
            else -> s.templates.firstOrNull { it.id == templateKey }?.let { if (it.builtIn) it.name else "编辑模板" } ?: "模板"
        }
        else -> page.title
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { if (page != null) IconButton(::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        val content = if (page == SettingsPage.PEN) Modifier.weight(1f)
            else Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 0.dp).padding(bottom = 24.dp)
        Column(content, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (page) {
                null -> SettingsHome(app, version, onConnect, ::open)
                SettingsPage.PEN -> ai.fourhz.meeting.ui.device.DevicePage(app, onConnect, ::leave)
                SettingsPage.RECORDING -> RecordingPage(s)
                SettingsPage.VOICES -> if (s.configured) VoiceLibrary(s)
                    else SettingsGroup { SettingRow(null, "连接转写服务", "配置转写服务后即可管理声纹", onClick = onConnect) }
                SettingsPage.MODELS -> ModelsPage(s)
                SettingsPage.SUMMARY -> SummaryPage(s, onOpenModels = { open(SettingsPage.MODELS) }, onOpenTemplate = ::openTemplate)
                SettingsPage.TEMPLATE -> TemplatePage(s, templateKey, onGuard = { leaveGuard = it }, onDone = ::leave, onCopy = { openTemplate("copy:$it") })
                SettingsPage.PEOPLE -> PeoplePage(app) { open(SettingsPage.MODELS) }
                SettingsPage.PRIVACY -> PrivacyPage(app) { pageName = null; onCleared() }
                SettingsPage.ABOUT -> AboutPage { open(SettingsPage.CHANGELOG) }
                SettingsPage.CHANGELOG -> ChangelogPage()
            }
        }
        if (page == null) MeetingBar(true, onStart, onBack, ai.fourhz.meeting.ui.device.recordingSource(app))
    }
}

@Composable
private fun SettingsHome(app: MeetingApp, version: Int, onConnect: () -> Unit, open: (SettingsPage) -> Unit) {
    val s = app.settings
    val inputs = rememberInputDevices()
    val models = remember(version) { s.models }
    val summaryText = remember(version) {
        when {
            models.isEmpty() -> "未配置大模型"
            s.summaryAuto -> "会后自动 · " + (s.templates.firstOrNull { it.id == s.summaryTemplateId }?.name ?: "")
            else -> "手动生成"
        }
    }
    SettingsGroup("转写") {
        SettingRow(Icons.Outlined.Cloud, "转写服务", if (s.configured) "开会时实时转写" else "填写服务密钥后才能转写",
            value = if (s.configured) "已配置" else "未配置", valueTone = if (s.configured) Tone.OK else Tone.WARN, onClick = onConnect)
    }
    SettingsGroup("录音") {
        SettingRow(Icons.Outlined.Mic, "录音与热词", remember(version, inputs) { inputChoiceLabel(s, inputs) + " · 热词 ${s.hotwords.size} 个" }) { open(SettingsPage.RECORDING) }
        RowDivider()
        val device by app.devices.state.collectAsState()
        SettingRow(Icons.Outlined.Bluetooth, "设备管理",
            device.device?.label ?: device.known.singleOrNull()?.label ?: "连接录音背贴、管理录音",
            value = device.connectionText, valueTone = if (device.connected) Tone.OK else null) { open(SettingsPage.PEN) }
    }
    SettingsGroup("智能") {
        SettingRow(Icons.Outlined.SmartToy, "大模型", if (models.isEmpty()) "用于会议总结" else models.joinToString("、") { it.name }, value = if (models.isEmpty()) "未添加" else "${models.size} 个",
            valueTone = if (models.isEmpty()) Tone.WARN else null) { open(SettingsPage.MODELS) }
        RowDivider()
        SettingRow(Icons.Outlined.Summarize, "会议总结", "模板与自动总结", value = summaryText) { open(SettingsPage.SUMMARY) }
        RowDivider()
        // 人物识别是可选能力，放在智能分组最后，只写状态，不做醒目提示
        // 声纹管理常驻；服务不支持时行内说明原因，不隐藏入口
        SettingRow(Icons.Outlined.Badge, "声纹管理", if (s.supportsVoices) "注册声纹、选择下次识别的人" else "当前转写服务不支持声纹",
            enabled = s.supportsVoices) { open(SettingsPage.VOICES) }
        RowDivider()
        SettingRow(Icons.Outlined.Badge, "人物识别", if (s.realtime) "通过声音识别本机记住的人" else "认出以前开过会的人；可选用大模型认名字", value = remember(version) { when { !s.peopleReady -> "未开启"; s.llmReady -> "认人 · 认名字"; else -> "认人" } }) { open(SettingsPage.PEOPLE) }
    }
    SettingsGroup("其他") {
        SettingRow(Icons.Outlined.PrivacyTip, "数据与隐私", "数据去向、清除本机数据") { open(SettingsPage.PRIVACY) }
        RowDivider()
        SettingRow(Icons.Outlined.Info, "关于", "版本、更新记录、源码", value = BuildConfig.VERSION_NAME) { open(SettingsPage.ABOUT) }
    }
}

/** 设置 → 录音：收音设备、屏幕常亮、热词。 */
@Composable
private fun RecordingPage(s: Settings) {
    val inputs = rememberInputDevices()
    var inputVersion by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    var keepOn by remember { mutableStateOf(s.keepScreenOn) }
    var hotwords by remember { mutableStateOf(s.hotwords.joinToString("\n")) }
    var saved by remember { mutableStateOf(true) }
    SettingsGroup {
        SettingRow(Icons.Outlined.Mic, "收音设备", "录音笔、领夹麦、录音背贴用 USB-C 连上后可以选", value = remember(inputVersion, inputs) { inputChoiceLabel(s, inputs) }) { picking = true }
        RowDivider()
        SwitchRow("录音时屏幕常亮", "关掉后锁屏也会继续录音", keepOn, icon = Icons.Outlined.ScreenLockPortrait) { keepOn = it; s.keepScreenOn = it }
    }
    SectionTitle("热词", Modifier.padding(horizontal = 4.dp))
    SettingsGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Tag, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(12.dp))
                Text("会议里常出现的人名、产品名、术语，每行一个，最多 30 个", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(hotwords, { hotwords = it; saved = false }, Modifier.fillMaxWidth().height(160.dp), placeholder = { Text("例如：\n4Hz\n季度预算\n王凯") })
            val count = hotwords.lines().count { it.isNotBlank() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (saved) "已保存 · $count / 30" else "$count / 30", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = if (count > 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ s.hotwords = hotwords.lines(); hotwords = s.hotwords.joinToString("\n"); saved = true }, enabled = !saved) { Text("保存") }
            }
        }
    }
    if (picking) InputDeviceDialog(s, onDismiss = { picking = false }) { inputVersion++ }
}

/** 设置 → 数据与隐私。 */
@Composable
private fun PrivacyPage(app: MeetingApp, onCleared: () -> Unit) {
    var clearing by remember { mutableStateOf(false) }
    SettingsGroup("数据去向") { Column(Modifier.padding(16.dp)) { PrivacyText() } }
    SettingsGroup {
        SettingRow(Icons.Outlined.DeleteForever, "清除所有本机数据", "会议、录音、总结、记住的人、大模型和 Key", titleTone = Tone.ERROR) { clearing = true }
    }
    if (clearing) AlertDialog(onDismissRequest = { clearing = false }, title = { Text("清除所有本机数据？") },
        text = { Text("所有会议录音、文字、总结、记住的人、大模型和 Key 都会删除，不能恢复。") },
        confirmButton = { TextButton({
            val s = app.settings
            app.store.list().forEach { app.store.delete(it.id) }; app.people.clear()
            s.clearConnection(); s.models = emptyList(); s.customTemplates = emptyList(); s.summaryAuto = false; s.llmEnabled = false
            clearing = false; onCleared()
        }) { Text("清除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ clearing = false }) { Text("取消") } })
}

/** 一行文字的版本信息，复制给反馈用。 */
fun versionInfo() = "4Hz 会议 ${BuildConfig.VERSION_NAME}（构建 ${BuildConfig.VERSION_CODE}，${BuildConfig.GIT_SHA}，${BuildConfig.BUILD_TIME}）· Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}"

/** 设置 → 关于：版本标识、更新记录、源码、许可证。 */
@Composable
private fun AboutPage(onChangelog: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // 检查更新：null 未查；checking 查询中；否则是结果或错误说明
    var checking by remember { mutableStateOf(false) }
    var latest by remember { mutableStateOf<ai.fourhz.meeting.data.Release?>(null) }
    var checkError by remember { mutableStateOf<String?>(null) }
    fun check() {
        if (checking) return
        checking = true; checkError = null
        scope.launch {
            try { latest = ai.fourhz.meeting.data.Updates.latest() } catch (e: Exception) { checkError = "检查失败" }
            checking = false
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Text("4Hz", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        Gap(12)
        Text("4Hz 会议", style = MaterialTheme.typography.titleLarge)
        Text("版本 ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(2000); copied = false } }
    // 顶部只显示版本号；构建号、代码版本、构建时间和系统信息收进「复制版本信息」，反馈问题时粘贴
    SettingsGroup {
        SettingRow(null, "复制版本信息", if (copied) "已复制，反馈问题时粘贴即可" else "包含构建信息和手机型号，反馈问题时用") {
            clipboard.setText(AnnotatedString(versionInfo())); copied = true
        }; RowDivider()
        val newer = latest?.takeIf { ai.fourhz.meeting.data.Updates.isNewer(it.version) }
        SettingRow(null, "检查新版本",
            when { checking -> "正在检查…"; checkError != null -> "检查失败，点这里重试"; newer != null -> "点这里打开发布页下载，覆盖安装后会议记录都保留"; latest != null -> "已是最新版本"; else -> "查看是否有新的正式版本" },
            value = newer?.let { "新版本 ${it.version}" }, valueTone = newer?.let { Tone.BRAND }, enabled = !checking) {
            if (newer != null) context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(newer.pageUrl))) else check()
        }; RowDivider()
        SettingRow(null, "更新记录", "每个版本改了什么", onClick = onChangelog); RowDivider()
        SettingRow(null, "源码", SOURCE_URL.removePrefix("https://")) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))) }; RowDivider()
        InfoRow("开源许可", "Apache-2.0")
    }
}

/** 设置 → 关于 → 更新记录：读打包进 assets 的 CHANGELOG.md。 */
@Composable
private fun ChangelogPage() {
    val context = LocalContext.current
    val text = remember { runCatching { context.assets.open("CHANGELOG.md").bufferedReader().use { it.readText() } }.getOrNull() }
    if (text == null) Hint("这个安装包没有带更新记录，可以在源码仓库的 CHANGELOG.md 查看。")
    else Card { MarkdownText(text.lines().dropWhile { it.startsWith("# ") || it.isBlank() }.joinToString("\n")) }
}

// ---- 设置用的通用行 ----

/** 一组设置：可选的小标题 + 白底圆角卡片。 */
@Composable
fun SettingsGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column {
        title?.let { Text(it, Modifier.padding(start = 4.dp, bottom = 8.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Column(Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surface).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape), content = content)
    }
}

@Composable
fun RowDivider() = HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)

/** 设置行：图标、标题、说明、右侧当前值、箭头。 */
@Composable
fun SettingRow(icon: ImageVector?, title: String, subtitle: String?, value: String? = null, valueTone: Tone? = null, titleTone: Tone? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, tint = if (titleTone == Tone.ERROR) Palette.danger else MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = when { !enabled -> MaterialTheme.colorScheme.onSurfaceVariant; titleTone == Tone.ERROR -> Palette.danger; else -> MaterialTheme.colorScheme.onSurface })
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        value?.let {
            Spacer(Modifier.width(8.dp))
            if (valueTone != null) StatusTag(it, valueTone)
            else Text(it, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean = true, icon: ImageVector? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked && enabled, onChange, enabled = enabled)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
