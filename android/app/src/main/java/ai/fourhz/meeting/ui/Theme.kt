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
    /** 说话人色：按本场第一次出现的顺序循环使用。 */
    val speakers = listOf(Color(0xFF315AA6), Color(0xFFB4532A), Color(0xFF2E7D6B), Color(0xFF8A4FB0), Color(0xFFB0306A), Color(0xFF5F7A1F), Color(0xFF1F7FA8), Color(0xFF8C6D1F))
    fun speaker(label: Int) = speakers[(label - 1).mod(speakers.size)]
}

@Composable
fun MeetingTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xFF8FB0EC), onPrimary = Color(0xFF0E1E3A))
    else lightColorScheme(primary = Palette.brand, onSurface = Palette.ink, onSurfaceVariant = Palette.muted, outlineVariant = Palette.border, error = Palette.danger, background = Color.White, surface = Color.White)
    MaterialTheme(colorScheme = colors, content = content)
}
