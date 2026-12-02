package ai.fourhz.meeting.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * 收音设备：手机麦克风、有线耳机、USB（录音笔、背贴、USB 麦克风）、蓝牙。
 * [key] 由类型和产品名组成，重新插拔后系统给的 id 会变，但 key 不变，所以用它记住用户的选择。
 */
data class InputDevice(val key: String, val label: String, val kind: Kind, val info: AudioDeviceInfo) {
    enum class Kind { BUILT_IN, WIRED, USB, BLUETOOTH }
}

object InputDevices {
    /** 用户没选（或选了「自动」）时的 key：交给系统决定，插上 USB / 耳机时系统一般会自己切过去。 */
    const val AUTO = ""

    fun list(context: Context): List<InputDevice> {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return manager.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull(::describe)
            .distinctBy { it.key } // 手机常有好几个内置麦克风，合成一个
            .sortedBy { it.kind.ordinal }
    }

    fun find(context: Context, key: String): InputDevice? = if (key == AUTO) null else list(context).firstOrNull { it.key == key }

    fun describe(info: AudioDeviceInfo): InputDevice? {
        val name = info.productName?.toString()?.trim().orEmpty()
        val kind = when (info.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> InputDevice.Kind.BUILT_IN
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> InputDevice.Kind.WIRED
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> InputDevice.Kind.USB
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> InputDevice.Kind.BLUETOOTH
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_HEADSET) InputDevice.Kind.BLUETOOTH else return null
        }
        val label = when (kind) {
            InputDevice.Kind.BUILT_IN -> "手机麦克风"
            InputDevice.Kind.WIRED -> "有线耳机麦克风"
            InputDevice.Kind.USB -> if (name.isEmpty() || name == Build.MODEL) "USB 收音设备" else "$name（USB）"
            InputDevice.Kind.BLUETOOTH -> if (name.isEmpty() || name == Build.MODEL) "蓝牙耳机" else "$name（蓝牙）"
        }
        val key = if (kind == InputDevice.Kind.BUILT_IN) "builtin" else "${kind.name.lowercase()}:$name"
        return InputDevice(key, label, kind, info)
    }

    /** 设备插上、拔掉时回调（主线程）。返回值用来取消监听。 */
    fun watch(context: Context, onChange: () -> Unit): () -> Unit {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = onChange()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = onChange()
        }
        manager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        return { manager.unregisterAudioDeviceCallback(callback) }
    }
}
