package ai.fourhz.meeting.data

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 记住的人：名字 + 一段他自己的干净语音（会议服务给的注册音频），下次开会交给服务端直接认出。 */
data class Person(
    val id: String,
    val name: String,
    val audioFile: String,
    val speech: Double,
    val meetings: Int,
    val updatedAt: Long,
)

/**
 * 人物记忆，只存在本机：people/people.json + people/<id>.wav。
 * 规则：会议里有名字的说话人（自己起的、大模型认出的、或被认出的已知的人）才记住；没起名字的「说话人N」不记，免得列表里一堆陌生编号。
 */
class People(context: Context) {
    private val dir = File(context.filesDir, "people").apply { mkdirs() }
    private val index = File(dir, "people.json")

    @Synchronized fun all(): List<Person> = try {
        val a = JSONArray(index.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Person(it.getString("id"), it.getString("name"), it.getString("audio"), it.getDouble("speech"), it.getInt("meetings"), it.getLong("updated_at"))
        }.sortedByDescending { it.updatedAt }
    } catch (e: Exception) { emptyList() }

    @Synchronized private fun write(list: List<Person>) {
        val tmp = File(dir, "people.json.tmp")
        tmp.writeText(JSONArray(list.map { JSONObject().put("id", it.id).put("name", it.name).put("audio", it.audioFile).put("speech", it.speech).put("meetings", it.meetings).put("updated_at", it.updatedAt) }).toString())
        tmp.renameTo(index)
    }

    fun audio(p: Person) = File(dir, p.audioFile)

    @Synchronized fun rename(id: String, name: String) = write(all().map { if (it.id == id) it.copy(name = name.trim().take(20), updatedAt = System.currentTimeMillis()) else it })

    @Synchronized fun delete(id: String) {
        all().firstOrNull { it.id == id }?.let { audio(it).delete() }
        write(all().filter { it.id != id })
    }

    @Synchronized fun clear() { dir.listFiles()?.forEach { it.delete() } }

    /**
     * 开会前交给服务端的已知的人：最近更新的至多 20 位，音频时长在 [minSeconds, 30] 秒之间
     * （只要有一位不合格服务端会整批拒收，所以先在本地筛干净）。
     */
    fun knownSpeakers(minSeconds: Double): JSONArray {
        val out = JSONArray()
        for (p in all()) {
            if (out.length() >= 20) break
            val f = audio(p)
            if (!f.exists()) continue
            val seconds = wavSeconds(f) ?: continue
            if (seconds < minSeconds || seconds > 30) continue
            out.put(JSONObject().put("id", p.id).put("name", p.name).put("hotwords", JSONArray()).put("audio", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)))
        }
        return out
    }

    /**
     * 会后写入：[named] 是本场有名字的说话人（编号 → 名字），[known] 是服务端认出的已知的人（编号 → 人物 id），
     * [enrollments] 是编号 → base64 wav 注册音频（version 以 known- 开头的是已知的人自己的旧音频，不算新的）。
     * 返回本场说话人编号 → 记住的人 id。
     */
    @Synchronized fun remember(named: Map<String, String>, known: Map<String, String>, enrollments: Map<String, Pair<String, Double>>): Map<String, String> {
        val list = all().toMutableList()
        val linked = LinkedHashMap<String, String>()
        val now = System.currentTimeMillis()
        for ((speaker, name) in named) {
            val enrollment = enrollments[speaker]
            val existing = known[speaker]?.let { id -> list.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
            if (existing != null) {
                val p = list[existing]
                var updated = p.copy(name = name, meetings = p.meetings + 1, updatedAt = now)
                // 新的注册音频更长时换上（换了场合也更容易认出）
                if (enrollment != null && enrollment.second > p.speech) {
                    File(dir, p.audioFile).writeBytes(Base64.decode(enrollment.first, Base64.NO_WRAP))
                    updated = updated.copy(speech = enrollment.second)
                }
                list[existing] = updated; linked[speaker] = p.id
            } else if (enrollment != null) {
                val id = "p-" + UUID.randomUUID().toString().take(12)
                File(dir, "$id.wav").writeBytes(Base64.decode(enrollment.first, Base64.NO_WRAP))
                list += Person(id, name, "$id.wav", enrollment.second, 1, now); linked[speaker] = id
            }
        }
        write(list)
        return linked
    }

    /** 会议存下的注册音频（speakers.json 里的 enrollments）：编号 → (base64 wav, 秒)。 */
    fun enrollmentsOf(dir: File): Map<String, Pair<String, Double>> = try {
        val e = JSONObject(File(dir, "speakers.json").readText()).getJSONObject("enrollments")
        e.keys().asSequence().mapNotNull { k -> e.getJSONObject(k).takeIf { !it.optString("version").startsWith("known-") }?.let { k to (it.getString("audio") to it.getDouble("speech")) } }.toMap()
    } catch (ex: Exception) { emptyMap() }

    companion object {
        /** wav 时长（秒）；读不懂的返回 null。 */
        fun wavSeconds(f: File): Double? = try {
            val head = ByteArray(44).also { b -> f.inputStream().use { var n = 0; while (n < 44) { val r = it.read(b, n, 44 - n); if (r < 0) break; n += r } } }
            val h = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            if (String(h.array(), 0, 4) != "RIFF") null else {
                val byteRate = h.getInt(28)
                if (byteRate <= 0) null else (f.length() - 44).toDouble() / byteRate
            }
        } catch (e: Exception) { null }
    }
}
