package ai.fourhz.meeting.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumeLedgerTest {
    @Test fun seqIsContinuousAndAckDropsConfirmedAudio() {
        val l = ResumeLedger()
        assertEquals(1L, l.add(ByteArray(6400)))
        assertEquals(2L, l.add(ByteArray(6400)))
        assertEquals(3L, l.add(ByteArray(100)))
        l.ack(2)
        assertEquals(100L, l.pendingBytes)
        assertEquals(3L, l.after(0)?.first) // 重连后从第一帧没确认的开始补发
        assertNull(l.after(3))
        l.ack(1) // 迟到的旧确认不回退
        assertEquals(2L, l.acked)
        l.ack(3)
        assertTrue(l.allAcked)
    }

    @Test fun ackBeyondWhatWasSentIsCapped() {
        val l = ResumeLedger()
        l.add(ByteArray(10))
        l.ack(99)
        assertEquals(1L, l.acked)
        assertEquals(2L, l.add(ByteArray(10)))
        assertFalse(l.allAcked)
    }

    @Test fun fullBufferRefusesWithoutSkippingSeq() {
        val l = ResumeLedger(maxBytes = 12_800)
        l.add(ByteArray(6400)); l.add(ByteArray(6400))
        assertNull(l.add(ByteArray(6400)))
        assertEquals(2L, l.lastSeq)
        l.ack(1)
        assertEquals(3L, l.add(ByteArray(6400)))
    }

    @Test fun replayedEventsAreSkipped() {
        val l = ResumeLedger()
        assertTrue(l.accept(1)); assertTrue(l.accept(2)); assertTrue(l.accept(5))
        assertFalse(l.accept(1)) // 重连后回放的 ready
        assertFalse(l.accept(5))
        assertTrue(l.accept(null)) // 旧协议没有 event_seq
        assertTrue(l.accept(6))
    }
}
