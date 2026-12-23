package ai.fourhz.meeting.summary

import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.i18n.tr
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 调用失败的原因，界面按它给出可操作的提示。[needsModel] 为真时界面应该让用户选模型。 */
class LlmException(val userMessage: String, val needsModel: Boolean = false) : Exception(userMessage)

/** 测试结果：实际可用的接口地址（可能自动补了 /v1）。 */
data class LlmProbe(val baseUrl: String)

/**
 * OpenAI 兼容的 /chat/completions，非流式，在后台线程调用。
 * 为了兼容各家官方接口和中转站：
 * - 地址容错：去掉多填的 /chat/completions、末尾斜杠；地址不对（404/405/返回网页）且没写版本号时，自动再试一次加 /v1；
 * - 参数容错：模型不支持 temperature / max_tokens 时去掉重试；
 * - 错误提示带上服务商返回的原因（截短），能看出是 Key、模型名还是余额问题。
 */
object LlmClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(240, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val JSON = "application/json".toMediaType()

    /** 去掉多填的部分。 */
    fun normalize(url: String): String {
        var u = url.trim().trimEnd('/')
        for (suffix in listOf("/chat/completions", "/completions", "/models")) if (u.endsWith(suffix)) u = u.removeSuffix(suffix).trimEnd('/')
        return u
    }

    /** 依次尝试的地址：原样；没写版本号（/v1、/v4、/api/v3…）时再试加 /v1。 */
    fun candidates(url: String): List<String> {
        val u = normalize(url)
        return if (Regex("/v\\d+[a-z]*$").containsMatchIn(u)) listOf(u) else listOf(u, "$u/v1")
    }

    private fun cleanKey(key: String) = key.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()

    /** 服务商返回的错误原因（各家格式不同），截短。 */
    fun reason(body: String): String? = try {
        val j = JSONObject(body)
        val e = j.opt("error")
        val msg = when (e) {
            is JSONObject -> e.optString("message").ifEmpty { e.optString("code") }
            is String -> e
            else -> j.optString("message").ifEmpty { j.optString("msg") }
        }
        msg.replace(Regex("\\s*\\(?request[ _-]?id[^)]*\\)?", RegexOption.IGNORE_CASE), "").trim().take(80).ifEmpty { null }
    } catch (e: Exception) { null }

    private fun isHtml(contentType: String?, body: String) = contentType?.contains("html") == true || body.trimStart().startsWith("<")

    private fun mentionsModel(text: String) = Regex("model", RegexOption.IGNORE_CASE).containsMatchIn(text) || text.contains("模型")

    private class WrongEndpoint(val html: Boolean) : Exception()

    private fun send(request: Request, name: String): Triple<Int, String, String?> = try {
        http.newCall(request).execute().use { r -> Triple(r.code, r.body?.string().orEmpty(), r.header("Content-Type")) }
    } catch (e: java.net.SocketTimeoutException) {
        throw LlmException(tr(R.string.llm_error_timeout, name))
    } catch (e: java.net.UnknownHostException) {
        throw LlmException(tr(R.string.llm_error_unknown_host, name))
    } catch (e: IOException) {
        throw LlmException(tr(R.string.llm_error_unreachable, name))
    }

    /** 发一次 chat，自动处理地址和参数容错。返回（回复文字，实际地址）。 */
    private fun chatAt(model: LlmModel, system: String, user: String, maxTokens: Int?, allowEmpty: Boolean): Pair<String, String> {
        if (!model.valid) throw LlmException(tr(R.string.llm_error_incomplete, model.name))
        val name = model.name
        var lastHtml = false
        bases@ for (base in candidates(model.baseUrl)) {
            var temperature = true
            var tokens = maxTokens != null
            for (attempt in 0 until 3) {
                val body = JSONObject()
                    .apply { model.model.trim().takeIf { it.isNotEmpty() }?.let { put("model", it) } }
                    .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system)).put(JSONObject().put("role", "user").put("content", user)))
                    .apply { if (temperature) put("temperature", 0.3) }
                    .apply { if (tokens) put("max_tokens", maxTokens) }
                val request = try {
                    Request.Builder().url("$base/chat/completions").header("Authorization", "Bearer ${cleanKey(model.key)}").post(body.toString().toRequestBody(JSON)).build()
                } catch (e: IllegalArgumentException) { throw LlmException(tr(R.string.llm_error_bad_url_named, name)) }
                val (code, text, type) = send(request, name)
                val why = reason(text)
                val html = isHtml(type, text)
                when {
                    code in 200..299 && !html -> {
                        val content = try {
                            val msg = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                            if (msg.isNull("content")) "" else msg.optString("content")
                        } catch (e: Exception) { throw LlmException(tr(R.string.llm_error_bad_response, name)) }
                        val cleaned = content.replace(Regex("(?s)<think>.*?</think>"), "").trim()
                        if (cleaned.isEmpty() && !allowEmpty) throw LlmException(tr(R.string.llm_error_empty, name))
                        return cleaned to base
                    }
                    code == 404 && why != null && mentionsModel(why) -> throw LlmException(tr(R.string.llm_error_no_such_model, name, why), needsModel = true)
                    code == 404 || code == 405 || html -> { lastHtml = html; continue@bases }
                    code == 400 && temperature && why?.contains("temperature", ignoreCase = true) == true -> temperature = false
                    code == 400 && tokens && why?.contains("max_tokens", ignoreCase = true) == true -> tokens = false
                    (code == 400 || code == 422) && model.model.isBlank() -> throw LlmException(why?.let { tr(R.string.llm_error_needs_model_reason, name, it) } ?: tr(R.string.llm_error_needs_model, name), needsModel = true)
                    (code == 400 || code == 422) && why != null && mentionsModel(why) && Regex("not (found|exist|support)|invalid|does not|不存在|无效|不支持", RegexOption.IGNORE_CASE).containsMatchIn(why) ->
                        throw LlmException(tr(R.string.llm_error_wrong_model, name, why), needsModel = true)
                    code == 401 || code == 403 -> throw LlmException(why?.let { tr(R.string.llm_error_key_reason, name, it) } ?: tr(R.string.llm_error_key, name))
                    code == 402 -> throw LlmException(why?.let { tr(R.string.llm_error_balance_reason, name, it) } ?: tr(R.string.llm_error_balance, name))
                    code == 429 -> throw LlmException(why?.let { tr(R.string.llm_error_rate_reason, name, it) } ?: tr(R.string.llm_error_rate, name))
                    code in 300..399 -> throw LlmException(tr(R.string.llm_error_redirect, name))
                    else -> throw LlmException(why?.let { tr(R.string.llm_error_unavailable_reason, name, it) } ?: tr(R.string.llm_error_unavailable, name))
                }
            }
            throw LlmException(tr(R.string.llm_error_rejected, name))
        }
        throw LlmException(if (lastHtml) tr(R.string.llm_error_html, name) else tr(R.string.llm_error_wrong_url, name))
    }

    fun chat(model: LlmModel, system: String, user: String, maxTokens: Int? = null): String = chatAt(model, system, user, maxTokens, allowEmpty = false).first

    /** 设置页的「测试」：发一句很短的话。推理模型可能把额度用在思考上、回复为空，也算通过。返回实际可用的地址。 */
    fun test(model: LlmModel): LlmProbe = LlmProbe(chatAt(model, Lang.pick("你是测试助手。", "You are a test assistant."), Lang.pick("只回复两个字：可以", "Reply with one word: OK"), maxTokens = 64, allowEmpty = true).second)

    /** 拉取接口提供的模型列表（GET /models）。返回（模型 id 列表，实际地址）；接口不支持时抛出说明。 */
    fun listModels(model: LlmModel): Pair<List<String>, String> {
        if (!model.baseUrl.trim().startsWith("https://") || model.key.isBlank()) throw LlmException(tr(R.string.llm_error_fill_first))
        val name = model.name.ifBlank { tr(R.string.llm_this_api) }
        for (base in candidates(model.baseUrl)) {
            val request = try {
                Request.Builder().url("$base/models").header("Authorization", "Bearer ${cleanKey(model.key)}").get().build()
            } catch (e: IllegalArgumentException) { throw LlmException(tr(R.string.llm_error_bad_url)) }
            val (code, text, type) = send(request, name)
            if (code == 404 || code == 405 || isHtml(type, text)) continue
            if (code == 401 || code == 403) throw LlmException(reason(text)?.let { tr(R.string.llm_error_key_plain_reason, it) } ?: tr(R.string.llm_error_key_plain))
            if (code !in 200..299) throw LlmException(reason(text)?.let { tr(R.string.llm_error_list_reason, it) } ?: tr(R.string.llm_error_list_manual))
            val ids = try {
                val j = JSONObject(text)
                val arr = j.optJSONArray("data") ?: j.optJSONArray("models") ?: JSONArray()
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { it.optString("id").ifEmpty { it.optString("name") } } ?: arr.optString(i) }
            } catch (e: Exception) {
                try { JSONArray(text).let { a -> (0 until a.length()).map { a.optJSONObject(it)?.optString("id") ?: a.optString(it) } } } catch (_: Exception) { emptyList() }
            }.filter { it.isNotBlank() }.distinct().sorted()
            if (ids.isEmpty()) throw LlmException(tr(R.string.llm_error_list_empty))
            return ids to base
        }
        throw LlmException(tr(R.string.llm_error_list_unsupported))
    }
}
