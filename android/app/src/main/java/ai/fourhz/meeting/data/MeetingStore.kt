package ai.fourhz.meeting.data

import ai.fourhz.meeting.i18n.Lang
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** 会议转写状态。 */
enum class MeetingStatus { COMPLETE, INCOMPLETE, AUDIO_ONLY }

/** 转写不完整的原因，详情页按它说明。 */
enum class IncompleteReason { NETWORK, SERVICE, NOT_WAITED, STOPPED_IMPORT, CANCEL_PENDING, INTERRUPTED, NOT_CONNECTED }

data class SavedSpeaker(val id: String, val label: Int, val name: String)
data class SavedLine(val speakerId: String, val start: Double, val end: Double, val text: String)

data class Meeting(
    val id: String,
    val title: String,
    val createdAt: Long,
    val durationSeconds: Double,
    val status: MeetingStatus,
    val reason: IncompleteReason?,
    val imported: Boolean,
    val speakers: List<SavedSpeaker>,
    val lines: List<SavedLine>,
) {
    fun speakerName(id: String) = speakers.firstOrNull { it.id == id }?.name ?: "未确认说话人"
}

/**
 * 会议保存在应用私有目录：meetings/<id>/meeting.json + audio.wav。
 * 录音过程中写 audio.pcm（每块都落盘），结束时补上 WAV 头改名为 audio.wav；App 被杀后下次启动用 [recoverInterrupted] 找回。
 */
class MeetingStore(context: Context) {
    private val root = File(context.filesDir, "meetings").apply { mkdirs() }

    fun dir(id: String) = File(root, id)
    fun audio(id: String) = File(dir(id), "audio.wav")
    fun pcm(id: String) = File(dir(id), "audio.pcm")

    /** 会议存下的各说话人注册音频（speakers.json 里的 enrollments）：编号 → base64 wav。注册声纹时录音里切不出样本就用它兜底。 */
    fun enrollments(id: String): Map<String, String> = try {
        val e = JSONObject(File(dir(id), "speakers.json").readText()).getJSONObject("enrollments")
        e.keys().asSequence().mapNotNull { k -> e.getJSONObject(k).optString("audio").takeIf { it.isNotEmpty() }?.let { k to it } }.toMap()
    } catch (ex: Exception) { emptyMap() }

    fun list(): List<Meeting> = root.listFiles().orEmpty().mapNotNull { load(it.name) }.sortedByDescending { it.createdAt }

    fun load(id: String): Meeting? = try {
        parse(JSONObject(File(dir(id), "meeting.json").readText()))
    } catch (e: Exception) { null }

    /** A previous transcription can supply timings only when its WAV is identical. */
    internal fun playbackTimeline(meeting: Meeting): PlaybackTimeline {
        val lines = meeting.lines
        if (!meeting.imported || lines.distinctBy { it.start }.size == lines.size) return PlaybackTimeline(lines)
        val source = audio(meeting.id)
        val size = source.length()
        if (size <= 44) return PlaybackTimeline(lines)
        val reference = root.listFiles().orEmpty().asSequence()
            .filter { it.name != meeting.id && audio(it.name).length() == size }
            .mapNotNull { load(it.name) }
            .filter { it.lines.isNotEmpty() && it.lines.distinctBy { l -> l.start }.size == it.lines.size }
            .firstOrNull { candidate ->
                try {
                    sameRecording(source, audio(candidate.id))
                } catch (_: java.io.IOException) { false }
            }
        return PlaybackTimeline(lines, reference?.lines.orEmpty())
    }

    private fun sameRecording(a: File, b: File): Boolean {
        val left = ByteArray(65536)
        val right = ByteArray(left.size)
        java.io.DataInputStream(a.inputStream()).use { x ->
            java.io.DataInputStream(b.inputStream()).use { y ->
                var remaining = a.length()
                while (remaining > 0) {
                    val count = minOf(remaining, left.size.toLong()).toInt()
                    x.readFully(left, 0, count)
                    y.readFully(right, 0, count)
                    if (!left.contentEquals(right)) return false
                    remaining -= count
                }
                return x.read() == -1 && y.read() == -1
            }
        }
    }

    fun save(meeting: Meeting) {
        val dir = dir(meeting.id).apply { mkdirs() }
        val tmp = File(dir, "meeting.json.tmp")
        tmp.writeText(toJson(meeting).toString())
        if (!tmp.renameTo(File(dir, "meeting.json"))) throw IllegalStateException(Lang.pick("保存失败", "Save failed"))
    }

    fun delete(id: String) = dir(id).deleteRecursively()

    /** 会议总结单独存在 summaries.json：后台生成总结时不会和详情页改会议内容互相覆盖。 */
    fun summaries(id: String): List<ai.fourhz.meeting.summary.MeetingSummary> = try {
        ai.fourhz.meeting.summary.MeetingSummary.listFrom(JSONArray(File(dir(id), "summaries.json").readText())).sortedByDescending { it.createdAt }
    } catch (e: Exception) { emptyList() }

    @Synchronized fun addSummary(id: String, summary: ai.fourhz.meeting.summary.MeetingSummary) = writeSummaries(id, summaries(id) + summary)
    @Synchronized fun deleteSummary(id: String, summaryId: String) = writeSummaries(id, summaries(id).filter { it.id != summaryId })

    private fun writeSummaries(id: String, list: List<ai.fourhz.meeting.summary.MeetingSummary>) {
        val dir = dir(id).takeIf { it.exists() } ?: return
        val tmp = File(dir, "summaries.json.tmp")
        tmp.writeText(ai.fourhz.meeting.summary.MeetingSummary.listToJson(list).toString())
        if (!tmp.renameTo(File(dir, "summaries.json"))) throw IllegalStateException(Lang.pick("保存失败", "Save failed"))
    }

    /** 把录音时写的 audio.pcm 补上 WAV 头，改名为 audio.wav。返回时长（秒）。 */
    fun finishAudio(id: String): Double {
        val pcm = pcm(id)
        if (!pcm.exists()) return audio(id).takeIf { it.exists() }?.let { (it.length() - 44) / 32000.0 } ?: 0.0
        val wav = audio(id)
        RandomAccessFile(wav, "rw").use { out ->
            out.setLength(0)
            out.write(wavHeader(pcm.length()))
            pcm.inputStream().use { input -> input.copyTo(object : java.io.OutputStream() {
                override fun write(b: Int) = out.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            }) }
        }
        pcm.delete()
        return (wav.length() - 44) / 32000.0
    }

    /** 上次 App 意外退出时留下的录音：补成会议（转写不完整），返回找回的会议。 */
    fun recoverInterrupted(): List<Meeting> = root.listFiles().orEmpty().filter { File(it, "audio.pcm").exists() }.mapNotNull { dir ->
        val id = dir.name
        val existing = load(id)
        val duration = finishAudio(id)
        if (duration < 1 && existing == null) { dir.deleteRecursively(); return@mapNotNull null }
        val meeting = (existing ?: Meeting(id, defaultTitle(dir.lastModified()), dir.lastModified(), duration, MeetingStatus.INCOMPLETE,
            IncompleteReason.INTERRUPTED, false, emptyList(), emptyList()))
            .copy(durationSeconds = duration, status = if (existing?.lines?.isNotEmpty() == true) MeetingStatus.INCOMPLETE else MeetingStatus.AUDIO_ONLY, reason = IncompleteReason.INTERRUPTED)
        save(meeting); meeting
    }

    companion object {
        /** 默认会议标题，按界面语言：「12月23日 14:05 的会议」/「Meeting, Dec 23 14:05」。 */
        fun defaultTitle(time: Long): String = Lang.pick(
            java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date(time)) + " 的会议",
            "Meeting, " + java.text.SimpleDateFormat("MMM d HH:mm", java.util.Locale.ENGLISH).format(java.util.Date(time)))

        fun wavHeader(dataBytes: Long, rate: Int = 16000): ByteArray {
            val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()); b.putInt((36 + dataBytes).toInt()); b.put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(rate); b.putInt(rate * 2); b.putShort(2); b.putShort(16)
            b.put("data".toByteArray()); b.putInt(dataBytes.toInt())
            return b.array()
        }

        fun toJson(m: Meeting): JSONObject = JSONObject()
            .put("id", m.id).put("title", m.title).put("created_at", m.createdAt).put("duration", m.durationSeconds)
            .put("status", m.status.name).put("reason", m.reason?.name).put("imported", m.imported)
            .put("speakers", JSONArray(m.speakers.map { JSONObject().put("id", it.id).put("label", it.label).put("name", it.name) }))
            .put("lines", JSONArray(m.lines.map { JSONObject().put("speaker", it.speakerId).put("start", it.start).put("end", it.end).put("text", it.text) }))

        fun parse(j: JSONObject): Meeting {
            val speakers = j.getJSONArray("speakers").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { SavedSpeaker(it.getString("id"), it.getInt("label"), it.getString("name")) } }
            val lines = j.getJSONArray("lines").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { SavedLine(it.getString("speaker"), it.getDouble("start"), it.getDouble("end"), it.getString("text")) } }
            return Meeting(j.getString("id"), j.getString("title"), j.getLong("created_at"), j.getDouble("duration"),
                MeetingStatus.valueOf(j.getString("status")), j.optString("reason").takeIf { it.isNotEmpty() && it != "null" }?.let { IncompleteReason.valueOf(it) },
                j.optBoolean("imported"), speakers, lines)
            // 老版本存过的 "people"（说话人 → 记住的人）等字段已下线，读取时忽略
        }
    }
}
