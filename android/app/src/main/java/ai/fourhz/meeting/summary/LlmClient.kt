package ai.fourhz.meeting.summary

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 调用失败的原因，界面按它给出可操作的提示（不展示原始错误）。 */
class LlmException(val userMessage: String) : Exception(userMessage)

/** OpenAI 兼容的 /chat/completions，非流式。在后台线程调用。 */
object LlmClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(240, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    fun chat(model: LlmModel, system: String, user: String, maxTokens: Int? = null): String {
        if (!model.valid) throw LlmException("「${model.name}」的地址或 Key 不完整，请到设置里补全")
        val body = JSONObject()
            .apply { model.model.trim().takeIf { it.isNotEmpty() }?.let { put("model", it) } }
            .put("temperature", 0.3)
            .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system)).put(JSONObject().put("role", "user").put("content", user)))
            .apply { maxTokens?.let { put("max_tokens", it) } }
        val request = Request.Builder()
            .url(model.baseUrl.trim().trimEnd('/') + "/chat/completions")
            .header("Authorization", "Bearer ${model.key.trim()}")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val response = try { http.newCall(request).execute() } catch (e: java.net.SocketTimeoutException) {
            throw LlmException("「${model.name}」响应超时，稍后再试，或换一个模型")
        } catch (e: IOException) {
            throw LlmException("连不上「${model.name}」，检查网络和接口地址")
        } catch (e: IllegalArgumentException) {
            throw LlmException("「${model.name}」的接口地址格式不对")
        }
        response.use { r ->
            val text = r.body?.string().orEmpty()
            when {
                r.code == 401 || r.code == 403 -> throw LlmException("「${model.name}」的 Key 无效或没有权限")
                r.code == 404 -> throw LlmException("「${model.name}」的接口地址或模型名不对")
                r.code == 400 && model.model.isBlank() -> throw LlmException("「${model.name}」要求填写模型名，请到设置里补上")
                r.code == 429 -> throw LlmException("「${model.name}」请求太频繁或额度用完了，稍后再试")
                r.code in 300..399 -> throw LlmException("「${model.name}」的接口地址不对（发生了跳转），请填写完整的 …/v1 地址")
                !r.isSuccessful -> throw LlmException("「${model.name}」暂时不可用，稍后再试")
            }
            val content = try {
                JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
            } catch (e: Exception) { throw LlmException("「${model.name}」返回的内容格式不对，确认它兼容 OpenAI 接口") }
            // 一些推理模型会把思考过程放在 <think> 里，去掉
            return content.replace(Regex("(?s)<think>.*?</think>"), "").trim().ifEmpty { throw LlmException("「${model.name}」没有返回内容，换一个模型试试") }
        }
    }

    /** 设置页的「测试」：发一句很短的话看能不能回。 */
    fun test(model: LlmModel) { chat(model, "你是测试助手。", "只回复两个字：可以", maxTokens = 16) }
}
