package ai.fourhz.meeting.ui

import ai.fourhz.meeting.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 总结里的一块内容。 */
sealed interface Block {
    data class Heading(val text: String, val level: Int) : Block
    data class Paragraph(val text: String) : Block
    data class Bullet(val text: String, val indent: Int, val marker: String?) : Block
    /** 待办：「事项 — 负责人 — 时间」拆开；没按格式写的只有 [task]。 */
    data class Todo(val task: String, val owner: String?, val due: String?, val done: Boolean) : Block
    data class Table(val rows: List<List<String>>) : Block
}

/** 把大模型输出的 Markdown 解析成块。纯函数，单测覆盖。 */
object SummaryFormat {
    private val todoRe = Regex("^[-*+]\\s+\\[([ xX])]\\s*(.*)$")
    private val bulletRe = Regex("^[-*+•·]\\s+(.*)$")
    private val numberRe = Regex("^(\\d+)[.、)）]\\s*(.*)$")
    private val dashes = Regex("\\s(—|–|--|－)\\s")

    fun parse(markdown: String): List<Block> {
        val blocks = mutableListOf<Block>()
        val table = mutableListOf<List<String>>()
        fun flushTable() { if (table.isNotEmpty()) { blocks += Block.Table(table.toList()); table.clear() } }
        for (raw in markdown.replace("\r", "").lines()) {
            val line = raw.trimEnd()
            val t = line.trimStart()
            val indent = ((line.length - t.length) / 2).coerceAtMost(2)
            if (t.startsWith("|")) {
                if (!t.matches(Regex("^\\|?[\\s:|-]+$"))) table += t.trim('|').split('|').map { it.trim() }
                continue
            }
            flushTable()
            when {
                t.isEmpty() || t == "---" || t == "***" || t.startsWith("```") -> Unit
                t.startsWith("#") -> { val level = t.takeWhile { it == '#' }.length; t.drop(level).trim().takeIf { it.isNotEmpty() }?.let { blocks += Block.Heading(clean(it), level) } }
                // 单独一行加粗的小标题（「**决定事项**」）也当标题
                t.startsWith("**") && t.endsWith("**") && t.length in 5..30 && t.count { it == '*' } == 4 -> blocks += Block.Heading(t.trim('*').trim().trimEnd('：', ':'), 3)
                todoRe.matches(t) -> { val m = todoRe.find(t)!!; blocks += todo(m.groupValues[2], m.groupValues[1] != " ") }
                bulletRe.matches(t) -> {
                    val body = bulletRe.find(t)!!.groupValues[1].trim()
                    // 待办小节里，或写成「事项 — 负责人 — 时间」的列表项，也按待办显示
                    val inTodo = (blocks.lastOrNull { it is Block.Heading } as? Block.Heading)?.text?.let { h -> listOf("待办", "下一步", "行动项", "跟进", "To-do", "Todo", "Action item", "Next step", "Follow-up", "Follow up").any { h.contains(it, ignoreCase = true) } } == true
                    blocks += if (inTodo || dashes.findAll(body).count() >= 2) todo(body, false) else Block.Bullet(body, indent, null)
                }
                numberRe.matches(t) -> numberRe.find(t)!!.let { blocks += Block.Bullet(it.groupValues[2].trim(), indent, it.groupValues[1]) }
                else -> blocks += Block.Paragraph(t)
            }
        }
        flushTable()
        return blocks
    }

    private fun clean(s: String) = s.replace("**", "").trim()

    /** 「事项 — 负责人 — 截止时间」，分隔符兼容 —、--、｜、| 等。 */
    fun todo(text: String, done: Boolean): Block.Todo {
        val parts = text.split(Regex("\\s+(—|--|–|－|\\||｜)\\s+|\\s*—\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
        fun meaningful(s: String?) = s?.takeUnless { it == "未提及" || it == "无" || it == "-" || listOf("Not mentioned", "None", "N/A", "TBD").any { n -> it.equals(n, ignoreCase = true) } }
        return if (parts.size >= 3) Block.Todo(parts[0], meaningful(parts[1]), meaningful(parts.drop(2).joinToString(" ")), done)
        else if (parts.size == 2) Block.Todo(parts[0], meaningful(parts[1]), null, done)
        else Block.Todo(text.trim(), null, null, done)
    }
}

/** 会议总结的排版：小节标题带色条，正文行距宽松，待办拆成事项 + 负责人 / 时间标签。可以长按选择复制。 */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { SummaryFormat.parse(text) }
    SelectionContainer(modifier) {
        Column {
            blocks.forEachIndexed { i, b ->
                val prev = blocks.getOrNull(i - 1)
                val top = when {
                    i == 0 -> 0
                    b is Block.Heading -> if (b.level <= 2) 20 else 14
                    prev is Block.Heading -> 8
                    b is Block.Todo && prev is Block.Todo -> 8
                    b is Block.Bullet && prev is Block.Bullet -> 8
                    else -> 10
                }
                Spacer(Modifier.height(top.dp))
                when (b) {
                    is Block.Heading -> Heading(b)
                    is Block.Paragraph -> Text(inline(b.text), style = Body)
                    is Block.Bullet -> BulletRow(b)
                    is Block.Todo -> TodoRow(b, blocks.subList(0, i + 1).takeLastWhile { it is Block.Todo }.size)
                    is Block.Table -> TableBlock(b)
                }
            }
        }
    }
}

private val Body @Composable get() = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)

@Composable
private fun Heading(b: Block.Heading) {
    if (b.level <= 2) Row(Modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).fillMaxHeight().padding(vertical = 3.dp).clip(PillShape).background(MaterialTheme.colorScheme.primary))
        Spacer(Modifier.width(10.dp))
        Text(b.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    } else Text(b.text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun BulletRow(b: Block.Bullet) {
    Row(Modifier.padding(start = (b.indent * 18).dp)) {
        Box(Modifier.width(20.dp).height(26.dp), contentAlignment = Alignment.CenterStart) {
            if (b.marker != null) Text("${b.marker}.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            else Box(Modifier.size(if (b.indent == 0) 6.dp else 5.dp).clip(CircleShape).background(if (b.indent == 0) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outline))
        }
        Text(inline(b.text), style = Body)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TodoRow(b: Block.Todo, number: Int) {
    Row(Modifier.fillMaxWidth().clip(ControlShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 12.dp, vertical = 10.dp)) {
        // 序号徽标而不是复选框：这里不能勾选，不做成像控件的样子
        Box(Modifier.padding(top = 3.dp).size(20.dp).clip(CircleShape).background(if (b.done) Palette.okSoft else MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Text(if (b.done) "✓" else number.toString(), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
                color = if (b.done) Palette.ok else MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(inline(b.task), style = Body)
            if (b.owner != null || b.due != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                b.owner?.let { StatusTag(stringResource(R.string.ui_owner_tag, it), Tone.BRAND) }
                b.due?.let { StatusTag(stringResource(R.string.ui_due_tag, it), Tone.WARN) }

            }
        }
    }
}

@Composable
private fun TableBlock(b: Block.Table) {
    val header = b.rows.first()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 手机上表格放不下：每行展开成「列名：值」的小卡片
        for (row in b.rows.drop(1).ifEmpty { listOf(header) }) {
            Column(Modifier.fillMaxWidth().clip(ControlShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                row.forEachIndexed { i, cell ->
                    if (cell.isBlank()) return@forEachIndexed
                    val label = header.getOrNull(i)?.takeIf { b.rows.size > 1 && it.isNotBlank() }
                    Text(buildAnnotatedString {
                        label?.let { withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append("$it：") } }
                        append(inline(cell))
                    }, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** **加粗**，其余行内标记去掉。 */
fun inline(text: String): AnnotatedString = buildAnnotatedString {
    var rest = text.replace("`", "").replace(Regex("(?<!\\*)\\*(?!\\*)([^*]+)\\*(?!\\*)"), "$1")
    while (true) {
        val start = rest.indexOf("**")
        val end = if (start >= 0) rest.indexOf("**", start + 2) else -1
        if (start < 0 || end < 0) { append(rest.replace("**", "")); break }
        append(rest.substring(0, start))
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(rest.substring(start + 2, end)) }
        rest = rest.substring(end + 2)
    }
}
