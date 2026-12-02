package ai.fourhz.meeting.data

import ai.fourhz.meeting.BuildConfig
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

    var streamUrl: String
        get() = prefs.getString("stream_url", null) ?: BuildConfig.DEFAULT_STREAM_URL
        set(value) = prefs.edit().putString("stream_url", value.trim()).apply()

    var apiKey: String
        get() = decrypt(prefs.getString("api_key", null))
        set(value) = prefs.edit().putString("api_key", encrypt(value.trim())).apply()

    val configured get() = apiKey.isNotEmpty()

    /** 注册门槛（秒），以服务端 ready 里给的为准；从没连过时按 2 秒。 */
    var readySeconds: Double
        get() = prefs.getFloat("ready_seconds", 2f).toDouble()
        set(value) = prefs.edit().putFloat("ready_seconds", value.toFloat()).apply()

    var privacyAccepted: Boolean
        get() = prefs.getBoolean("privacy_accepted", false)
        set(value) = prefs.edit().putBoolean("privacy_accepted", value).apply()

    /** 自动认名字用的大模型（可选，默认关）：失败不影响录音和转写。 */
    var llmEnabled: Boolean
        get() = prefs.getBoolean("llm_enabled", false)
        set(value) = prefs.edit().putBoolean("llm_enabled", value).apply()
    var llmBaseUrl: String
        get() = prefs.getString("llm_base_url", "") ?: ""
        set(value) = prefs.edit().putString("llm_base_url", value.trim()).apply()
    var llmModel: String
        get() = prefs.getString("llm_model", "") ?: ""
        set(value) = prefs.edit().putString("llm_model", value.trim()).apply()
    var llmKey: String
        get() = decrypt(prefs.getString("llm_key", null))
        set(value) = prefs.edit().putString("llm_key", encrypt(value.trim())).apply()
    val llmReady get() = llmEnabled && llmBaseUrl.startsWith("https://") && llmModel.isNotEmpty() && llmKey.isNotEmpty()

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
