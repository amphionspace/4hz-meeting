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

    init { migrateRegion() }

    /** 构建是否提供海外服务（只有正式环境有）。 */
    val hasGlobal get() = BuildConfig.GLOBAL_STREAM_URL.isNotEmpty()

    private val regionState = androidx.compose.runtime.mutableStateOf(Region.of(prefs.getString("region", null)) ?: Region.CN)
    /** 当前服务地区。切换只换用哪套地址和 Key，另一个地区的 Key、识别名单都保留。 */
    var region: Region
        get() = regionState.value
        set(value) {
            regionState.value = value
            prefs.edit().putString("region", value.id).apply()
            candidates.value = readSelection()
        }

    /** 自定义（自建或其他环境）地址；没填过时为空。 */
    val customUrl get() = prefs.getString("custom_url", null).orEmpty()

    fun urlOf(r: Region): String = when (r) {
        Region.CN -> BuildConfig.DEFAULT_STREAM_URL
        Region.GLOBAL -> BuildConfig.GLOBAL_STREAM_URL.ifEmpty { BuildConfig.DEFAULT_STREAM_URL }
        Region.CUSTOM -> customUrl.ifEmpty { BuildConfig.DEFAULT_STREAM_URL }
    }
    fun keyOf(r: Region): String = decrypt(prefs.getString("key_${r.id}", null))
    fun configured(r: Region) = keyOf(r).isNotEmpty() && (r != Region.CUSTOM || customUrl.isNotEmpty())

    val streamUrl get() = urlOf(region)
    val realtime get() = StreamEndpoint.realtime(streamUrl)
    val apiKey get() = keyOf(region)
    val globalManaged get() = prefs.getBoolean("global_managed", false)

    fun globalSession(): PortalSession? = runCatching {
        val data = JSONObject(decrypt(prefs.getString("global_session", null)))
        PortalSession(data.getString("email"), data.getString("token"))
    }.getOrNull()

    fun saveGlobalSession(session: PortalSession) {
        val data = JSONObject().put("email", session.email).put("token", session.token)
        val editor = prefs.edit().putString("global_session", encrypt(data.toString()))
        val changed = globalSession()?.email != session.email
        if (changed) editor.remove("global_pending")
        val clearManaged = changed && globalManaged
        if (clearManaged) editor.remove("key_global").remove("voice_selection_global").remove("global_managed")
        editor.apply()
        if (clearManaged && region == Region.GLOBAL) candidates.value = emptyMap()
    }

    var pendingGlobalKey: String
        get() = decrypt(prefs.getString("global_pending", null))
        set(value) = prefs.edit().putString("global_pending", encrypt(value)).apply()

    fun signOutGlobal() {
        val editor = prefs.edit().remove("global_session").remove("global_pending")
        if (prefs.getBoolean("global_managed", false)) {
            editor.remove("key_global").remove("voice_selection_global").remove("global_managed")
            if (region == Region.GLOBAL) candidates.value = emptyMap()
        }
        editor.apply()
    }

    /** 测试通过后保存某个地区的连接并切换到它。换了 Key 或地址时，这个地区的识别名单清空（声纹编号只在同一个账号下有效）。 */
    fun saveConnection(r: Region, url: String, key: String, managed: Boolean = false) {
        val changed = key.trim() != keyOf(r) || (r == Region.CUSTOM && url.trim() != customUrl)
        val e = prefs.edit().putString("key_${r.id}", encrypt(key.trim()))
        if (r == Region.GLOBAL) {
            e.remove("global_pending").putBoolean("global_managed", managed)
            if (!managed) e.remove("global_session")
        }
        if (r == Region.CUSTOM) e.putString("custom_url", url.trim())
        if (changed) e.remove("voice_selection_${r.id}")
        e.apply()
        region = r
    }

    /** 清空所有地区的连接（清除数据时用）。 */
    fun clearConnection() {
        val e = prefs.edit().remove("custom_url").remove("global_session").remove("global_pending").remove("global_managed")
        Region.entries.forEach { e.remove("key_${it.id}").remove("voice_selection_${it.id}") }
        e.apply()
        candidates.value = emptyMap()
    }

    val configured get() = configured(region)

    val supportsVoices get() = StreamEndpoint.voiceRoot(streamUrl) != null

    /** 老版本只有一组地址和 Key：按地址归到对应地区，Key 原样（仍是密文）挪过去，识别名单跟着走。只做一次。 */
    private fun migrateRegion() {
        if (prefs.contains("region")) return
        val saved = prefs.getString("stream_url", null)
        val key = prefs.getString("api_key", null)
        val e = prefs.edit()
        val r = if (key.isNullOrEmpty() && saved.isNullOrEmpty()) {
            val locale = java.util.Locale.getDefault()
            Region.initial(locale.language, locale.country, hasGlobal)
        } else Region.legacy(saved, prefs.getBoolean("stream_override", false), BuildConfig.DEFAULT_STREAM_URL, BuildConfig.GLOBAL_STREAM_URL)
        // 老版本里 Key 只在「存的地址 = 实际使用的地址」时有效；随环境迁走的旧官方地址的 Key 本来就不再使用，不搬过来
        val keyValid = r != Region.CN || saved.isNullOrEmpty() || saved == BuildConfig.DEFAULT_STREAM_URL
        if (!key.isNullOrEmpty() && keyValid) e.putString("key_${r.id}", key)
        if (r == Region.CUSTOM && !saved.isNullOrEmpty()) e.putString("custom_url", saved)
        if (keyValid) prefs.getString("voice_selection", null)?.let { e.putString("voice_selection_${r.id}", it) }
        e.remove("stream_url").remove("stream_override").remove("api_key").remove("voice_selection")
            .putString("region", r.id).apply()
    }

    // 识别名单：开会和导入时比对的声纹（编号 → 姓名），最多 8 人。按地区保存在本机，每场都用；换 Key 或地址即清空。
    private val candidates = androidx.compose.runtime.mutableStateOf(readSelection())
    var voiceSelection: Map<String, String>
        get() = candidates.value
        set(value) {
            candidates.value = value
            prefs.edit().putString("voice_selection_${region.id}", JSONObject(value).toString()).apply()
        }
    private fun readSelection(): Map<String, String> = runCatching {
        val o = JSONObject(prefs.getString("voice_selection_${region.id}", null) ?: return emptyMap())
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    /** 给说话人改名时是否同时存入声纹库（记住上次的选择，默认不勾）。 */
    var nameRegisters: Boolean
        get() = prefs.getBoolean("name_registers", false)
        set(value) = prefs.edit().putBoolean("name_registers", value).apply()

    /** 注册门槛（秒），以服务端 ready 里给的为准；从没连过时按 2 秒。 */
    var readySeconds: Double
        get() = prefs.getFloat("ready_seconds", 2f).toDouble()
        set(value) = prefs.edit().putFloat("ready_seconds", value.toFloat()).apply()

    var privacyAccepted: Boolean
        get() = prefs.getBoolean("privacy_accepted", false)
        set(value) = prefs.edit().putBoolean("privacy_accepted", value).apply()

    /**
     * 大模型列表（OpenAI 兼容接口），会议总结从这里选。每个的 Key 单独加密。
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
        val list = if (url.isBlank()) emptyList() else listOf(LlmModel("default", ai.fourhz.meeting.i18n.Lang.pick("默认模型", "Default model"), url, prefs.getString("llm_model", "") ?: "", decrypt(prefs.getString("llm_key", null))))
        models = list
        prefs.edit().remove("llm_base_url").remove("llm_model").remove("llm_key").apply()
        return list
    }

    /** 文字的查看方式：false 对话（按时间），true 分人（每人单独一页 / 一栏）。会中和会后共用，记住上次的选择。 */
    var transcriptByPerson: Boolean
        get() = prefs.getBoolean("transcript_by_person", false)
        set(value) = prefs.edit().putBoolean("transcript_by_person", value).apply()

    /** 检查更新：上次自动检查的时间；首页提示过、用户点开看过的版本不再提示。 */
    var updateCheckedAt: Long
        get() = prefs.getLong("update_checked_at", 0)
        set(value) = prefs.edit().putLong("update_checked_at", value).apply()
    var updateSeen: String
        get() = prefs.getString("update_seen", "") ?: ""
        set(value) = prefs.edit().putString("update_seen", value).apply()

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
