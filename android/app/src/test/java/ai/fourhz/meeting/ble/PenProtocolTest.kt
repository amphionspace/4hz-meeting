package ai.fourhz.meeting.ble

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class PenProtocolTest {
    private fun hex(text: String) = text.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun referenceCrcAndByteOrder() {
        assertArrayEquals(hex("5a 04 b1 01 85 91"), PenProtocol.frame(0xb1, byteArrayOf(1)))
        val capacity = hex("5a 0a 71 01 1d 00 78 1d 00 5d e8 aa")
        val reply = PenProtocol.reply(capacity)!!
        assertEquals(0x71, reply.code)
        assertEquals("可用 29 GB 93 MB，共 29 GB 120 MB", PenProtocol.capacity(reply.data))
        capacity[5] = 1
        assertNull(PenProtocol.reply(capacity))
    }

    @Test fun rejectsIncompleteAndOversizedFrames() {
        val full = PenProtocol.frame(7, ByteArray(237))
        assertNotNull(PenProtocol.reply(full))
        for (size in 0 until full.size) assertNull(PenProtocol.reply(full.copyOf(size)))
        assertThrows(IllegalArgumentException::class.java) { PenProtocol.frame(7, ByteArray(238)) }
    }

    @Test fun shortAndLongRecordingStatuses() {
        assertEquals(PenStatus(0, 0, 0), PenProtocol.status(ByteArray(5)))
        val paused = hex("02 01 01 02") + ByteArray(28)
        assertEquals(PenStatus(2, 258, 1), PenProtocol.status(paused))
        // 真机文件名长于文档预留，录音中帧可能超过 32 字节；只要模式和时长完整就接受。
        assertEquals(PenStatus(2, 258, 1), PenProtocol.status(paused.copyOf(5)))
        assertEquals(PenStatus(1, 9, 0), PenProtocol.status(hex("01 00 00 09") + ByteArray(40)))
        assertNull(PenProtocol.status(hex("02 01 01")))
        // 真机录音中帧（data 41 字节）：模式、来源、时长、文件名、高亮标记。
        val live = hex("01 01 00 0c") + "Note_FE3EEFEF363B_20261221162139.mp3".toByteArray() + byteArrayOf(0)
        assertEquals(PenStatus(1, 12, 1, "Note_FE3EEFEF363B_20261221162139.mp3"), PenProtocol.status(live))
        assertNull(PenProtocol.status(hex("03 00 00 00 00")))
        assertEquals(100, PenProtocol.battery(byteArrayOf(10)))
        assertEquals(11, PenProtocol.battery(byteArrayOf(11)))
        assertNull(PenProtocol.battery(byteArrayOf(-1)))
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
        assertFalse(list.append(frame))
        assertEquals(listOf(PenFile(name, 0, 0x6b255238, 33280, 8)), list.files())
        assertFalse(PenProtocol.isList(frame.copyOf(frame.size - 1)))
        assertFalse(PenProtocol.isList(hex("ff 00 03 13 00 00")))
        assertFalse(PenProtocol.isList(hex("ff ff ff 13 00 00 00 00")))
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
            assertEquals(size - 8, PenProtocol.audioLength(packet, 900))
            assertEquals(1, PenProtocol.audioLength(packet, 1))
        }
        assertThrows(IllegalArgumentException::class.java) { PenProtocol.audioLength(header, 10) }
    }

    @Test fun usbSwitchAndClockFollowDocument() {
        assertEquals(true, PenProtocol.usb(hex("01 01 01 00 02 0f")))
        assertEquals(false, PenProtocol.usb(hex("00 01 01 00 02 0f")))
        assertNull(PenProtocol.usb(byteArrayOf()))
        assertNull(PenProtocol.usb(hex("05")))
        assertArrayEquals(hex("20 26 12 09 14 58 32"), PenProtocol.clock(2026, 12, 9, 14, 58, 32))
        assertArrayEquals(hex("5a 04 a5 01") + PenProtocol.frame(0xa5, byteArrayOf(1)).takeLast(2).toByteArray(),
            PenProtocol.frame(0xa5, byteArrayOf(1)))
    }
}
