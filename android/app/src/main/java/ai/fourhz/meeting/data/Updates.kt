package ai.fourhz.meeting.data

import ai.fourhz.meeting.BuildConfig
import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** GitHub 上的最新正式版本。 */
data class Release(val version: String, val pageUrl: String, val apkUrl: String?)

/**
 * 检查更新：问 GitHub 仓库的最新正式版本（Releases 里标为 Latest 的那个），比本机新就提示。
 * 只提示、不自动下载：用户点了用浏览器打开发布页，看更新内容再下载安装。
 */
object Updates {
    const val REPO = "amphionspace/4hz-meeting"
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()

    /** 「v0.3.2」「0.3.2」按数字逐段比较；比不了的当作不新。 */
    fun isNewer(remote: String, local: String = BuildConfig.VERSION_NAME): Boolean {
        fun parts(v: String): List<Int>? = v.trim().removePrefix("v").removePrefix("V").substringBefore('-').split('.').map { it.toIntOrNull() }.takeIf { p -> p.all { it != null } }?.map { it!! }
        val r = parts(remote) ?: return false
        val l = parts(local) ?: return false
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    fun parse(json: String): Release {
        val o = JSONObject(json)
        val assets = o.optJSONArray("assets")
        val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk") }?.optString("browser_download_url")
        return Release(o.getString("tag_name").removePrefix("v"), o.optString("html_url", "https://github.com/$REPO/releases/latest"), apk)
    }

    /** 失败时抛出带说明（按界面语言）的异常。 */
    suspend fun latest(): Release = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json").header("User-Agent", "4hz-meeting-android").build()
        val body = try {
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IllegalStateException(if (r.code == 403 || r.code == 429) tr(R.string.data_update_rate) else tr(R.string.data_update_failed, r.code))
                r.body?.string().orEmpty()
            }
        } catch (e: IllegalStateException) { throw e } catch (e: Exception) { throw IllegalStateException(tr(R.string.data_update_offline)) }
        try { parse(body) } catch (e: Exception) { throw IllegalStateException(tr(R.string.data_update_bad)) }
    }
}
