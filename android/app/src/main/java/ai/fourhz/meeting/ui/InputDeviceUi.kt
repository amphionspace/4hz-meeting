package ai.fourhz.meeting.ui

import ai.fourhz.meeting.audio.InputDevice
import ai.fourhz.meeting.audio.InputDevices
import ai.fourhz.meeting.data.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** 当前选择的文字：自动 / 设备名 / 设备名（未连接）。 */
fun inputChoiceLabel(settings: Settings, connected: List<InputDevice>): String = when {
    settings.inputDevice == InputDevices.AUTO -> "自动（跟随系统）"
    connected.any { it.key == settings.inputDevice } -> connected.first { it.key == settings.inputDevice }.label
    else -> "${settings.inputDeviceLabel.ifEmpty { "所选设备" }}（未连接）"
}

/** 跟着插拔刷新的已连接收音设备列表。 */
@Composable
fun rememberInputDevices(): List<InputDevice> {
    val context = LocalContext.current
    var devices by remember { mutableStateOf(InputDevices.list(context)) }
    DisposableEffect(Unit) {
        val stop = InputDevices.watch(context) { devices = InputDevices.list(context) }
        onDispose { stop() }
    }
    return devices
}

/** 选收音设备。选了就记住，下次开会默认用它；开会中选会立即切换。 */
@Composable
fun InputDeviceDialog(settings: Settings, onDismiss: () -> Unit, onSelected: (String) -> Unit) {
    val devices = rememberInputDevices()
    var selected by remember { mutableStateOf(settings.inputDevice) }
    fun choose(key: String, label: String) {
        selected = key
        settings.inputDevice = key
        settings.inputDeviceLabel = label
        onSelected(key)
        onDismiss()
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("收音设备") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Option("自动（跟随系统）", "插上 USB 设备或耳机时，系统一般会自动改用它", selected == InputDevices.AUTO) { choose(InputDevices.AUTO, "") }
            devices.forEach { d -> Option(d.label, hint(d), selected == d.key) { choose(d.key, d.label) } }
            if (selected != InputDevices.AUTO && devices.none { it.key == selected })
                Option("${settings.inputDeviceLabel.ifEmpty { "所选设备" }}（未连接）", "连上后自动使用，没连上时用手机麦克风", true) {}
            Spacer(Modifier.height(8.dp))
            Text("录音笔、领夹麦、录音背贴等用 USB-C 线或转接头连到手机后会出现在这里。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, confirmButton = { TextButton(onDismiss) { Text("取消") } })
}

private fun hint(d: InputDevice): String? = when (d.kind) {
    InputDevice.Kind.BLUETOOTH -> "走通话链路，音质不如 USB 设备；录音期间耳机会切到通话模式"
    else -> null
}

@Composable
private fun Option(title: String, hint: String?, checked: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(checked, onClick)
        Column(Modifier.weight(1f)) {
            Text(title)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
