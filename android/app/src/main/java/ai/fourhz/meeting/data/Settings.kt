package ai.fourhz.meeting.data

import ai.fourhz.meeting.BuildConfig
import ai.fourhz.meeting.summary.LlmModel
import ai.fourhz.meeting.summary.SummaryTemplate
import ai.fourhz.meeting.summary.Templates
import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 用户设置。API key 用 Android Keystore 里的密钥加密后保存，不进备份（见 backup_rules.xml）。 */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // 只有手动切换并验证过的地址覆盖构建默认值。旧版官方地址继续随环境迁移。
    private val savedUrl get() = prefs.getString("stream_url", null)
    val streamUrl get() = StreamEndpoint.resolve(savedUrl, BuildConfig.DEFAULT_STREAM_URL,
        explicit = prefs.getBoolean("stream_override", false))
    val realtime get() = StreamEndpoint.realtime(streamUrl)
    val apiKey get() = if (savedUrl == streamUrl) decrypt(prefs.getString("api_key", null)) else ""

    fun saveConnection(url: String, key: String) {
        if (url.trim() != savedUrl || key.trim() != apiKey) voiceSelection = emptyMap()
        prefs.edit().putString("stream_url", url.trim())
            .putBoolean("stream_override", url.trim() != BuildConfig.DEFAULT_STREAM_URL)
            .putString("api_key", encrypt(key.trim())).apply()
    }

    fun clearConnection() {
        voiceSelection = emptyMap()
        prefs.edit().remove("stream_url").remove("stream_override").remove("api_key").apply()
    }

    val configured get() = apiKey.isNotEmpty()

    val supportsVoices get() = StreamEndpoint.voiceRoot(streamUrl) != null

    // 选中的候选仅用于下一场会议或导入。切换服务或凭据即失效。
    private val candidates = androidx.compose.runtime.mutableStateOf(emptyMap<String, String>())
    var voiceSelection: Map<String, String>
        get() = candidates.value
        set(value) { candidates.value = value }

    /** 注册门槛（秒），以服务端 ready 里给的为准；从没连过时按 2 秒。 */
    var readySeconds: Double
        get() = prefs.getFloat("ready_seconds", 2f).toDouble()
        set(value) = prefs.edit().putFloat("ready_seconds", value.toFloat()).apply()

    var privacyAccepted: Boolean
        get() = prefs.getBoolean("privacy_accepted", false)
        set(value) = prefs.edit().putBoolean("privacy_accepted", value).apply()

    /**
     * 大模型列表（OpenAI 兼容接口），自动认名字和会议总结都从这里选。每个的 Key 单独加密。
     * 老版本只有一组 llm_base_url / llm_model / llm_key，第一次读取时迁移成列表里的「默认模型」。
     */
    var models: List<LlmModel>
        get() {
            val raw = prefs.getString("llm_models", null) ?: return migrateLegacyModel()
            return try {
                val a = JSONArray(raw)
                (0 until a.length()).map { a.getJSONObject(it) }.map { LlmModel(it.getString("id"), it.getString("name"), it.getString("base_url"), it.getString("model"), decrypt(it.optString("key").ifEmpty { null }), it.optString("provider", "custom")).safe() }
            } catch (e: Exception) { emptyList() }
        }
        set(value) = prefs.edit().putString("llm_models", JSONArray(value.map { it.safe() }.map {
            JSONObject().put("id", it.id).put("name", it.name.trim()).put("base_url", it.baseUrl.trim()).put("model", it.model.trim()).put("key", encrypt(it.key.trim()) ?: "").put("provider", it.provider)
        }).toString()).apply()

    private fun migrateLegacyModel(): List<LlmModel> {
        val url = prefs.getString("llm_base_url", "") ?: ""
        val list = if (url.isBlank()) emptyList() else listOf(LlmModel("default", "默认模型", url, prefs.getString("llm_model", "") ?: "", decrypt(prefs.getString("llm_key", null))))
        models = list
        if (list.isNotEmpty()) namingModelId = list[0].id
        prefs.edit().remove("llm_base_url").remove("llm_model").remove("llm_key").apply()
        return list
    }

    /**
     * 人物识别分两部分：
     * - 认人（[rememberPeople]，默认开）：开会时带上记住的人的声音让转写服务比对声音认出来，会后记住起了名字的说话人。不需要大模型。
     * - 认名字（[llmEnabled]，默认关）：把选中的大模型交给转写服务，从对话里认出名字、修正错字。开启前要用所选大模型实际测试通过。
     * 认名字的存储键沿用老版本「自动认名字」的 llm_enabled。
     */
    var rememberPeople: Boolean
        get() = prefs.getBoolean("remember_people", true)
        set(value) = prefs.edit().putBoolean("remember_people", value).apply()
    var llmEnabled: Boolean
        get() = prefs.getBoolean("llm_enabled", false)
        set(value) = prefs.edit().putBoolean("llm_enabled", value).apply()
    var namingModelId: String
        get() = prefs.getString("naming_model", "") ?: ""
        set(value) = prefs.edit().putString("naming_model", value).apply()
    val namingModel: LlmModel? get() = models.let { list -> list.firstOrNull { it.id == namingModelId } ?: list.firstOrNull() }
    val llmReady get() = !realtime && llmEnabled && namingModel?.valid == true
    /** 文字的查看方式：false 对话（按时间），true 分人（每人单独一页 / 一栏）。会中和会后共用，记住上次的选择。 */
    var transcriptByPerson: Boolean
        get() = prefs.getBoolean("transcript_by_person", false)
        set(value) = prefs.edit().putBoolean("transcript_by_person", value).apply()

    /** 在背贴上按键录音（不是 App 会议触发）时怎么处理："import" 录完自动下载并转写（默认），"ask" 开始时问是否实时转写，"none" 不处理。 */
    var penButton: String
        get() = prefs.getString("pen_button", "import")?.takeIf { it in listOf("import", "ask", "none") } ?: "import"
        set(value) = prefs.edit().putString("pen_button", value).apply()

    /** 检查更新：上次自动检查的时间；首页提示过、用户点开看过的版本不再提示。 */
    var updateCheckedAt: Long
        get() = prefs.getLong("update_checked_at", 0)
        set(value) = prefs.edit().putLong("update_checked_at", value).apply()
    var updateSeen: String
        get() = prefs.getString("update_seen", "") ?: ""
        set(value) = prefs.edit().putString("update_seen", value).apply()

    /** 认人是否生效（只看声音，和大模型无关）。 */
    val peopleReady get() = rememberPeople

    /** 会议总结：模板（内置 + 自建）、默认模板和模型、会后是否自动总结。 */
    var customTemplates: List<SummaryTemplate>
        get() = try { Templates.custom(JSONArray(prefs.getString("summary_templates", "[]"))) } catch (e: Exception) { emptyList() }
        set(value) = prefs.edit().putString("summary_templates", Templates.toJson(value).toString()).apply()
    val templates: List<SummaryTemplate> get() = Templates.builtIn + customTemplates
    var summaryTemplateId: String
        get() = prefs.getString("summary_template", Templates.builtIn[0].id) ?: Templates.builtIn[0].id
        set(value) = prefs.edit().putString("summary_template", value).apply()
    var summaryModelId: String
        get() = prefs.getString("summary_model", null) ?: models.firstOrNull()?.id ?: ""
        set(value) = prefs.edit().putString("summary_model", value).apply()
    var summaryAuto: Boolean
        get() = prefs.getBoolean("summary_auto", false)
        set(value) = prefs.edit().putBoolean("summary_auto", value).apply()

    /** 全局热词，每行一个，最多 30 个。 */
    var hotwords: List<String>
        get() = (prefs.getString("hotwords", "") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        set(value) = prefs.edit().putString("hotwords", value.map { it.trim().take(30) }.filter { it.isNotEmpty() }.distinct().take(30).joinToString("\n")).apply()

    /** 收音设备（见 InputDevices）：空表示跟随系统；[inputDeviceLabel] 用来在设备没连上时也能显示选的是哪个。 */
    var inputDevice: String
        get() = prefs.getString("input_device", "") ?: ""
        set(value) = prefs.edit().putString("input_device", value).apply()
    var inputDeviceLabel: String
        get() = prefs.getString("input_device_label", "") ?: ""
        set(value) = prefs.edit().putString("input_device_label", value).apply()

    var keepScreenOn: Boolean
        get() = prefs.getBoolean("keep_screen_on", true)
        set(value) = prefs.edit().putBoolean("keep_screen_on", value).apply()

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String? {
        if (plain.isEmpty()) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val data = cipher.iv + cipher.doFinal(plain.toByteArray())
        return Base64.encodeToString(data, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        return try {
            val data = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, data, 0, 12)) }
            String(cipher.doFinal(data, 12, data.size - 12))
        } catch (e: Exception) {
            "" // 密钥被系统清掉（如重装、恢复备份）时当作没配置，让用户重新填
        }
    }

    companion object { private const val ALIAS = "meeting-settings" }
}
