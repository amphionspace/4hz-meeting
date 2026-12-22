package ai.fourhz.meeting.device

import android.content.Context

/** 在设备上按键录音（不是 App 会议触发）时的处理方式。 */
internal enum class PenButtonPolicy(val key: String) {
    /** 录完自动下载并导入转写（默认）。 */
    IMPORT("import"),
    /** 不处理，只留在设备上（可在设备页手动下载）。 */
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

    // 最近一次连上的时间，单独存（不改旧格式），用来给多台背贴排序
    private val used = context.getSharedPreferences("pen_devices_used", Context.MODE_PRIVATE)

    /** 已保存的设备，最近连上过的在前。 */
    fun devices(): List<SavedDevice> =
        devices.all.map { SavedDevice(it.key, it.value.toString()) }.sortedByDescending { used.getLong(it.address, 0) }

    fun remember(device: SavedDevice) {
        devices.edit().putString(device.address, device.label).apply()
        used.edit().putLong(device.address, System.currentTimeMillis()).apply()
    }

    fun forget(address: String) {
        devices.edit().remove(address).apply()
        used.edit().remove(address).apply()
    }

    /**
     * 已处理的设备录音。背贴上的文件不删，这个集合是唯一的去重手段。
     * 键为 地址|文件名|大小；值 true = 已取回并交给转写，false = 只记为已见、不自动转写
     * （首次连接时背贴上已有的录音、按键录音策略为「不处理」时录的音）。
     */
    private val synced = context.getSharedPreferences("device_synced", Context.MODE_PRIVATE)

    private fun key(address: String, file: RecordingFile) = "$address|${file.name}|${file.size}"

    /** 已处理（转写过或记为已见），不再自动同步。 */
    fun isSynced(address: String, file: RecordingFile) = synced.contains(key(address, file))

    /** 已取回并交给转写（设备页标「已转写」）。 */
    fun isTranscribed(address: String, file: RecordingFile) = synced.getBoolean(key(address, file), false)

    fun markSynced(address: String, file: RecordingFile) = synced.edit().putBoolean(key(address, file), true).apply()

    fun markSeen(address: String, files: List<RecordingFile>) =
        synced.edit().apply { files.forEach { if (!synced.contains(key(address, it))) putBoolean(key(address, it), false) } }.apply()

    /** 第一次读到这台设备的列表时调用：已有录音全部记为已见。返回是否是第一次。 */
    fun baseline(address: String, files: List<RecordingFile>): Boolean {
        val flag = "baseline|$address"
        if (synced.contains(flag)) return false
        markSeen(address, files)
        synced.edit().putBoolean(flag, true).apply()
        return true
    }

    /** 清除本机数据时：忘记所有设备、同步记录和设置。 */
    fun clear() {
        devices.edit().clear().apply()
        used.edit().clear().apply()
        synced.edit().clear().apply()
        prefs.edit().clear().apply()
    }

    var penButton: PenButtonPolicy
        get() = PenButtonPolicy.of(prefs.getString("pen_button", null))
        set(value) = prefs.edit().putString("pen_button", value.key).apply()
}
