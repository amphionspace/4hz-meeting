package ai.fourhz.meeting.audio

import ai.fourhz.meeting.data.VoiceError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRecordTest {
    private fun pcm(seconds: Double) = ByteArray((seconds * 32000).toInt() / 2 * 2) { (it % 7).toByte() }

    /** 按帧吐固定内容的假麦克风，可以在第 [pauseAt] 帧暂停、[resumeAt] 帧继续。 */
    private class FakeMic(val control: VoiceSample.Control, val pauseAt: Int = -1, val resumeAt: Int = -1, val stopAt: Int = Int.MAX_VALUE) : AudioSource {
        var frames = 0
        override val totalSeconds: Double? = null
        override fun read(frame: ByteArray): Int {
            if (frames == pauseAt) control.paused = true
            if (frames == resumeAt) control.paused = false
            if (frames == stopAt) control.finish = true
            frames++
            for (i in frame.indices) frame[i] = if (i % 2 == 0) 0 else 0x20
            return frame.size
        }
        override fun close() {}
    }

    @Test fun clipsSplitIntoSixSecondPiecesAndKeepLongTail() {
        assertEquals(2, VoiceSample.clips(pcm(15.0)).size)
        val three = VoiceSample.clips(pcm(17.0))
        assertEquals(3, three.size)
        assertEquals(44 + 160000, three[2].size)
        assertEquals(0, VoiceSample.clips(pcm(4.9)).size)
    }

    @Test fun recordStopsAtNeededLengthAndSkipsPausedAudio() {
        val c = VoiceSample.Control()
        val mic = FakeMic(c, pauseAt = 10, resumeAt = 30)
        val got = VoiceSample.record(mic, 2, c, { true }) { _, _ -> }
        assertEquals(2, got.size)
        // 12 秒 = 120 帧，暂停的 20 帧不算
        assertEquals(140, mic.frames)
    }

    @Test fun finishEarlyKeepsWholeClipsAndRejectsTooShort() {
        val c = VoiceSample.Control()
        assertEquals(1, VoiceSample.record(FakeMic(c, stopAt = 70), 3, c, { true }) { _, _ -> }.size)
        val d = VoiceSample.Control()
        assertThrows(VoiceError::class.java) { VoiceSample.record(FakeMic(d, stopAt = 30), 3, d, { true }) { _, _ -> } }
    }

    @Test fun levelIsLouderForLouderFrames() {
        val quiet = ByteArray(3200) { if (it % 2 == 0) 4 else 0 }
        val loud = ByteArray(3200) { if (it % 2 == 0) 0 else 0x30 }
        assertTrue(VoiceSample.level(loud, loud.size) > VoiceSample.level(quiet, quiet.size))
        assertEquals(0f, VoiceSample.level(ByteArray(0), 0))
    }
}
