package ai.fourhz.meeting.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/** 从本地会议 WAV 生成单声道 AAC 上传副本。48 kbps 的三小时音频约 65 MB。 */
internal fun compressImport(wav: File, output: File, stopped: () -> Boolean) {
    val mime = MediaFormat.MIMETYPE_AUDIO_AAC
    val format = MediaFormat.createAudioFormat(mime, 16000, 1).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 48000)
    }
    val codec = MediaCodec.createEncoderByType(mime)
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val info = MediaCodec.BufferInfo()
            val buffer = ByteArray(8192)
            var track = -1
            var bytes = 0L
            var eof = false
            wav.inputStream().buffered().use { input ->
                check(input.skip(44) == 44L)
                while (!stopped()) {
                    val index = if (eof) -1 else codec.dequeueInputBuffer(1000)
                    if (index >= 0) {
                        val slot = codec.getInputBuffer(index)!!
                        val size = input.read(buffer, 0, minOf(slot.remaining(), buffer.size))
                        eof = size < 0
                        if (!eof) slot.put(buffer, 0, size)
                        codec.queueInputBuffer(index, 0, size.coerceAtLeast(0), bytes * 1000000L / 32000L,
                            if (eof) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!eof) bytes += size
                    }
                    val out = codec.dequeueOutputBuffer(info, if (index < 0) 10000L else 0L)
                    if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    } else if (out >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
                            muxer.writeSampleData(track, codec.getOutputBuffer(out)!!, info)
                        codec.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            if (track >= 0) muxer.stop()
        } finally {
            muxer.release()
        }
    } finally {
        codec.release()
    }
}
