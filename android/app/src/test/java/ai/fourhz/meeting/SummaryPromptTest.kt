package ai.fourhz.meeting

import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.data.MeetingStatus
import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.data.SavedSpeaker
import ai.fourhz.meeting.summary.LlmModel
import ai.fourhz.meeting.summary.MeetingSummary
import ai.fourhz.meeting.summary.SummaryPrompt
import ai.fourhz.meeting.summary.SummaryTemplate
import ai.fourhz.meeting.summary.Templates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SummaryPromptTest {
    private fun meeting(lines: List<SavedLine>) = Meeting("m1", "周会", 0L, 125.0, MeetingStatus.COMPLETE, null, false,
        listOf(SavedSpeaker("a", 1, "王凯"), SavedSpeaker("b", 2, "说话人 2")), lines)

    @Test fun transcriptMergesSameSpeakerAndKeepsOrder() {
        val m = meeting(listOf(
            SavedLine("b", 5.0, 6.0, "我同意。"),
            SavedLine("a", 0.0, 2.0, "先说进度。"),
            SavedLine("a", 2.0, 4.0, "下周上线。"),
            SavedLine("", 70.0, 71.0, "（未确认的人）"),
            SavedLine("a", 80.0, 81.0, "  "),
        ))
        assertEquals("[00:00] 王凯：先说进度。下周上线。\n[00:05] 说话人 2：我同意。\n[01:10] 未确认说话人：（未确认的人）", SummaryPrompt.transcript(m))
    }

    @Test fun reviewAndUnknownTurnsKeepTheirOwnTimestamps() {
        val m = meeting(listOf(
            SavedLine("", 0.0, 1.0, "开始吧，"),
            SavedLine("", 1.0, 2.0, "我先说两句。"),
            SavedLine("a", 2.0, 3.0, "要不要加一台？"),
            SavedLine("a", 3.0, 4.0, "[Check] 不要加。"),
            SavedLine("a", 4.0, 5.0, "先讨论。"),
        ))
        assertEquals(5, SummaryPrompt.transcript(m).lines().size)
        assertTrue(SummaryPrompt.transcript(m).contains("【待核对】不要加。"))
    }

    @Test fun shortTranscriptIsOneChunk() {
        assertEquals(listOf("a\nb"), SummaryPrompt.chunks("a\nb", 10))
    }

    @Test fun longTranscriptSplitsOnLinesWithinLimitAndLosesNothing() {
        val text = (1..50).joinToString("\n") { "第 $it 行：" + "很".repeat(it % 7 * 5) }
        val parts = SummaryPrompt.chunks(text, 120)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 120 })
        assertEquals(text, parts.joinToString("\n"))
    }

    @Test fun overlongSingleLineIsHardSplit() {
        val parts = SummaryPrompt.chunks("x".repeat(250), 100)
        assertEquals(listOf(100, 100, 50), parts.map { it.length })
    }

    @Test fun finalPromptCarriesTemplateHeaderAndTranscript() {
        val m = meeting(listOf(SavedLine("a", 0.0, 1.0, "你好")))
        val p = SummaryPrompt.final(m, SummaryTemplate("t", "我的模板", "只写结论"), SummaryPrompt.transcript(m), condensed = false)
        assertTrue(p.startsWith("只写结论"))
        assertTrue(p.contains("会议：周会") && p.contains("发言人：王凯、说话人 2") && p.contains("[00:00] 王凯：你好"))
        assertTrue("时长写成中文，不写 02:05", p.contains("时长 2 分 5 秒"))
        assertEquals("18 秒", SummaryPrompt.spoken(18.0))
        assertEquals("22 分 6 秒", SummaryPrompt.spoken(1326.0))
    }

    @Test fun modelNameIsOptional() {
        val noModel = LlmModel("1", "网关", "https://llm.example.com/v1", "", "sk-x")
        assertTrue(noModel.valid)
        assertEquals("接口默认模型 · llm.example.com", noModel.detail)
        assertEquals("deepseek-chat · llm.example.com", noModel.copy(model = "deepseek-chat").detail)
        assertFalse(noModel.copy(key = " ").valid)
        assertFalse(noModel.copy(baseUrl = "http://llm.example.com/v1").valid)
    }

    @Test fun endpointCandidatesTolerateCommonMistakes() {
        assertEquals(listOf("https://api.x.com/v1"), ai.fourhz.meeting.summary.LlmClient.candidates("https://api.x.com/v1/chat/completions/"))
        assertEquals(listOf("https://api.x.com", "https://api.x.com/v1"), ai.fourhz.meeting.summary.LlmClient.candidates(" https://api.x.com/ "))
        assertEquals(listOf("https://open.bigmodel.cn/api/paas/v4"), ai.fourhz.meeting.summary.LlmClient.candidates("https://open.bigmodel.cn/api/paas/v4"))
        assertEquals(listOf("https://ark.cn-beijing.volces.com/api/v3"), ai.fourhz.meeting.summary.LlmClient.candidates("https://ark.cn-beijing.volces.com/api/v3/models"))
    }

    @Test fun providerErrorReasonIsExtractedAndShortened() {
        val c = ai.fourhz.meeting.summary.LlmClient
        assertEquals("Model name not specified, model name cannot be empty", c.reason("""{"error":{"code":"","message":"Model name not specified, model name cannot be empty (request id: 2026120206)","type":"new_api_error"}}"""))
        assertEquals("Token is invalid.", c.reason("""{"code":30014,"data":null,"message":"Token is invalid."}"""))
        assertEquals("令牌已过期或验证不正确", c.reason("""{"error":{"code":"401","message":"令牌已过期或验证不正确"}}"""))
        assertEquals(null, c.reason("<html>405 Not Allowed</html>"))
    }

    @Test fun everyProviderPresetIsHttps() {
        ai.fourhz.meeting.summary.Providers.all.forEach { assertTrue(it.baseUrl, it.baseUrl.startsWith("https://")) }
    }

    @Test fun keysPastedIntoNameAreNotShown() {
        val f = ai.fourhz.meeting.summary.LlmModel("1", "sk-Test0000Fake1111Example2222Key", "https://api.x.com/v1", "deepseek-chat", "sk-Test0000Fake1111Example2222Key")
        assertEquals("deepseek-chat", f.safe().name)
        assertEquals("DeepSeek", f.copy(name = "AbCdEf123456GhIjKl789012Mn", provider = "deepseek").safe().name)
        for (ok in listOf("deepseek-v4-1-flash-261017", "通义 Plus", "公司中转", "doubao-seed-2-1-pro-260915", "qwen-plus"))
            assertFalse(ok, ai.fourhz.meeting.summary.looksLikeSecret(ok, "sk-other"))
    }

    @Test fun summariesAndCustomTemplatesRoundTrip() {
        val s = MeetingSummary("s1", "会议纪要", "通义", "## 结论\n- 上线", 42L, auto = true)
        assertEquals(listOf(s), MeetingSummary.listFrom(MeetingSummary.listToJson(listOf(s))))
        val custom = SummaryTemplate("c1", "项目周会", "## 进度")
        assertEquals(listOf(custom), Templates.custom(Templates.toJson(Templates.builtIn + custom)))
    }

    @Test fun glossaryGoesIntoHeaderOnlyWhenSet() {
        val m = meeting(emptyList())
        assertFalse(SummaryPrompt.header(m).contains("正确写法"))
        assertTrue(SummaryPrompt.header(m, listOf("4Hz", " 王凯 ", "4Hz")).contains("常见人名和术语的正确写法：4Hz、王凯（"))
    }
}
