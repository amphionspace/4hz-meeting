package ai.fourhz.meeting

import ai.fourhz.meeting.summary.SummaryTemplate
import ai.fourhz.meeting.summary.Templates
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 模板列表第二行：写了适用场合就用它，没写就列出小节，都没有取要求的第一句（去掉结尾冒号）。 */
class TemplateLinesTest {
    @Test fun builtInsHaveDescriptions() = assertTrue(Templates.builtIn.all { it.description.isNotBlank() && it.summaryLine == it.description })

    @Test fun sectionsComeFromHeadings() {
        val minutes = Templates.builtIn.first { it.id == "minutes" }
        assertEquals(listOf("会议概要", "讨论要点", "决定事项", "待办事项"), minutes.sections)
        assertEquals("结论 · 待办", SummaryTemplate("x", "周会", "## 结论\n只写进度\n## 待办\n").summaryLine)
        assertEquals("只列出待办事项", SummaryTemplate("x", "旧模板", "只列出待办事项：\n- [ ] 事项").summaryLine)
    }

    @Test fun descriptionSurvivesSaveAndOldDataStillLoads() {
        val t = SummaryTemplate("id1", "周会", "## 结论", description = "只看进度")
        assertEquals(listOf(t), Templates.custom(Templates.toJson(listOf(t))))
        val old = Templates.custom(JSONArray("""[{"id":"o","name":"旧","prompt":"## A"}]"""))
        assertEquals("", old.single().description)
        assertEquals("A", old.single().summaryLine)
    }
}
