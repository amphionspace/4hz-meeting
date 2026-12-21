package ai.fourhz.meeting.device

import android.content.Context

/** 在设备上按键录音（不是 App 会议触发）时的处理方式。 */
internal enum class PenButtonPolicy(val key: String) {
    /** 录完自动下载并导入转写（默认）。 */
    IMPORT("import"),
    /** 开始录音时询问是否同时开实时转写。 */
    ASK("ask"),
    /** 不处理，只留在设备上。 */
    NONE("none");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: IMPORT
    }
}

/** 设备相关的本机持久化：已保存的设备、按键录音策略。 */
internal class DeviceStore(context: Context) {
    // 沿用旧版的文件名和「地址 → 名称」格式，升级后已保存的设备不丢。
    private val devices = context.getSharedPreferences("pen_devices", Context.MODE_PRIVATE)
    private val prefs = context.getSharedPreferences("device_prefs", Context.MODE_PRIVATE)

    fun devices(): List<SavedDevice> = devices.all.map { SavedDevice(it.key, it.value.toString()) }

    fun remember(device: SavedDevice) = devices.edit().putString(device.address, device.label).apply()

    fun forget(address: String) = devices.edit().remove(address).apply()

    var penButton: PenButtonPolicy
        get() = PenButtonPolicy.of(prefs.getString("pen_button", null))
        set(value) = prefs.edit().putString("pen_button", value.key).apply()
}
