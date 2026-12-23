package ai.fourhz.meeting

import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.summary.SummaryPrompt
import ai.fourhz.meeting.summary.Templates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 英文界面下，内置模板和总结提示词不能夹带中文，模板编号和中文版一致（已保存的默认模板继续有效）。 */
class EnglishContentTest {
    private val cjk = Regex("[\\u4e00-\\u9fa5]")

    @After fun reset() { Lang.zh = true }

    @Test fun builtInTemplatesKeepIdsAndAreEnglish() {
        val zhIds = Templates.builtIn.map { it.id }
        Lang.zh = false
        assertEquals(zhIds, Templates.builtIn.map { it.id })
        Templates.builtIn.forEach {
            assertFalse(it.name, cjk.containsMatchIn(it.name + it.description + it.prompt))
        }
        assertFalse(cjk.containsMatchIn(SummaryPrompt.SYSTEM))
    }
}
