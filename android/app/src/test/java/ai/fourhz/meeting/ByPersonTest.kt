package ai.fourhz.meeting

import ai.fourhz.meeting.ui.UNCLAIMED_GROUP
import ai.fourhz.meeting.ui.groupByPerson
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class ByPersonTest {
    private val people = listOf(Triple("a", "张三", Color.Red), Triple("b", "李四", Color.Blue), Triple("c", "王五", Color.Green))

    @Test fun keepsEveryLineAndSpeakerOrder() {
        // 句子：(说话人, 文字)；"" 和不在名单里的都算未确认
        val lines = listOf("b" to "1", "a" to "2", "" to "3", "x" to "4", "a" to "5")
        val groups = groupByPerson(lines, { it.first }, people, Color.Gray)
        assertEquals(listOf("a", "b", "c", UNCLAIMED_GROUP), groups.map { it.id })
        assertEquals(listOf("2", "5"), groups[0].items.map { it.second })
        assertEquals(0, groups[2].items.size) // 没发言的人也有一页
        assertEquals(listOf("3", "4"), groups[3].items.map { it.second })
        assertEquals("未确认说话人", groups[3].name)
        // 一个字都不丢：分组后句子总数不变
        assertEquals(lines.size, groups.sumOf { it.items.size })
    }

    @Test fun noUnclaimedGroupWhenEveryoneKnown() {
        val groups = groupByPerson(listOf("a" to "1"), { it.first }, people, Color.Gray)
        assertEquals(3, groups.size)
    }
}
