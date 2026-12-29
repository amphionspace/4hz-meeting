package ai.fourhz.meeting.audio

import ai.fourhz.meeting.stream.RecordingFailure
import ai.fourhz.meeting.stream.RecordingTask
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/** 16 kHz 单声道 WAV 超过 100 MiB 时只压缩上传副本，三小时 48 kbps 约 62 MiB。 */
internal fun compressRecording(wav: File, stopping: () -> Boolean): File {
    val output = File(wav.parentFile, "upload.m4a")
    val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    try {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 16000, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 48000)
        }
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            wav.inputStream().use { input ->
                check(input.skip(44) == 44L)
                val info = MediaCodec.BufferInfo()
                var track = -1
                var sent = 0L
                var eof = false
                while (true) {
                    if (stopping()) throw RecordingFailure(RecordingTask.CANCELLED)
                    if (!eof) {
                        val index = encoder.dequeueInputBuffer(10000)
                        if (index >= 0) {
                            val buffer = encoder.getInputBuffer(index)!!
                            val count = input.channel.read(buffer).coerceAtLeast(0)
                            eof = count == 0
                            encoder.queueInputBuffer(index, 0, count, sent * 1000000 / 32000,
                                if (eof) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            sent += count
                        }
                    }
                    val index = encoder.dequeueOutputBuffer(info, if (eof) 10000 else 0)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                    } else if (index >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            muxer.writeSampleData(track, encoder.getOutputBuffer(index)!!, info)
                        }
                        encoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
        return output
    } catch (error: Exception) {
        output.delete()
        throw error
    } finally {
        encoder.release()
    }
}
