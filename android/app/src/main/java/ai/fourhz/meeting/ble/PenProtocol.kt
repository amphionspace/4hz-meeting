package ai.fourhz.meeting.ble

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

internal fun Byte.unsigned() = toInt() and 255
internal fun formatName(code: Int) = listOf("MP3", "WAV", "OPUSv1", "OPUSv2").getOrNull(code) ?: "未知格式"

internal data class PenFile(val name: String, val format: Int, val timestamp: Long, val size: Long, val seconds: Long) {
    fun request(cancel: Boolean = false): ByteArray {
        val bytes = name.toByteArray(Charsets.US_ASCII)
        require(bytes.size in 1..233)
        return bytes + byteArrayOf(0, 0, 0, if (cancel) 1 else 0)
    }
}

internal data class PenStatus(val mode: Int, val seconds: Int, val source: Int, val file: String? = null)
internal data class PenReply(val code: Int, val data: ByteArray)

internal object PenProtocol {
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

    fun capacity(data: ByteArray): String? {
        if (data.size != 7 || data[0].unsigned() != 1) return null
        val bytes = ByteBuffer.wrap(data, 1, 6)
        fun amount() = "${bytes.get().unsigned()} GB ${bytes.short.toInt() and 65535} MB"
        val total = amount()
        return "可用 ${amount()}，共 $total"
    }

    // 固件 1.2.5 的 FF 后是两字节大端包长（含尾部两字节），文档版固定为 03 55。
    fun hasListTrailer(bytes: ByteArray) =
        (bytes[1].unsigned() shl 8) + bytes[2].unsigned() == bytes.size - 3

    fun isList(bytes: ByteArray): Boolean {
        if (bytes.size < 4 || bytes[0].unsigned() != 255) return false
        if (bytes[1].unsigned() == 3 && bytes[2].unsigned() == 0x55) return true
        if (bytes.size < 6 || !hasListTrailer(bytes)) return false
        return when (bytes[3].unsigned()) {
            0x13 -> bytes.size >= 8
            0x1d, 0x2d -> true
            else -> false
        }
    }

    fun isAudio(bytes: ByteArray) = bytes.size >= 3 && bytes[0].unsigned() == 255 &&
        bytes[1].unsigned() == 255 && bytes[2].unsigned() == 255

    // 文档的 485 与 3+3+480+2 不符。按实际通知边界取载荷，最后一包按文件大小截短。
    fun audioLength(bytes: ByteArray, remaining: Long): Int {
        require(isAudio(bytes) && bytes.size in 9..488 && remaining > 0)
        return minOf((bytes.size - 8).toLong(), remaining).toInt()
    }
}

/** 列表项可跨通知，收到 2D 或等待尾包超时才按文件数量校验整个列表。 */
internal class PenDirectory {
    private val content = ByteArrayOutputStream()
    private var count = -1

    fun append(bytes: ByteArray): Boolean {
        require(PenProtocol.isList(bytes))
        val type = bytes[3].unsigned()
        val end = if (PenProtocol.hasListTrailer(bytes)) bytes.size - 2 else bytes.size
        if (count < 0) {
            require(type == 0x13 && end >= 6)
            count = (bytes[4].unsigned() shl 8) + bytes[5].unsigned()
            content.write(bytes, 6, end - 6)
        } else {
            require(type == 0x1d || type == 0x2d)
            content.write(bytes, 4, end - 4)
        }
        require(content.size() <= count * (255 + 17))
        return type == 0x2d
    }

    fun files(): List<PenFile> {
        val bytes = ByteBuffer.wrap(content.toByteArray())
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
