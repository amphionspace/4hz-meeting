package ai.fourhz.meeting.device.aipen

import ai.fourhz.meeting.R
import ai.fourhz.meeting.device.Candidate
import ai.fourhz.meeting.device.SavedDevice
import ai.fourhz.meeting.i18n.tr
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context

/**
 * 扫描 AI PEN 背贴。按广播名「AI PEN」、厂商数据前缀 oHhVtr（厂商 ID 0x4C57）或 FFF0 服务识别；
 * 文档允许只按 FFF0 识别，附近其他设备也可能出现，带名称或前缀的标为 [Candidate.isPen]。
 */
@SuppressLint("MissingPermission")
internal class AiPenScanner(private val context: Context) : PenRadio {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var callback: ScanCallback? = null
    private val found = linkedMapOf<String, BluetoothDevice>()

    override val available get() = adapter?.isEnabled == true

    override fun start(onFound: (Candidate) -> Unit, onFailed: () -> Unit): Boolean {
        stop()
        found.clear()
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return false
        val current = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (callback !== this) return
                val candidate = identify(result) ?: return
                if (found.put(result.device.address, result.device) == null) onFound(candidate)
            }

            override fun onScanFailed(errorCode: Int) {
                if (callback === this) { stop(); onFailed() }
            }
        }
        callback = current
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), current)
        return true
    }

    override fun stop() {
        val current = callback ?: return
        callback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(current) }
    }

    /** 扫描到的或已保存的设备都能建立链路；已保存的设备不在线时也能拿到句柄，用于等待唤醒。 */
    override fun connector(address: String, log: FrameLog): ((PenLink.Listener) -> PenLink)? {
        val device = found[address] ?: runCatching { adapter?.takeIf { it.isEnabled }?.getRemoteDevice(address) }.getOrNull() ?: return null
        return { listener -> AiPenTransport(context, device, listener, log) }
    }

    private fun identify(result: ScanResult): Candidate? {
        val adv = result.scanRecord ?: return null
        val name = adv.deviceName.orEmpty()
        val manufacturer = adv.getManufacturerSpecificData(0x4c57)?.toString(Charsets.US_ASCII).orEmpty()
        val prefixed = manufacturer.startsWith("oHhVtr")
        val named = name.contains("AI PEN", ignoreCase = true)
        if (!prefixed && !named && adv.serviceUuids?.any { it.uuid == penUuid(0xfff0) } != true) return null
        val serial = if (prefixed) manufacturer.drop(6).take(16).takeWhile { it.isLetterOrDigit() } else ""
        val suffix = serial.ifEmpty { result.device.address.takeLast(5) }
        return Candidate(SavedDevice(result.device.address, "${name.ifBlank { tr(R.string.pen_default_name) }} · $suffix"), prefixed || named)
    }
}
