package ai.fourhz.meeting.device.aipen

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class AiPenCodecTest {
    private fun hex(text: String) = text.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun referenceCrcAndByteOrder() {
        assertArrayEquals(hex("5a 04 b1 01 85 91"), AiPenCodec.frame(0xb1, byteArrayOf(1)))
        val capacity = hex("5a 0a 71 01 1d 00 78 1d 00 5d e8 aa")
        val reply = AiPenCodec.reply(capacity)!!
        assertEquals(0x71, reply.code)
        val mib = 1_048_576L
        assertEquals((29 * 1024 + 93) * mib to (29 * 1024 + 120) * mib, AiPenCodec.capacity(reply.data))
        capacity[5] = 1
        assertNull(AiPenCodec.reply(capacity))
    }

    @Test fun rejectsIncompleteAndOversizedFrames() {
        val full = AiPenCodec.frame(7, ByteArray(237))
        assertNotNull(AiPenCodec.reply(full))
        for (size in 0 until full.size) assertNull(AiPenCodec.reply(full.copyOf(size)))
        assertThrows(IllegalArgumentException::class.java) { AiPenCodec.frame(7, ByteArray(238)) }
    }

    @Test fun shortAndLongRecordingStatuses() {
        assertEquals(PenStatus(0, 0, 0), AiPenCodec.status(ByteArray(5)))
        val paused = hex("02 01 01 02") + ByteArray(28)
        assertEquals(PenStatus(2, 258, 1), AiPenCodec.status(paused))
        // 真机文件名长于文档预留，录音中帧可能超过 32 字节；只要模式和时长完整就接受。
        assertEquals(PenStatus(2, 258, 1), AiPenCodec.status(paused.copyOf(5)))
        assertEquals(PenStatus(1, 9, 0), AiPenCodec.status(hex("01 00 00 09") + ByteArray(40)))
        assertNull(AiPenCodec.status(hex("02 01 01")))
        // 真机录音中帧（data 41 字节）：模式、来源、时长、文件名、高亮标记。
        val live = hex("01 01 00 0c") + "Note_FE3EEFEF363B_20261221162139.mp3".toByteArray() + byteArrayOf(0)
        assertEquals(PenStatus(1, 12, 1, "Note_FE3EEFEF363B_20261221162139.mp3"), AiPenCodec.status(live))
        assertNull(AiPenCodec.status(hex("03 00 00 00 00")))
        assertEquals(100, AiPenCodec.battery(byteArrayOf(10)))
        assertEquals(11, AiPenCodec.battery(byteArrayOf(11)))
        assertNull(AiPenCodec.battery(byteArrayOf(-1)))
    }

    @Test fun listMaySplitInsideAnyField() {
        val name = "Note_SIM_20261218164500.mp3"
        val entry = ByteBuffer.allocate(17 + name.length).put(name.length.toByte()).put(name.toByteArray())
            .put(3).put(0).putInt(123456789).putInt(-1).putInt(3600).putShort(-1).array()
        val expected = PenFile(name, 3, 123456789, 4294967295L, 3600)
        for (i in entry.indices) {
            val list = PenDirectory()
            assertFalse(list.append(hex("ff 03 55 13 00 01") + entry.copyOf(i)))
            assertFalse(list.append(hex("ff 03 55 1d") + entry[i]))
            assertTrue(list.append(hex("ff 03 55 2d") + entry.copyOfRange(i + 1, entry.size)))
            assertEquals(listOf(expected), list.files())
        }
        assertArrayEquals(name.toByteArray() + hex("00 00 00 01"), expected.request(cancel = true))
    }

    @Test fun firmware125UsesLengthAndTwoTrailingBytes() {
        val name = "Note_000000000000_20261218153312.mp3"
        val frame = hex("ff 00 3a 13 00 01 24") + name.toByteArray() +
            hex("00 00 6b 25 52 38 00 00 82 00 00 00 00 08 ff ff 73 00")
        val list = PenDirectory()
        // 总长 = 包长 - 3：一个通知就收完整。
        assertTrue(list.append(frame))
        assertEquals(listOf(PenFile(name, 0, 0x6b255238, 33280, 8)), list.files())
        // 截断的包是「未收完」，后面没有续包时拼不出完整列表。
        val truncated = PenDirectory()
        assertFalse(truncated.append(frame.copyOf(frame.size - 1)))
        assertThrows(IllegalArgumentException::class.java) { truncated.files() }
        // 总长比包本身还短：不是合法列表。
        assertFalse(AiPenCodec.isList(hex("ff 00 01 13 00 00")))
        val short = PenDirectory()
        short.append(hex("ff 00 03 13 00 00"))
        assertThrows(IllegalArgumentException::class.java) { short.files() }
        assertFalse(AiPenCodec.isList(hex("ff ff ff 13 00 00 00 00")))
    }

    @Test fun emptyAndTruncatedLists() {
        val empty = PenDirectory()
        empty.append(hex("ff 03 55 13 00 00"))
        assertTrue(empty.files().isEmpty())
        val broken = PenDirectory()
        broken.append(hex("ff 03 55 13 00 01 20 62 63"))
        assertThrows(IllegalArgumentException::class.java) { broken.files() }
    }

    @Test fun notificationLengthAndShortTail() {
        val header = hex("ff ff ff 00 00 00")
        for (size in listOf(485, 488, 9)) {
            val packet = header.copyOf(size)
            assertEquals(size - 8, AiPenCodec.audioLength(packet, 900))
            assertEquals(1, AiPenCodec.audioLength(packet, 1))
        }
        assertThrows(IllegalArgumentException::class.java) { AiPenCodec.audioLength(header, 10) }
    }

    @Test fun usbSwitchAndClockFollowDocument() {
        assertEquals(true, AiPenCodec.usb(hex("01 01 01 00 02 0f")))
        assertEquals(false, AiPenCodec.usb(hex("00 01 01 00 02 0f")))
        assertNull(AiPenCodec.usb(byteArrayOf()))
        assertNull(AiPenCodec.usb(hex("05")))
        assertArrayEquals(hex("20 26 12 09 14 58 32"), AiPenCodec.clock(2026, 12, 9, 14, 58, 32))
        assertArrayEquals(hex("5a 04 a5 01") + AiPenCodec.frame(0xa5, byteArrayOf(1)).takeLast(2).toByteArray(),
            AiPenCodec.frame(0xa5, byteArrayOf(1)))
    }

    @Test
    fun wallClockAndFirmwareFollowDevice() {
        // 背贴把 2026-12-18 15:33:12（北京时间）编成 15:33:12Z。
        val shanghai = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        val encoded = java.time.LocalDateTime.of(2026, 12, 18, 15, 33, 12).toEpochSecond(java.time.ZoneOffset.UTC)
        val real = java.time.LocalDateTime.of(2026, 12, 18, 15, 33, 12).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()
        assertEquals(real, AiPenCodec.wallClock(encoded, shanghai))
        assertEquals(0L, AiPenCodec.wallClock(1000L, shanghai))
        assertEquals("1.2.5", AiPenCodec.firmware(hex("31 32 35")))
        assertNull(AiPenCodec.firmware(hex("31 32")))
    }

    // 真机 2026-12-21：4 条录音一个通知装下；5 条时拆成 250 + 27 字节，头部长度是整份列表总长。
    @Test
    fun listSpanningTwoNotificationsFollowsTotalLength() {
        val single = hex("ff 00 d9 13 00 04 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 31 38 31 35 33 33 31 32 2e 6d 70 33 00 00 6b 25 52 38 00 00 82 00 00 00 00 08 ff ff 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 32 31 31 36 30 30 30 33 2e 6d 70 33 00 00 6b 29 4d 02 00 0b f2 00 00 00 00 c3 ff ff 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 32 31 31 36 32 31 33 39 2e 6d 70 33 00 00 6b 29 52 12 00 03 42 00 00 00 00 35 ff ff 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 32 31 31 37 30 39 32 31 2e 6d 70 33 00 00 6b 29 5d 40 00 02 92 00 00 00 00 2a ff ff a2 05")
        val one = PenDirectory()
        assertTrue(one.append(single))
        assertEquals(4, one.files().size)

        val first = hex("ff 01 0e 13 00 05 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 31 38 31 35 33 33 31 32 2e 6d 70 33 00 00 6b 25 52 38 00 00 82 00 00 00 00 08 ff ff 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 32 31 31 36 30 30 30 33 2e 6d 70 33 00 00 6b 29 4d 02 00 0b f2 00 00 00 00 c3 ff ff 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 32 31 31 36 32 31 33 39 2e 6d 70 33 00 00 6b 29 52 12 00 03 42 00 00 00 00 35 ff ff 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 32 31 31 37 30 39 32 31 2e 6d 70 33 00 00 6b 29 5d 40 00 02 92 00 00 00 00 2a ff ff 24 4e 6f 74 65 5f 46 45 33 45 45 46 45 46 33 36 33 42 5f 32 30 32 36 31 32 32 31 31 37 33 37 33")
        val last = hex("ff 01 0e 2d 36 2e 6d 70 33 00 00 6b 29 63 e0 00 00 82 00 00 00 00 08 ff ff 05 33")
        assertTrue(AiPenCodec.isList(first))
        assertTrue(AiPenCodec.isList(last))
        val two = PenDirectory()
        assertFalse(two.append(first))
        assertTrue(two.append(last))
        val files = two.files()
        assertEquals(5, files.size)
        assertEquals("Note_FE3EEFEF363B_20261221173736.mp3", files.last().name)
        assertEquals(33280L, files.last().size)
        assertEquals(8L, files.last().seconds)
        // 音频包（FF FF FF 开头）不能被当成列表。
        assertFalse(AiPenCodec.isList(hex("ff ff ff 13 00 00 00 00")))
    }

    /** 按真机规则合成多包列表：每包最多 [mtu] 字节，首包 FF+总长+内容，续包 FF+总长+1D/2D+内容。 */
    private fun packets(count: Int, mtu: Int = 250): List<ByteArray> {
        val entries = (0 until count).flatMap { i ->
            val name = "Note_FE3EEFEF363B_2026122117%04d.mp3".format(i).toByteArray()
            listOf(name.size.toByte()) + name.toList() + hex("00 00 6b 29 63 e0 00 00 82 00 00 00 00 08 ff ff").toList()
        }
        val content = listOf(0x13.toByte(), (count shr 8).toByte(), count.toByte()) + entries + listOf(5.toByte(), 0x33.toByte())
        val total = content.size
        val head = byteArrayOf(-1, (total shr 8).toByte(), total.toByte())
        val out = mutableListOf(head + content.take(mtu - 3).toByteArray())
        var rest = content.drop(mtu - 3)
        while (rest.isNotEmpty()) {
            val part = rest.take(mtu - 4)
            rest = rest.drop(mtu - 4)
            out += head + byteArrayOf(if (rest.isEmpty()) 0x2d else 0x1d) + part.toByteArray()
        }
        return out
    }

    @Test
    fun longListsAcrossManyNotifications() {
        for (count in listOf(0, 1, 4, 5, 10, 20, 50, 51, 52, 200)) {
            val list = PenDirectory()
            val parts = packets(count)
            parts.forEachIndexed { i, p -> assertEquals("count=$count part=$i", i == parts.lastIndex, list.append(p)) }
            assertEquals("count=$count", count, list.files().size)
        }
        // 校尾跨包：让末包只剩 1 字节载荷。
        for (mtu in 60..250) {
            val list = PenDirectory()
            packets(7, mtu).forEach { list.append(it) }
            assertEquals("mtu=$mtu", 7, list.files().size)
        }
    }

    @Test
    fun levelIsLittleEndianDbfs() {
        fun db(v: Float) = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(v).array()
        assertEquals(0.5f, AiPenCodec.level(db(-30f))!!, 0.001f)
        assertEquals(0f, AiPenCodec.level(db(-90f))!!, 0f)
        assertEquals(1f, AiPenCodec.level(db(3f))!!, 0f)
        assertNull(AiPenCodec.level(ByteArray(3)))
    }
}
