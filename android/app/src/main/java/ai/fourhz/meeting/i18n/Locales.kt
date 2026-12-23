package ai.fourhz.meeting.i18n

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import java.util.Locale

/**
 * 界面语言：跟随系统、简体中文或 English。
 * - Android 13 及以上用系统的「应用语言」（设置里也能改），和 App 内的选择是同一个值；
 * - 更早的系统存在本机，Activity、Service 和 Application 的 Context 都用 [wrap] 换成所选语言。
 * 默认资源是英文（values/），中文在 values-zh/；以后加语言时没翻译的部分显示英文。
 */
object Locales {
    enum class Choice(val tag: String) { SYSTEM(""), ZH("zh-CN"), EN("en") }

    private const val PREFS = "locale"
    private lateinit var app: Context
    @Volatile private var cached: Pair<String, Context>? = null

    fun init(context: Context) {
        app = context.applicationContext ?: context
        refresh(app)
    }

    fun choice(context: Context): Choice {
        val tag = if (Build.VERSION.SDK_INT >= 33)
            context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        else context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tag", "") ?: ""
        return when {
            tag.isEmpty() -> Choice.SYSTEM
            tag.startsWith("zh") -> Choice.ZH
            else -> Choice.EN
        }
    }

    /**
     * 切换语言。13 及以上交给系统（系统会自动重建界面）；更早的系统返回 true，调用方需要 recreate 当前 Activity。
     */
    fun set(context: Context, choice: Choice): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales =
                if (choice == Choice.SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(choice.tag)
            cached = null
            return false
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("tag", choice.tag).commit()
        cached = null
        return true
    }

    /** 13 以下：把 [base] 换成所选语言；13 及以上系统已经处理，原样返回。 */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = base.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tag", "") ?: ""
        if (tag.isEmpty()) return base
        val config = Configuration(base.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tag)) }
        return base.createConfigurationContext(config)
    }

    /** 根据 [context] 实际生效的语言更新 [Lang]。 */
    fun refresh(context: Context) {
        Lang.zh = current(context).language == "zh"
    }

    fun current(context: Context): Locale = context.resources.configuration.locales[0]

    /** 拿不到界面 Context 的地方（通知、错误提示）取文字，用所选语言。 */
    fun string(@StringRes id: Int, vararg args: Any): String {
        val tag = choice(app).tag + "|" + Locale.getDefault().toLanguageTag()
        val ctx = cached?.takeIf { it.first == tag }?.second ?: wrap(app).also { cached = tag to it }
        return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
    }
}

/** 简写：Locales.string。 */
fun tr(@StringRes id: Int, vararg args: Any): String = Locales.string(id, *args)
