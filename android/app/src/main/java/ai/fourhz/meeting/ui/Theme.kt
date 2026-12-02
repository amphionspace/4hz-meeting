package ai.fourhz.meeting.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 少量语义色：品牌色只用于主操作；琥珀只表示正在录音；绿只表示已注册/已保存；红只用于错误和删除。 */
object Palette {
    val brand = Color(0xFF315AA6)
    val ink = Color(0xFF24344E)
    val muted = Color(0xFF566781)
    val border = Color(0xFFDCE3EC)
    val recording = Color(0xFFD98A00)
    val ok = Color(0xFF2E7D4F)
    val danger = Color(0xFFC23B3B)
    /** 列表、设置等页面的底色；卡片和阅读页用白色。 */
    val page = Color(0xFFF4F6F9)
    val recordingSoft = Color(0xFFFFF4E0)
    val okSoft = Color(0xFFE7F3EC)
    /** 说话人色：按本场第一次出现的顺序循环使用。 */
    val speakers = listOf(Color(0xFF315AA6), Color(0xFFB4532A), Color(0xFF2E7D6B), Color(0xFF8A4FB0), Color(0xFFB0306A), Color(0xFF5F7A1F), Color(0xFF1F7FA8), Color(0xFF8C6D1F))
    fun speaker(label: Int) = speakers[(label - 1).mod(speakers.size)]
}

@Composable
fun MeetingTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xFF8FB0EC), onPrimary = Color(0xFF0E1E3A), secondaryContainer = Color(0xFF2A3A55), onSecondaryContainer = Color(0xFFD6E2FA))
    else lightColorScheme(
        primary = Palette.brand, onPrimary = Color.White,
        primaryContainer = Color(0xFFE6EDFA), onPrimaryContainer = Color(0xFF1C3D78),
        secondaryContainer = Color(0xFFE6EDFA), onSecondaryContainer = Color(0xFF1C3D78),
        onSurface = Palette.ink, onSurfaceVariant = Palette.muted, outline = Color(0xFFB8C3D3), outlineVariant = Palette.border,
        error = Palette.danger, background = Palette.page, surface = Color.White,
        surfaceContainerLowest = Color.White, surfaceContainerLow = Palette.page, surfaceContainer = Color(0xFFF0F3F7),
        surfaceContainerHigh = Color(0xFFEAEEF4), surfaceContainerHighest = Color(0xFFE3E8EF),
    )
    MaterialTheme(colorScheme = colors, content = content)
}
