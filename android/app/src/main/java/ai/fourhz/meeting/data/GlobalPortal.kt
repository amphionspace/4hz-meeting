package ai.fourhz.meeting.data

import ai.fourhz.meeting.R
import ai.fourhz.meeting.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class PortalFailure(val messageId: Int) : Exception()
class PortalSession(val email: String, val token: String)

class MeetingSetup(val id: Long, val key: String, val balance: String, val state: String, val name: String)

object GlobalPortal {
    private val domain = BuildConfig.MEETING_DOMAIN
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(18, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).followRedirects(false).build()
    }

    private suspend fun request(path: String, token: String? = null, body: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url("https://portal.$domain/api/" + path)
                .header("Accept", "application/json")
            if (token != null) request.header("Authorization", "Bearer " + token)
            if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
            client.newCall(request.build()).execute().use { response ->
                if (!response.isSuccessful) throw PortalFailure(when {
                    response.code == 429 -> R.string.account_limit
                    response.code == 409 && path == "auth/register" -> R.string.account_conflict
                    response.code == 401 && token != null -> R.string.account_expired
                    path == "meeting/delete" && response.code == 403 -> R.string.account_delete_password
                    path == "meeting/delete" && response.code == 409 -> R.string.account_delete_blocked
                    path == "auth/register" && response.code == 403 -> R.string.account_proof_failed
                    path == "auth/login" && response.code < 500 -> R.string.account_login_failed
                    path == "auth/register" && response.code == 400 -> R.string.account_register_failed
                    path == "auth/send-code" && response.code == 400 -> R.string.account_email_error
                    path == "meeting/bootstrap" && response.code == 409 -> R.string.account_key_error
                    else -> R.string.account_failed
                })
                val result = JSONObject(response.body!!.string())
                if (result.optString("code") !in listOf("success", "0", "200")) throw PortalFailure(R.string.account_failed)
                result.optJSONObject("data") ?: JSONObject()
            }
        }

    suspend fun sendCode(email: String) {
        request("auth/send-code", body = JSONObject().put("email", email).put("purpose", "register"))
    }

    suspend fun challenge(): String = request("meeting/challenge", body = JSONObject()).getString("challenge")

    /** 删除账号：先核对密码，再删这个账号下的声纹，最后删账号。中途失败可以重试。 */
    suspend fun deleteAccount(session: PortalSession, password: String, voices: Voiceprints?) {
        val fresh = try {
            authenticate(session.email, password, null)
        } catch (e: PortalFailure) {
            throw if (e.messageId == R.string.account_login_failed) PortalFailure(R.string.account_delete_password) else e
        }
        if (voices != null) withContext(Dispatchers.IO) { voices.list().forEach { voices.delete(it.id) } }
        request("meeting/delete", fresh.token, JSONObject().put("password", password))
    }

    suspend fun authenticate(email: String, password: String, code: String?, proof: JSONObject? = null): PortalSession {
        val body = JSONObject().put("email", email).put("password", password)
        if (code != null) {
            body.put("verification_code", code)
            body.put("meeting", JSONObject().put("channel", "4hz-meeting").put("platform", "android")
                .put("store", "google-play").put("version", BuildConfig.VERSION_NAME).put("proof", proof))
        }
        val result = request(if (code == null) "auth/login" else "auth/register", body = body)
        val token = result.getString("token")
        val address = result.getJSONObject("user").getString("email")
        if (token.isBlank() || !address.equals(email, ignoreCase = true)) throw PortalFailure(R.string.account_failed)
        return PortalSession(address, token)
    }

    suspend fun bootstrap(session: PortalSession) =
        parseSetup(session, request("meeting/bootstrap", session.token, JSONObject()))

    internal fun parseSetup(session: PortalSession, data: JSONObject): MeetingSetup {
        if (!data.optString("email").equals(session.email, true)) throw PortalFailure(R.string.account_expired)
        val id = data.optLong("key_id")
        val key = data.opt("raw_key") as? String
        if (id <= 0 || key.isNullOrBlank()) throw PortalFailure(R.string.account_key_error)
        val balance = data.getString("currency") + " " + data.get("balance").toString().toBigDecimal().toPlainString()
        val offer = data.getJSONObject("offer")
        return MeetingSetup(id, key, balance, offer.getString("state"), offer.optString("name"))
    }

    suspend fun claimUrl(session: PortalSession, keyId: Long): String {
        val ticket = request("meeting/ticket", session.token, JSONObject().put("key_id", keyId)).getString("ticket")
        if (!ticket.matches(Regex("[A-F0-9]{64}"))) throw PortalFailure(R.string.account_failed)
        return "https://$domain/meeting-offer.html#$ticket"
    }
}
