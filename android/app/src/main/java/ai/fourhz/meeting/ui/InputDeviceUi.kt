package ai.fourhz.meeting.ui

import androidx.compose.ui.res.stringResource
import ai.fourhz.meeting.i18n.tr
import ai.fourhz.meeting.R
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
    settings.inputDevice == InputDevices.AUTO -> tr(R.string.input_auto)
    connected.any { it.key == settings.inputDevice } -> connected.first { it.key == settings.inputDevice }.label
    else -> tr(R.string.input_not_connected, settings.inputDeviceLabel.ifEmpty { tr(R.string.input_selected_device) })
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
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.input_title)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Choice(stringResource(R.string.input_auto), stringResource(R.string.input_auto_hint), selected == InputDevices.AUTO) { choose(InputDevices.AUTO, "") }
            devices.forEach { d -> Choice(d.label, hint(d), selected == d.key) { choose(d.key, d.label) } }
            if (selected != InputDevices.AUTO && devices.none { it.key == selected })
                Choice(stringResource(R.string.input_not_connected, settings.inputDeviceLabel.ifEmpty { stringResource(R.string.input_selected_device) }), stringResource(R.string.input_offline_hint), true) {}
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.input_footer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.app_cancel)) } })
}

private fun hint(d: InputDevice): String? = when (d.kind) {
    InputDevice.Kind.BLUETOOTH -> tr(R.string.input_bluetooth_hint)
    else -> null
}

