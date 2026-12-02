package ai.fourhz.meeting.summary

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
        throw LlmException("「$name」响应超时，稍后再试，或换一个模型")
    } catch (e: java.net.UnknownHostException) {
        throw LlmException("找不到「$name」的接口地址，检查域名是否填错、网络是否可用")
    } catch (e: IOException) {
        throw LlmException("连不上「$name」，检查网络和接口地址")
    }

    /** 发一次 chat，自动处理地址和参数容错。返回（回复文字，实际地址）。 */
    private fun chatAt(model: LlmModel, system: String, user: String, maxTokens: Int?, allowEmpty: Boolean): Pair<String, String> {
        if (!model.valid) throw LlmException("「${model.name}」的地址或 Key 不完整，请到设置里补全")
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
                } catch (e: IllegalArgumentException) { throw LlmException("「$name」的接口地址格式不对，应以 https:// 开头") }
                val (code, text, type) = send(request, name)
                val why = reason(text)
                val html = isHtml(type, text)
                when {
                    code in 200..299 && !html -> {
                        val content = try {
                            val msg = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                            if (msg.isNull("content")) "" else msg.optString("content")
                        } catch (e: Exception) { throw LlmException("「$name」返回的内容格式不对，确认它兼容 OpenAI 接口") }
                        val cleaned = content.replace(Regex("(?s)<think>.*?</think>"), "").trim()
                        if (cleaned.isEmpty() && !allowEmpty) throw LlmException("「$name」没有返回内容，换一个模型试试")
                        return cleaned to base
                    }
                    code == 404 && why != null && mentionsModel(why) -> throw LlmException("「$name」没有这个模型：$why", needsModel = true)
                    code == 404 || code == 405 || html -> { lastHtml = html; continue@bases }
                    code == 400 && temperature && why?.contains("temperature", ignoreCase = true) == true -> temperature = false
                    code == 400 && tokens && why?.contains("max_tokens", ignoreCase = true) == true -> tokens = false
                    (code == 400 || code == 422) && model.model.isBlank() -> throw LlmException("「$name」需要选择模型" + (why?.let { "（$it）" } ?: ""), needsModel = true)
                    (code == 400 || code == 422) && why != null && mentionsModel(why) && Regex("not (found|exist|support)|invalid|does not|不存在|无效|不支持", RegexOption.IGNORE_CASE).containsMatchIn(why) ->
                        throw LlmException("「$name」的模型名不对：$why", needsModel = true)
                    code == 401 || code == 403 -> throw LlmException("「$name」的 Key 无效或没有权限" + (why?.let { "：$it" } ?: ""))
                    code == 402 -> throw LlmException("「$name」余额不足" + (why?.let { "：$it" } ?: ""))
                    code == 429 -> throw LlmException("「$name」请求太频繁或额度用完了，稍后再试" + (why?.let { "：$it" } ?: ""))
                    code in 300..399 -> throw LlmException("「$name」的接口地址不对（发生了跳转），请对照服务商文档填写接口地址")
                    else -> throw LlmException("「$name」暂时不可用" + (why?.let { "：$it" } ?: "，稍后再试"))
                }
            }
            throw LlmException("「$name」拒绝了请求，换一个模型试试")
        }
        throw LlmException(if (lastHtml) "「$name」的地址返回的是网页，不是接口。可能填成了官网地址，接口地址一般形如 https://api.xxx.com/v1"
            else "「$name」的接口地址不对，请对照服务商文档填写（一般以 /v1 结尾）")
    }

    fun chat(model: LlmModel, system: String, user: String, maxTokens: Int? = null): String = chatAt(model, system, user, maxTokens, allowEmpty = false).first

    /** 设置页的「测试」：发一句很短的话。推理模型可能把额度用在思考上、回复为空，也算通过。返回实际可用的地址。 */
    fun test(model: LlmModel): LlmProbe = LlmProbe(chatAt(model, "你是测试助手。", "只回复两个字：可以", maxTokens = 64, allowEmpty = true).second)

    /** 拉取接口提供的模型列表（GET /models）。返回（模型 id 列表，实际地址）；接口不支持时抛出说明。 */
    fun listModels(model: LlmModel): Pair<List<String>, String> {
        if (!model.baseUrl.trim().startsWith("https://") || model.key.isBlank()) throw LlmException("先填好接口地址和 Key")
        val name = model.name.ifBlank { "这个接口" }
        for (base in candidates(model.baseUrl)) {
            val request = try {
                Request.Builder().url("$base/models").header("Authorization", "Bearer ${cleanKey(model.key)}").get().build()
            } catch (e: IllegalArgumentException) { throw LlmException("接口地址格式不对，应以 https:// 开头") }
            val (code, text, type) = send(request, name)
            if (code == 404 || code == 405 || isHtml(type, text)) continue
            if (code == 401 || code == 403) throw LlmException("Key 无效或没有权限" + (reason(text)?.let { "：$it" } ?: ""))
            if (code !in 200..299) throw LlmException("没能拉取模型列表" + (reason(text)?.let { "：$it" } ?: "，请手动填写模型名"))
            val ids = try {
                val j = JSONObject(text)
                val arr = j.optJSONArray("data") ?: j.optJSONArray("models") ?: JSONArray()
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { it.optString("id").ifEmpty { it.optString("name") } } ?: arr.optString(i) }
            } catch (e: Exception) {
                try { JSONArray(text).let { a -> (0 until a.length()).map { a.optJSONObject(it)?.optString("id") ?: a.optString(it) } } } catch (_: Exception) { emptyList() }
            }.filter { it.isNotBlank() }.distinct().sorted()
            if (ids.isEmpty()) throw LlmException("接口没有返回模型列表，请手动填写模型名")
            return ids to base
        }
        throw LlmException("这个接口不支持拉取模型列表，请手动填写模型名")
    }
}
