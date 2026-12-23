package ai.fourhz.meeting.device.aipen

import ai.fourhz.meeting.device.RecorderMode
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.device.RecordingFile
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.TimeZone
import java.util.UUID

/*
 * AI PEN 录音背贴 BLE 协议的纯函数部分：组帧、校验、应答解析。不碰蓝牙，全部可单测。
 * 依据《录音卡BLE蓝牙通信协议》2026-12-18 版；固件 1.2.5 与文档不符之处在各函数注释和
 * docs/device-architecture.md 第 5 节列出。
 */

internal fun Byte.unsigned() = toInt() and 255
internal fun penUuid(id: Int): UUID = UUID.fromString("0000${id.toString(16)}-0000-1000-8000-00805f9b34fb")

internal data class PenFile(val name: String, val format: Int, val timestamp: Long, val size: Long, val seconds: Long) {
    fun request(cancel: Boolean = false): ByteArray {
        val bytes = name.toByteArray(Charsets.US_ASCII)
        require(bytes.size in 1..233)
        return bytes + byteArrayOf(0, 0, 0, if (cancel) 1 else 0)
    }
}

internal data class PenStatus(val mode: Int, val seconds: Int, val source: Int, val file: String? = null) {
    val recorderMode get() = RecorderMode.entries[mode]
}
internal data class PenReply(val code: Int, val data: ByteArray)

internal object AiPenCodec {
    object Cmd {
        const val BATTERY = 0x01
        const val VERSION = 0x09
        const val STATUS = 0x07
        const val LIST = 0x13
        const val DEVICE_ID = 0x14
        const val CAPACITY = 0x71
        const val SWITCHES = 0x73
        const val RECORD = 0x80
        const val DOWNLOAD = 0x84
        const val WIFI = 0x87
        const val CLOCK = 0x91
        const val USB = 0xa5
        const val SYNC_RECEIPT = 0xb1
        const val LEVEL = 0xa8
    }

    /** 0xA8 录音电平：4 字节小端 float，单位 dBFS（实测安静约 -35，说话最高约 -4）。映射到 0..1。 */
    fun level(data: ByteArray): Float? {
        if (data.size != 4) return null
        val db = ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN).float
        if (db.isNaN()) return null
        return ((db + 60f) / 60f).coerceIn(0f, 1f)
    }

    /** 录音控制、热点走 FFE0 服务（FFE1 写 / FFE2 通知），其余命令走 FFF0。 */
    fun onSecondary(code: Int) = code == Cmd.RECORD || code == Cmd.WIFI

    fun formatName(code: Int) = listOf("MP3", "WAV", "OPUSv1", "OPUSv2").getOrNull(code) ?: Lang.pick("未知格式", "Unknown format")

    /** 0x14 应答第 17 字节是录音格式。 */
    fun format(deviceId: ByteArray) = deviceId.getOrNull(16)?.unsigned()?.let(::formatName)

    /** 0x09 应答是 3 个 ASCII 数字，例如 "125"（31 32 35）→ 1.2.5。 */
    fun firmware(data: ByteArray) = data.takeIf { it.size == 3 }?.toString(Charsets.US_ASCII)?.toList()?.joinToString(".")

    /**
     * 列表时间戳：背贴把本地墙上时间按 UTC 编成 Unix 秒（实测 15:33 的录音记为 15:33Z），换回本机时区的真实时刻（毫秒）。
     * 早于 2024 年说明背贴时钟未校准，返回 0，由页面按文件名解析。
     */
    fun wallClock(seconds: Long, zone: TimeZone = TimeZone.getDefault()): Long {
        if (seconds <= 1_704_067_200L) return 0
        val wall = seconds * 1000
        return wall - zone.getOffset(wall)
    }

    fun recording(file: PenFile) = RecordingFile(file.name, formatName(file.format), wallClock(file.timestamp), file.seconds, file.size)

    // CRC16/MODBUS，跳过 5A 和末两字节，校验值低字节在前。
    private fun crc(frame: ByteArray): Int {
        var value = 0xffff
        for (i in 1 until frame.size - 2) {
            value = value xor frame[i].unsigned()
            repeat(8) {
                value = if (value and 1 == 1) (value ushr 1) xor 0xa001 else value ushr 1
            }
        }
        return value
    }

    fun frame(code: Int, data: ByteArray = byteArrayOf()): ByteArray {
        require(data.size <= 237)
        val result = ByteArray(data.size + 5)
        result[0] = 0x5a
        result[1] = (data.size + 3).toByte()
        result[2] = code.toByte()
        data.copyInto(result, 3)
        val checksum = crc(result)
        result[result.size - 2] = checksum.toByte()
        result[result.lastIndex] = (checksum ushr 8).toByte()
        return result
    }

    fun reply(bytes: ByteArray): PenReply? {
        if (bytes.size !in 5..242 || bytes[0].unsigned() != 0x5a || bytes[1].unsigned() != bytes.size - 2) return null
        val expected = bytes[bytes.size - 2].unsigned() + (bytes.last().unsigned() shl 8)
        if (crc(bytes) != expected) return null
        return PenReply(bytes[2].unsigned(), bytes.copyOfRange(3, bytes.size - 2))
    }

    // 文档规定待机 5 字节、录音中 32 字节，但真机文件名比文档预留的长，只校验模式和时长所需的前 4 字节。
    fun status(data: ByteArray): PenStatus? {
        val mode = data.firstOrNull()?.unsigned() ?: return null
        if (mode !in 0..2 || data.size < 4) return null
        // 录音中 data[4..] 是当前录音文件名（ASCII，真机 36 字符，之后是 1 字节高亮标记）。
        val name = data.drop(4).takeWhile { it.unsigned() in 33..126 }.toByteArray().toString(Charsets.US_ASCII)
        return PenStatus(mode, (data[2].unsigned() shl 8) + data[3].unsigned(), data[1].unsigned(),
            name.takeIf { mode != 0 && it.length >= 3 })
    }

    /** 0x73 应答首字节是 USB 开关，后面依次是灯效、马达、降噪等参数。 */
    fun usb(data: ByteArray): Boolean? = when (data.firstOrNull()?.unsigned()) {
        0 -> false
        1 -> true
        else -> null
    }

    /** 0x91 参数：7 字节 BCD，年占两字节，例如 20 26 12 09 14 58 32。 */
    fun clock(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): ByteArray {
        fun bcd(value: Int) = ((value / 10 shl 4) or (value % 10)).toByte()
        return byteArrayOf(bcd(year / 100), bcd(year % 100), bcd(month), bcd(day), bcd(hour), bcd(minute), bcd(second))
    }

    fun battery(data: ByteArray): Int? {
        val raw = data.singleOrNull()?.unsigned() ?: return null
        return when (raw) {
            in 0..10 -> raw * 10
            in 11..100 -> raw
            else -> null
        }
    }

    /** 0x71：01 + 总量（1 字节 GB + 2 字节 MB）+ 可用量（同格式）。返回 (可用字节, 总字节)。 */
    fun capacity(data: ByteArray): Pair<Long, Long>? {
        if (data.size != 7 || data[0].unsigned() != 1) return null
        val bytes = ByteBuffer.wrap(data, 1, 6)
        fun amount() = (bytes.get().unsigned() * 1024L + (bytes.short.toInt() and 65535)) * 1_048_576L
        val total = amount()
        return amount() to total
    }

    /** 列表通知是否是文档旧格式（FF 03 55，无总长、无校尾）。 */
    fun isLegacyList(bytes: ByteArray) = bytes.size >= 4 && bytes[1].unsigned() == 3 && bytes[2].unsigned() == 0x55

    /**
     * 固件 1.2.5 的列表：每个通知都以 FF + 两字节大端「总长」+ 类型（13 首包 / 1D 中间 / 2D 末包）开头。
     * 总长是整份列表的长度，不是单个通知的长度：首包去掉前 3 字节、后续包去掉前 4 字节，累加后等于总长；
     * 最后 2 字节是校尾。录音少时一个通知装得下（总长 = 包长 - 3），多了就分包（实测 5 条录音分成 250 + 27 字节）。
     */
    fun listLength(bytes: ByteArray) = (bytes[1].unsigned() shl 8) + bytes[2].unsigned()

    fun isList(bytes: ByteArray): Boolean {
        if (bytes.size < 4 || bytes[0].unsigned() != 255 || isAudio(bytes)) return false
        if (isLegacyList(bytes)) return true
        return bytes[3].unsigned() in LIST_TYPES && listLength(bytes) >= bytes.size - 4
    }

    private val LIST_TYPES = setOf(0x13, 0x1d, 0x2d)

    fun isAudio(bytes: ByteArray) = bytes.size >= 3 && bytes[0].unsigned() == 255 &&
        bytes[1].unsigned() == 255 && bytes[2].unsigned() == 255

    // 文档的 485 与 3+3+480+2 不符。按实际通知边界取载荷，最后一包按文件大小截短。
    fun audioLength(bytes: ByteArray, remaining: Long): Int {
        require(isAudio(bytes) && bytes.size in 9..488 && remaining > 0)
        return minOf((bytes.size - 8).toLong(), remaining).toInt()
    }
}

/** 按总长拼接分包的列表；收满总长或收到 2D 末包即完成，再按文件数量校验整个列表。 */
internal class PenDirectory {
    private val content = ByteArrayOutputStream()
    private var count = -1
    private var total = -1
    private var received = 0
    /** 校尾可能跨在两个通知之间，所以整份收完后再从末尾去掉 2 字节。 */
    private var trailer = 0

    /** 追加一个列表通知；返回列表是否已收完整。 */
    fun append(bytes: ByteArray): Boolean {
        require(AiPenCodec.isList(bytes))
        val type = bytes[3].unsigned()
        val first = count < 0
        val legacy = AiPenCodec.isLegacyList(bytes)
        var complete = type == 0x2d
        if (!legacy) {
            val length = AiPenCodec.listLength(bytes)
            if (first) total = length else require(length == total)
            received += bytes.size - if (first) 3 else 4
            require(received <= total)
            if (received == total) { trailer = 2; complete = true }
        }
        if (first) {
            require(type == 0x13 && bytes.size >= 6)
            count = (bytes[4].unsigned() shl 8) + bytes[5].unsigned()
            content.write(bytes, 6, bytes.size - 6)
        } else {
            require(type == 0x1d || type == 0x2d)
            content.write(bytes, 4, bytes.size - 4)
        }
        require(content.size() <= count * (255 + 17) + 2)
        return complete
    }

    fun files(): List<PenFile> {
        val all = content.toByteArray()
        require(all.size >= trailer)
        val bytes = ByteBuffer.wrap(all, 0, all.size - trailer)
        fun uint() = bytes.int.toLong() and 0xffffffffL
        require(count >= 0 && bytes.remaining() >= count * 18)
        val files = List(count) {
            val length = bytes.get().unsigned()
            require(length > 0 && bytes.remaining() >= length + 16)
            val raw = ByteArray(length)
            bytes.get(raw)
            require(raw.all { it.unsigned() in 32..126 })
            val format = bytes.get().unsigned()
            bytes.get() // 保留
            val file = PenFile(String(raw, Charsets.US_ASCII), format, uint(), uint(), uint())
            bytes.short // 固定占位，不是 CRC
            file
        }
        require(!bytes.hasRemaining())
        return files
    }
}
