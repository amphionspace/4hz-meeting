package ai.fourhz.meeting.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect

import kotlinx.coroutines.launch
import ai.fourhz.meeting.BuildConfig
import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import ai.fourhz.meeting.data.Settings
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.i18n.Locales
import ai.fourhz.meeting.i18n.tr
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.annotation.StringRes
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.Language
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** 设置的子页面。 */
private enum class SettingsPage(@StringRes val title: Int) {
    RECORDING(R.string.settings_page_recording), PEN(R.string.settings_page_devices), VOICES(R.string.settings_page_voices), MODELS(R.string.settings_page_models),
    SUMMARY(R.string.settings_page_summary), TEMPLATE(R.string.settings_page_template), PRIVACY(R.string.settings_page_privacy), ABOUT(R.string.settings_page_about), CHANGELOG(R.string.settings_page_changelog)
}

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
        null -> stringResource(R.string.settings_title)
        SettingsPage.TEMPLATE -> when {
            templateKey == "new" || templateKey.startsWith("copy:") -> stringResource(R.string.settings_template_new)
            else -> s.templates.firstOrNull { it.id == templateKey }?.let { if (it.builtIn) it.name else stringResource(R.string.settings_template_edit) } ?: stringResource(R.string.settings_page_template)
        }
        else -> stringResource(page.title)
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { if (page != null) IconButton(::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.action_back)) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        val content = if (page == SettingsPage.PEN) Modifier.weight(1f)
            else Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 0.dp).padding(bottom = 24.dp)
        Column(content, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (page) {
                null -> SettingsHome(app, version, onConnect, ::open)
                SettingsPage.PEN -> ai.fourhz.meeting.ui.device.DevicePage(app, onConnect, ::leave)
                SettingsPage.RECORDING -> RecordingPage(s)
                SettingsPage.VOICES -> if (s.configured) VoiceLibrary(s)
                    else SettingsGroup { SettingRow(null, stringResource(R.string.settings_voices_connect), stringResource(R.string.settings_voices_connect_hint), onClick = onConnect) }
                SettingsPage.MODELS -> ModelsPage(s)
                SettingsPage.SUMMARY -> SummaryPage(s, onOpenModels = { open(SettingsPage.MODELS) }, onOpenTemplate = ::openTemplate)
                SettingsPage.TEMPLATE -> TemplatePage(s, templateKey, onGuard = { leaveGuard = it }, onDone = ::leave, onCopy = { openTemplate("copy:$it") })
                SettingsPage.PRIVACY -> PrivacyPage(app) { pageName = null; onCleared() }
                SettingsPage.ABOUT -> AboutPage { open(SettingsPage.CHANGELOG) }
                SettingsPage.CHANGELOG -> ChangelogPage()
            }
        }
        if (page == null) MeetingBar(true, onStart, onBack, if (BuildConfig.DEVICES) ai.fourhz.meeting.ui.device.recordingSource(app) else null)
    }
}

@Composable
private fun SettingsHome(app: MeetingApp, version: Int, onConnect: () -> Unit, open: (SettingsPage) -> Unit) {
    val s = app.settings
    val inputs = rememberInputDevices()
    val models = remember(version) { s.models }
    val autoTemplate = remember(version) { s.templates.firstOrNull { it.id == s.summaryTemplateId }?.name ?: "" }
    val summaryText = when {
        models.isEmpty() -> stringResource(R.string.settings_summary_no_model)
        s.summaryAuto -> stringResource(R.string.settings_summary_auto, autoTemplate)
        else -> stringResource(R.string.settings_summary_manual)
    }
    SettingsGroup(stringResource(R.string.settings_group_transcription)) {
        val session = s.globalSession()
        SettingRow(Icons.Outlined.Cloud, stringResource(if (session == null) R.string.home_continue else R.string.settings_transcription),
            stringResource(if (s.configured) R.string.settings_transcription_on else R.string.settings_transcription_off),
            value = session?.email ?: stringResource(if (s.configured) R.string.region_global else R.string.settings_not_configured),
            valueTone = if (s.configured) Tone.OK else Tone.WARN, onClick = onConnect)
    }
    SettingsGroup(stringResource(R.string.settings_group_recording)) {
        val inputLabel = remember(version, inputs) { inputChoiceLabel(s, inputs) }
        val hotwordCount = remember(version) { s.hotwords.size }
        SettingRow(Icons.Outlined.Mic, stringResource(R.string.settings_recording_hotwords),
            inputLabel + " · " + pluralStringResource(R.plurals.settings_hotwords_count, hotwordCount, hotwordCount)) { open(SettingsPage.RECORDING) }
        if (BuildConfig.DEVICES) {
            RowDivider()
            val device by app.devices.state.collectAsState()
            SettingRow(Icons.Outlined.Bluetooth, stringResource(R.string.settings_page_devices),
                device.device?.label ?: device.known.singleOrNull()?.label ?: stringResource(R.string.settings_devices_hint),
                value = device.connectionText, valueTone = if (device.connected) Tone.OK else null) { open(SettingsPage.PEN) }
        }
    }
    SettingsGroup(stringResource(R.string.settings_group_ai)) {
        SettingRow(Icons.Outlined.SmartToy, stringResource(R.string.settings_page_models),
            if (models.isEmpty()) stringResource(R.string.settings_models_hint) else models.joinToString(stringResource(R.string.settings_list_separator)) { it.name },
            value = if (models.isEmpty()) stringResource(R.string.settings_models_none) else pluralStringResource(R.plurals.settings_models_count, models.size, models.size),
            valueTone = if (models.isEmpty()) Tone.WARN else null) { open(SettingsPage.MODELS) }
        RowDivider()
        SettingRow(Icons.Outlined.Summarize, stringResource(R.string.settings_page_summary), stringResource(R.string.settings_summary_hint), value = summaryText) { open(SettingsPage.SUMMARY) }
        RowDivider()
        // 声纹管理常驻；服务不支持时行内说明原因，不隐藏入口
        SettingRow(Icons.Outlined.Badge, stringResource(R.string.settings_page_voices),
            stringResource(if (s.supportsVoices) R.string.settings_voices_hint else R.string.settings_voices_unsupported),
            enabled = s.supportsVoices) { open(SettingsPage.VOICES) }
    }
    SettingsGroup(stringResource(R.string.settings_group_other)) {
        LanguageRow()
        RowDivider()
        SettingRow(Icons.Outlined.PrivacyTip, stringResource(R.string.settings_page_privacy), stringResource(R.string.settings_privacy_hint)) { open(SettingsPage.PRIVACY) }
        RowDivider()
        SettingRow(Icons.Outlined.Info, stringResource(R.string.settings_page_about), stringResource(R.string.settings_about_hint), value = BuildConfig.VERSION_NAME) { open(SettingsPage.ABOUT) }
    }
}

/** 语言：跟随系统、简体中文、English。语言名用各自的语言写，选错了也认得出来。 */
@Composable
private fun LanguageRow() {
    val context = LocalContext.current
    var choice by remember { mutableStateOf(Locales.choice(context)) }
    var picking by remember { mutableStateOf(false) }
    val system = stringResource(R.string.settings_language_system)
    fun label(c: Locales.Choice) = when (c) { Locales.Choice.SYSTEM -> system; Locales.Choice.ZH -> "简体中文"; Locales.Choice.EN -> "English" }
    SettingRow(Icons.Outlined.Language, stringResource(R.string.settings_language), null, value = label(choice)) { picking = true }
    if (picking) ChoiceDialog(stringResource(R.string.settings_language), Locales.Choice.entries.map { it.name to label(it) }, choice.name, { picking = false }) { name ->
        picking = false
        val picked = Locales.Choice.valueOf(name)
        if (picked != choice) {
            choice = picked
            if (Locales.set(context, picked)) context.findActivity()?.recreate()
        }
    }
}

/** 从 Compose 的 Context 找到所在的 Activity（可能被 ContextWrapper 包了几层）。 */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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
        SettingRow(Icons.Outlined.Mic, stringResource(R.string.settings_input_device), stringResource(R.string.settings_input_device_hint), value = remember(inputVersion, inputs) { inputChoiceLabel(s, inputs) }) { picking = true }
        RowDivider()
        SwitchRow(stringResource(R.string.settings_keep_screen_on), stringResource(R.string.settings_keep_screen_on_hint), keepOn, icon = Icons.Outlined.ScreenLockPortrait) { keepOn = it; s.keepScreenOn = it }
    }
    SectionTitle(stringResource(R.string.settings_hotwords), Modifier.padding(horizontal = 4.dp))
    SettingsGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Tag, null, tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.settings_hotwords_hint), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(hotwords, { hotwords = it; saved = false }, Modifier.fillMaxWidth().height(160.dp), placeholder = { Text(stringResource(R.string.settings_hotwords_placeholder)) })
            val count = hotwords.lines().count { it.isNotBlank() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (saved) stringResource(R.string.settings_hotwords_saved, count) else "$count / 30", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = if (count > 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ s.hotwords = hotwords.lines(); hotwords = s.hotwords.joinToString("\n"); saved = true }, enabled = !saved) { Text(stringResource(R.string.settings_save)) }
            }
        }
    }
    if (picking) InputDeviceDialog(s, onDismiss = { picking = false }) { inputVersion++ }
}

/** 设置 → 数据与隐私。 */
@Composable
private fun PrivacyPage(app: MeetingApp, onCleared: () -> Unit) {
    var clearing by remember { mutableStateOf(false) }
    SettingsGroup(stringResource(R.string.settings_privacy_where)) { Column(Modifier.padding(16.dp)) { PrivacyText() } }
    SettingsGroup {
        SettingRow(Icons.Outlined.DeleteForever, stringResource(R.string.settings_clear_all), stringResource(if (BuildConfig.DEVICES) R.string.settings_clear_all_hint else R.string.settings_clear_all_hint_plain), titleTone = Tone.ERROR) { clearing = true }
    }
    if (clearing) AlertDialog(onDismissRequest = { clearing = false }, title = { Text(stringResource(R.string.settings_clear_title)) },
        text = { Text(stringResource(if (BuildConfig.DEVICES) R.string.settings_clear_text else R.string.settings_clear_text_plain)) },
        confirmButton = { TextButton({
            val s = app.settings
            app.store.list().forEach { app.store.delete(it.id) }
            // 老版本「人物识别」存下的声音（people/），功能已下线，一并删掉
            java.io.File(app.filesDir, "people").deleteRecursively()
            // 背贴：忘记设备、清同步记录和取回的副本。设备功能关闭时只清本机存储，不碰蓝牙
            app.penMeetings.reset()
            if (BuildConfig.DEVICES) app.devices.reset() else ai.fourhz.meeting.device.DeviceStore(app).clear()
            s.clearConnection(); s.models = emptyList(); s.customTemplates = emptyList(); s.summaryAuto = false
            clearing = false; onCleared()
        }) { Text(stringResource(R.string.settings_clear), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ clearing = false }) { Text(stringResource(R.string.settings_cancel)) } })
}

/** 一行文字的版本信息，复制给反馈用。 */
fun versionInfo() = tr(R.string.settings_version_info, tr(R.string.app_name), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.GIT_SHA, BuildConfig.BUILD_TIME) +
    " · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}"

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
    var checkError by remember { mutableStateOf(false) }
    fun check() {
        if (checking) return
        checking = true; checkError = false
        scope.launch {
            try { latest = ai.fourhz.meeting.data.Updates.latest() } catch (e: Exception) { checkError = true }
            checking = false
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher),
            contentDescription = null,
            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(20.dp))
        )
        Gap(12)
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(2000); copied = false } }
    // 顶部只显示版本号；构建号、代码版本、构建时间和系统信息收进「复制版本信息」，反馈问题时粘贴
    SettingsGroup {
        SettingRow(null, stringResource(R.string.settings_copy_version), stringResource(if (copied) R.string.settings_copy_version_done else R.string.settings_copy_version_hint)) {
            clipboard.setText(AnnotatedString(versionInfo())); copied = true
        }; RowDivider()
        val newer = latest?.takeIf { ai.fourhz.meeting.data.Updates.isNewer(it.version) }
        SettingRow(null, stringResource(R.string.settings_check_update),
            stringResource(when { checking -> R.string.settings_update_checking; checkError -> R.string.settings_update_failed; newer != null -> R.string.settings_update_available
                latest != null -> R.string.settings_update_latest; else -> R.string.settings_update_hint }),
            value = newer?.let { stringResource(R.string.settings_update_new_version, it.version) }, valueTone = newer?.let { Tone.BRAND }, enabled = !checking) {
            if (newer != null) context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(newer.pageUrl))) else check()
        }; RowDivider()
        SettingRow(null, stringResource(R.string.settings_page_changelog), stringResource(R.string.settings_changelog_hint), onClick = onChangelog); RowDivider()
        SettingRow(null, stringResource(R.string.settings_source), SOURCE_URL.removePrefix("https://")) { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))) }; RowDivider()
        InfoRow(stringResource(R.string.settings_license), "Apache-2.0")
    }
}

/** 设置 → 关于 → 更新记录：读打包进 assets 的 CHANGELOG.md；英文界面优先读 CHANGELOG.en.md，没有时退回中文版。 */
@Composable
private fun ChangelogPage() {
    val context = LocalContext.current
    val zh = Lang.zh
    val text = remember(zh) {
        fun read(name: String) = runCatching { context.assets.open(name).bufferedReader().use { it.readText() } }.getOrNull()
        (if (zh) null else read("CHANGELOG.en.md")) ?: read("CHANGELOG.md")
    }
    if (text == null) Hint(stringResource(R.string.settings_changelog_missing))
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
