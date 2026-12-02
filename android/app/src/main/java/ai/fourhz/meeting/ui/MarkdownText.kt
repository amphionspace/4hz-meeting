package ai.fourhz.meeting.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** 大模型总结用的简易 Markdown：标题、列表、待办框、加粗、表格（按等宽文字显示）。可以长按选择复制。 */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (raw in text.lines()) {
                val line = raw.trimEnd()
                val trimmed = line.trimStart()
                val indent = ((line.length - trimmed.length) / 2).coerceAtMost(3)
                when {
                    trimmed.isEmpty() -> Text("", style = MaterialTheme.typography.bodySmall)
                    trimmed.matches(Regex("^\\|?\\s*:?-{3,}.*")) -> Unit // 表格分隔行
                    trimmed.startsWith("|") -> Text(trimmed.trim('|').split('|').joinToString("  │  ") { it.trim() }, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                    trimmed.startsWith("#") -> {
                        val level = trimmed.takeWhile { it == '#' }.length
                        Text(inline(trimmed.drop(level).trim()), Modifier.padding(top = if (level <= 2) 8.dp else 4.dp),
                            style = if (level <= 2) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    trimmed.matches(Regex("^[-*+]\\s+\\[[ xX]]\\s+.*")) -> Bullet(indent, if (trimmed[3] == ' ') "☐" else "☑", trimmed.substring(6).trim())
                    trimmed.matches(Regex("^[-*+]\\s+.*")) -> Bullet(indent, "•", trimmed.drop(1).trim())
                    trimmed.matches(Regex("^\\d+[.、)]\\s*.*")) -> Bullet(indent, trimmed.takeWhile { it.isDigit() } + ".", trimmed.dropWhile { it.isDigit() }.drop(1).trim())
                    trimmed == "---" || trimmed == "***" -> Unit
                    else -> Text(inline(trimmed), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun Bullet(indent: Int, mark: String, body: String) {
    Row(Modifier.padding(start = (indent * 16).dp)) {
        Text(mark, Modifier.width(24.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(inline(body), style = MaterialTheme.typography.bodyLarge)
    }
}

/** **加粗**，其余标记原样去掉。 */
fun inline(text: String): AnnotatedString = buildAnnotatedString {
    var rest = text.replace("`", "")
    while (true) {
        val start = rest.indexOf("**")
        val end = if (start >= 0) rest.indexOf("**", start + 2) else -1
        if (start < 0 || end < 0) { append(rest); break }
        append(rest.substring(0, start))
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(rest.substring(start + 2, end)) }
        rest = rest.substring(end + 2)
    }
}
