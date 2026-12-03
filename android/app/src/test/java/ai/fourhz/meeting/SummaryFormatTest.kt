package ai.fourhz.meeting

import ai.fourhz.meeting.ui.Block
import ai.fourhz.meeting.ui.SummaryFormat
import org.junit.Assert.assertEquals
import org.junit.Test

class SummaryFormatTest {
    @Test fun parsesSectionsBulletsAndTodos() {
        val blocks = SummaryFormat.parse("""
            ## 会议概要
            本次会议讨论了展会安排。

            ## 讨论要点
            - **分工**：说话人2负责演示区
              - 子项
            1. 第一点
            ---
            **决定事项**
            - [ ] 去仓库再拿一台设备 — 说话人2 — 今晚
            - [x] 提前装好资料 — 说话人3 — 未提及
            - [ ] 只写了事项
        """.trimIndent())
        assertEquals(listOf(
            Block.Heading("会议概要", 2),
            Block.Paragraph("本次会议讨论了展会安排。"),
            Block.Heading("讨论要点", 2),
            Block.Bullet("**分工**：说话人2负责演示区", 0, null),
            Block.Bullet("子项", 1, null),
            Block.Bullet("第一点", 0, "1"),
            Block.Heading("决定事项", 3),
            Block.Todo("去仓库再拿一台设备", "说话人2", "今晚", false),
            Block.Todo("提前装好资料", "说话人3", null, true),
            Block.Todo("只写了事项", null, null, false),
        ), blocks)
    }

    @Test fun tablesBecomeRowsAndSeparatorIsSkipped() {
        val blocks = SummaryFormat.parse("| 事项 | 负责人 |\n|---|---|\n| 拿设备 | 说话人2 |")
        assertEquals(listOf(Block.Table(listOf(listOf("事项", "负责人"), listOf("拿设备", "说话人2")))), blocks)
    }

    @Test fun dashedBulletsUnderTodoHeadingBecomeTodos() {
        val blocks = SummaryFormat.parse("## 待办事项\n- 今晚去仓库拿设备 – 说话人2 – 今晚\n## 讨论要点\n- 普通要点\n- 甲 — 乙 — 丙")
        assertEquals(listOf(
            Block.Heading("待办事项", 2), Block.Todo("今晚去仓库拿设备", "说话人2", "今晚", false),
            Block.Heading("讨论要点", 2), Block.Bullet("普通要点", 0, null), Block.Todo("甲", "乙", "丙", false),
        ), blocks)
    }

    @Test fun listPreviewPrefersOverviewAndRewritesTodos() {
        assertEquals("会议确定了上线时间。", ai.fourhz.meeting.ui.plainPreview("## 待办事项\n- [ ] 加快进度 — 未提及 — 未提及\n## 会议概要\n会议确定了上线时间。"))
        assertEquals("待办：加快进度；准备设备（说话人2）", ai.fourhz.meeting.ui.plainPreview("- [ ] 加快进度 — 未提及 — 未提及\n- [ ] 准备设备 — 说话人2 — 今晚"))
        assertEquals("分工：说话人2 负责演示", ai.fourhz.meeting.ui.plainPreview("## 讨论要点\n- **分工**：说话人2 负责演示"))
    }

    @Test fun todoSeparatorsAreTolerant() {
        assertEquals(Block.Todo("拿设备", "王凯", "周五", false), SummaryFormat.todo("拿设备 | 王凯 | 周五", false))
        assertEquals(Block.Todo("拿设备", "王凯", null, false), SummaryFormat.todo("拿设备—王凯", false))
    }
}
