package ai.fourhz.meeting.data

import ai.fourhz.meeting.R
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

object GlobalPortal {
    const val vouchers = "https://fourhz.ai/#/console/recharge"
    private const val name = "4Hz Meeting"
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(18, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).followRedirects(false).build()
    }

    private suspend fun request(path: String, token: String? = null, body: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url("https://portal.fourhz.ai/api/" + path)
                .header("Accept", "application/json")
            if (token != null) request.header("Authorization", "Bearer " + token)
            if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
            client.newCall(request.build()).execute().use { response ->
                if (!response.isSuccessful) throw PortalFailure(when {
                    response.code == 429 -> R.string.account_limit
                    response.code == 409 -> R.string.account_conflict
                    response.code == 401 && token != null -> R.string.account_expired
                    path == "auth/login" && response.code < 500 -> R.string.account_login_failed
                    path == "auth/register" && response.code == 400 -> R.string.account_register_failed
                    path == "auth/send-code" && response.code == 400 -> R.string.account_email_error
                    path.startsWith("user/api-keys") -> R.string.account_key_error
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

    suspend fun authenticate(email: String, password: String, code: String?): PortalSession {
        val body = JSONObject().put("email", email).put("password", password)
        if (code != null) body.put("verification_code", code)
        val result = request(if (code == null) "auth/login" else "auth/register", body = body)
        val token = result.getString("token")
        val address = result.getJSONObject("user").getString("email")
        if (token.isBlank() || !address.equals(email, ignoreCase = true)) throw PortalFailure(R.string.account_failed)
        return PortalSession(address, token)
    }

    suspend fun balance(session: PortalSession): String {
        val result = request("user/balance", session.token)
        if (!result.getString("email").equals(session.email, ignoreCase = true)) throw PortalFailure(R.string.account_expired)
        return result.getString("currency") + " " + result.getString("balance").toBigDecimal().toPlainString()
    }

    // 每次重试先读取服务端列表，避免创建成功但响应丢失后再开一把 Key。
    suspend fun meetingKey(session: PortalSession): String = resolveKey { path, body ->
        request(path, session.token, body)
    }

    internal suspend fun resolveKey(call: suspend (String, JSONObject?) -> JSONObject): String {
        val path = "user/api-keys"
        val list = call(path, null)
        val keys = list.getJSONArray("keys")
        val matches = (0 until keys.length()).map { keys.getJSONObject(it) }.filter { it.optString("key_name") == name }
        val result = when {
            matches.isEmpty() && keys.length() < list.getInt("limit") -> call(path, JSONObject().put("key_name", name))
            matches.size == 1 && matches.single().optBoolean("has_secret") -> {
                val id = matches.single().getLong("id")
                call("$path/$id/secret", null)
            }
            else -> throw PortalFailure(R.string.account_key_error)
        }
        return (result.opt("raw_key") as? String)?.takeIf { it.isNotBlank() } ?: throw PortalFailure(R.string.account_key_error)
    }
}
