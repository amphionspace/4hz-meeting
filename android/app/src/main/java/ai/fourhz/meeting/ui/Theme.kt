package ai.fourhz.meeting.ui

import ai.fourhz.meeting.BuildConfig
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp

/**
 * 语义色（数值见 docs/ui-redesign.md 第 4.1 节，三端同名）：品牌色只用于主操作；琥珀只表示正在录音；
 * 绿只表示已注册 / 已保存；红只用于错误和删除。浅色、深色各一套，由 [MeetingTheme] 按系统切换，
 * 调用处照旧写 `Palette.xxx`，深色下自动取深色值。
 */
object Palette {
    internal var dark by mutableStateOf(false)
    private fun pick(light: Long, night: Long) = Color(if (dark) night else light)

    /** accent：主按钮、选中、链接、开关开启。 */
    val brandLight = Color(BuildConfig.BRAND_COLOR)
    private val brandDark = Color.White.copy(alpha = 0.55f).compositeOver(brandLight)
    val brand get() = if (dark) brandDark else brandLight
    /** accent-soft：次按钮底、图标底、选中行、信息提示条。 */
    val brandSoft get() = brand.copy(alpha = 0.10f).compositeOver(paper)
    val ink get() = pick(0xFF24344E, 0xFFE6EDFB)
    val muted get() = pick(0xFF566781, 0xFFB3C0D4)
    /** faint：占位、禁用文字。 */
    val faint get() = pick(0xFF8A97AB, 0xFF7D8AA0)
    /** edge：卡片边框、分隔线。 */
    val border get() = pick(0xFFDCE3EC, 0xFF2F3D55)
    /** paper：卡片、列表。 */
    val paper get() = pick(0xFFFFFFFF, 0xFF18233A)
    /** page：列表、设置等页面的底色；卡片和阅读页用 [paper]。 */
    val page get() = pick(0xFFF4F6F9, 0xFF111A29)
    /** live：只表示正在录音。 */
    val recording get() = pick(0xFFD98A00, 0xFFF2B24A)
    val recordingSoft get() = pick(0xFFFFF4E0, 0xFF3A2C14)
    /** 搜索命中的底色；[markCurrent] 是正在看的那一处。只用于搜索，和品牌蓝、录音橙区分开。 */
    val mark get() = pick(0xFFFFEBA6, 0xFF4D3D10)
    val markCurrent get() = pick(0xFFFFC24A, 0xFF8C6A12)
    /** 浅底上的琥珀文字（警告标签），保证对比度。 */
    val recordingInk get() = pick(0xFF8A5600, 0xFFF2B24A)
    val ok get() = pick(0xFF2E7D4F, 0xFF7CC99C)
    val okSoft get() = pick(0xFFE7F3EC, 0xFF1C3A2B)
    val danger get() = pick(0xFFC23B3B, 0xFFFF9F97)
    val dangerSoft get() = pick(0xFFFDEEEE, 0xFF3D1F22)
    /** 说话人色：按本场第一次出现的顺序循环使用（深浅色共用）。 */
    val speakers = listOf(Color(0xFF315AA6), Color(0xFFB4532A), Color(0xFF2E7D6B), Color(0xFF8A4FB0), Color(0xFFB0306A), Color(0xFF5F7A1F), Color(0xFF1F7FA8), Color(0xFF8C6D1F))
    fun speaker(label: Int) = speakers[(label - 1).mod(speakers.size)]
}

/** 圆角三档：控件 12、卡片 16、胶囊。 */
val ControlShape = RoundedCornerShape(12.dp)
val CardShape = RoundedCornerShape(16.dp)
val PillShape = RoundedCornerShape(50)

@Composable
fun MeetingTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    // 先同步切换 Palette，再取色，保证这一帧取到的就是对应主题的值
    if (Palette.dark != dark) Palette.dark = dark
    val colors = if (dark) darkColorScheme(
        primary = Palette.brand, surfaceTint = Palette.brand, onPrimary = Color(0xFF0E1E3A),
        primaryContainer = Palette.brandSoft, onPrimaryContainer = Palette.brand,
        secondaryContainer = Palette.brandSoft, onSecondaryContainer = Palette.brand,
        onSurface = Palette.ink, onBackground = Palette.ink, onSurfaceVariant = Palette.muted,
        outline = Palette.faint, outlineVariant = Palette.border,
        error = Palette.danger, onError = Color(0xFF3D1F22), errorContainer = Palette.dangerSoft, onErrorContainer = Palette.danger,
        background = Palette.page, surface = Palette.paper,
        surfaceContainerLowest = Color(0xFF0D1522), surfaceContainerLow = Palette.page, surfaceContainer = Color(0xFF1D2942),
        surfaceContainerHigh = Color(0xFF233049), surfaceContainerHighest = Color(0xFF2A3852),
    )
    else lightColorScheme(
        primary = Palette.brand, surfaceTint = Palette.brand, onPrimary = Color.White,
        primaryContainer = Palette.brandSoft, onPrimaryContainer = Palette.brand,
        secondaryContainer = Palette.brandSoft, onSecondaryContainer = Palette.brand,
        onSurface = Palette.ink, onBackground = Palette.ink, onSurfaceVariant = Palette.muted,
        outline = Color(0xFFB8C3D3), outlineVariant = Palette.border,
        error = Palette.danger, errorContainer = Palette.dangerSoft, onErrorContainer = Palette.danger,
        background = Palette.page, surface = Palette.paper,
        surfaceContainerLowest = Color.White, surfaceContainerLow = Palette.page, surfaceContainer = Color(0xFFF0F3F7),
        surfaceContainerHigh = Color(0xFFEAEEF4), surfaceContainerHighest = Color(0xFFE3E8EF),
    )
    // 根上没有 Surface：没写颜色的文字默认取 ink，深色下不会是黑字
    MaterialTheme(colorScheme = colors) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides colors.onBackground, content = content)
    }
}
