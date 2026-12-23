package ai.fourhz.meeting.data

import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.tr
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class Voiceprint(val id: String, val name: String, val usable: Boolean = true)
class VoiceError(message: String) : IOException(message)

class Voiceprints(settings: Settings) {
    private val key = settings.apiKey
    private val root = requireNotNull(StreamEndpoint.voiceRoot(settings.streamUrl))

    companion object {
        private const val LIST = "speaker-enrollments"
        const val MAX = 8
        private val http = OkHttpClient.Builder().followRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(20, TimeUnit.SECONDS).build()

        fun matched(result: JSONObject, candidates: Map<String, String>): String? {
            if (result.optString("status") != "matched") return null
            return candidates[result.optString("enrollment_id")]
        }
    }

    private fun request(path: String, method: String = "GET", body: RequestBody? = null): JSONObject {
        if (key.isBlank()) throw VoiceError(tr(R.string.data_voice_need_connect))
        val request = Request.Builder().url(root + path).header("Authorization", key).method(method, body).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw VoiceError(when (response.code) {
                401, 403 -> tr(R.string.data_voice_auth)
                404 -> tr(R.string.data_voice_not_found)
                400, 422 -> tr(R.string.data_voice_invalid)
                429 -> tr(R.string.data_voice_rate)
                else -> tr(R.string.data_voice_unavailable)
            })
            if (method == "DELETE" || method == "PATCH") return JSONObject()
            return JSONObject(response.body!!.string())
        }
    }

    fun list(): List<Voiceprint> {
        val voices = mutableListOf<Voiceprint>()
        do {
            val page = request("$LIST?limit=100&offset=${voices.size}")
            val items = page.getJSONArray("enrollments")
            for (i in 0 until items.length()) {
                val entry = items.getJSONObject(i)
                val id = entry.getString("enrollment_id")
                val usable = entry.optInt("member_count") == 3 && entry.optBoolean("speaker_identity_available", true)
                voices += Voiceprint(id, entry.optString("name").ifBlank { tr(R.string.data_voice_unnamed, id.takeLast(6)) }, usable)
            }
        } while (items.length() > 0 && voices.size < page.getInt("total"))
        return voices.distinctBy { it.id }
    }

    private fun audio(wav: ByteArray) = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("audio", "voice.wav", wav.toRequestBody("audio/wav".toMediaType()))

    fun register(name: String, clips: List<ByteArray>): Voiceprint {
        require(clips.size == 3)
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
        clips.forEachIndexed { index, wav ->
            form.addFormDataPart("audio", "clip-$index.wav", wav.toRequestBody("audio/wav".toMediaType()))
        }
        val body = form.addFormDataPart("name", name).addFormDataPart("scope", "api_key").build()
        val result = request(LIST, "POST", body)
        val id = result.getString("enrollment_id")
        if (!result.optBoolean("speaker_identity_available") || result.optString("status") != "ready") {
            try {
                delete(id)
            } catch (_: IOException) {
                throw VoiceError(tr(R.string.data_voice_cleanup_failed))
            }
            throw VoiceError(tr(R.string.data_voice_rejected))
        }
        return Voiceprint(id, name)
    }

    fun rename(voice: Voiceprint) {
        val body = JSONObject().put("name", voice.name).toString().toRequestBody("application/json".toMediaType())
        request("$LIST/${voice.id}", "PATCH", body)
    }

    fun delete(id: String) { request("$LIST/$id", "DELETE") }

    fun identify(wav: ByteArray, candidates: Map<String, String>): String? {
        require(candidates.size in 1..MAX)
        val body = audio(wav).addFormDataPart("candidate_enrollment_ids", JSONArray(candidates.keys).toString()).build()
        return matched(request("speaker-identify", "POST", body), candidates)
    }
}
