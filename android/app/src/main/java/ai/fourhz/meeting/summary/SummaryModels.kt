package ai.fourhz.meeting.summary

import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.stream.MeetingReducer
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一个大模型接口（OpenAI 兼容 /chat/completions）。[key] 在内存里是明文，落盘时由 Settings 加密。
 * [model] 选填：有的接口自带默认模型或在地址里已经指定，不填时请求里不带 model 字段。
 */
data class LlmModel(val id: String, val name: String, val baseUrl: String, val model: String, val key: String, val provider: String = Providers.CUSTOM) {
    val valid get() = baseUrl.trim().startsWith("https://") && key.isNotBlank()
    val host get() = baseUrl.trim().removePrefix("https://").substringBefore('/')
    /** 名称里误填了 Key（如把 Key 粘贴进名称栏）时不显示它，改用服务商 / 模型名 / 主机。 */
    fun safe(): LlmModel = if (looksLikeSecret(name, key)) copy(name = Providers.find(provider)?.name ?: model.trim().ifEmpty { host }) else this

    /** 列表里第二行：模型名 · 主机。 */
    val detail get() = listOf(model.trim().ifEmpty { "接口默认模型" }, host).joinToString(" · ")
}

/** 看起来像密钥：和 Key 相同、以 sk- 等开头的长串，或 24 位以上不含空格的字母数字串。 */
fun looksLikeSecret(text: String, key: String = ""): Boolean {
    val t = text.trim()
    if (t.isEmpty()) return false
    if (key.isNotBlank() && (t == key.trim() || (t.length >= 12 && key.contains(t)))) return true
    if (Regex("^(sk|ak|pk|key|api)[-_][A-Za-z0-9_\\-]{12,}$", RegexOption.IGNORE_CASE).matches(t)) return true
    if (t.contains(' ') || t.length < 24) return false
    // 密钥是高熵串：大小写和数字混在一起，或很长的十六进制；模型名（如 deepseek-v4-1-flash-261017）通常全小写
    return (t.any { it.isUpperCase() } && t.any { it.isLowerCase() } && t.count { it.isDigit() } >= 3) || Regex("^[0-9a-fA-F.]{32,}$").matches(t)
}

/** 常用官方服务商：选了就自动填好接口地址和常用模型，用户只填 Key。[model] 为空表示必须自己选（如豆包要填方舟里的模型 ID）。 */
data class Provider(val id: String, val name: String, val baseUrl: String, val model: String, val keyHint: String)

object Providers {
    const val CUSTOM = "custom"
    val all = listOf(
        Provider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat", "在 platform.deepseek.com 的 API keys 里创建"),
        Provider("qwen", "通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus", "在阿里云百炼控制台的 API-KEY 里创建"),
        Provider("kimi", "Kimi（月之暗面）", "https://api.moonshot.cn/v1", "moonshot-v1-32k", "在 platform.moonshot.cn 的 API Key 管理里创建"),
        Provider("glm", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash", "在 open.bigmodel.cn 的 API Keys 里创建"),
        Provider("doubao", "豆包（火山方舟）", "https://ark.cn-beijing.volces.com/api/v3", "", "在火山方舟控制台的 API Key 管理里创建；模型名填方舟里的模型 ID 或接入点 ID"),
        Provider("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3", "在 cloud.siliconflow.cn 的 API 密钥里创建"),
        Provider("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", "在 platform.openai.com 的 API keys 里创建"),
        Provider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "deepseek/deepseek-chat", "在 openrouter.ai 的 Keys 里创建，以 sk-or- 开头"),
    )
    fun find(id: String) = all.firstOrNull { it.id == id }
}

/**
 * 总结模板：[prompt] 写清要什么结构、侧重什么；[description] 一句话说明适合什么场合（选填）。
 * 内置模板不能改，可以复制后改。
 */
data class SummaryTemplate(val id: String, val name: String, val prompt: String, val builtIn: Boolean = false, val description: String = "") {
    /** 总结会包含的小节：要求里「## 标题」的行。 */
    val sections: List<String> get() = prompt.lines().map { it.trim() }.filter { it.startsWith("## ") }.map { it.removePrefix("## ").trim() }.filter { it.isNotEmpty() }

    /** 列表里第二行：用途说明；没写时列出小节；都没有时取要求的第一句。 */
    val summaryLine: String get() = description.trim().ifEmpty {
        sections.takeIf { it.isNotEmpty() }?.joinToString(" · ")
            ?: prompt.lineSequence().map { it.trim().trimEnd('：', ':') }.firstOrNull { it.isNotEmpty() } ?: ""
    }
}

/** 一份会议总结。同一场会可以用不同模板、不同模型各生成几份。 */
data class MeetingSummary(val id: String, val templateName: String, val modelName: String, val text: String, val createdAt: Long, val auto: Boolean) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("template", templateName).put("model", modelName).put("text", text).put("created_at", createdAt).put("auto", auto)
    companion object {
        fun parse(j: JSONObject) = MeetingSummary(j.getString("id"), j.getString("template"), j.getString("model"), j.getString("text"), j.getLong("created_at"), j.optBoolean("auto"))
        fun listToJson(list: List<MeetingSummary>) = JSONArray(list.map { it.toJson() })
        fun listFrom(a: JSONArray) = (0 until a.length()).map { parse(a.getJSONObject(it)) }
    }
}

object Templates {
    val builtIn = listOf(
        SummaryTemplate("minutes", "会议纪要", description = "完整记录：概要、讨论要点、决定和待办，适合内部例会", prompt = """
            按下面的结构写会议纪要：
            ## 会议概要
            两三句话说明这场会讨论了什么、结论是什么。
            ## 讨论要点
            按议题分条，写成「- **议题**：谁提出了什么、结论如何」。
            ## 决定事项
            会上明确定下来的事；没有就写「无」。
            ## 待办事项
            每条写成「- [ ] 事项 — 负责人 — 截止时间」，会上没提到负责人或时间的写「未提及」。
        """.trimIndent(), builtIn = true),
        SummaryTemplate("todo", "待办清单", description = "只列待办事项，带负责人和截止时间", prompt = """
            只列出会上提到的待办事项，每条一行：
            - [ ] 事项 — 负责人 — 截止时间
            负责人或时间没提到的写「未提及」。没有待办就只写「本场会议没有明确的待办」。
        """.trimIndent(), builtIn = true),
        SummaryTemplate("brief", "简报", description = "5 条以内的结论和风险，发给没参会的人", prompt = """
            写给没参会的人看的简报，不超过 5 条要点：
            - 先说结论和决定，再说关键分歧和风险
            - 每条不超过两句话
        """.trimIndent(), builtIn = true),
        SummaryTemplate("customer", "客户沟通", description = "客户背景、需求、顾虑、我方承诺和下一步", prompt = """
            这是一场和客户（或访谈对象）的沟通，按下面结构整理：
            ## 客户背景
            ## 需求与痛点
            ## 顾虑与异议
            ## 我方承诺
            ## 下一步
            每条写成「- [ ] 事项 — 负责人 — 时间」。
            原文里没有涉及的部分写「未涉及」，不要推测。
        """.trimIndent(), builtIn = true),
    )

    fun toJson(list: List<SummaryTemplate>) = JSONArray(list.filter { !it.builtIn }.map { JSONObject().put("id", it.id).put("name", it.name).put("prompt", it.prompt).put("description", it.description) })
    fun custom(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }.map { SummaryTemplate(it.getString("id"), it.getString("name"), it.getString("prompt"), description = it.optString("description")) }
}

/** 把会议整理成发给大模型的文字。纯函数，单测覆盖。 */
object SummaryPrompt {
    const val SYSTEM = """你是专业的会议纪要助手。只根据给出的会议转写写总结，不编造原文没有的内容。转写由语音识别生成，可能有错别字，说话人也可能分错，遇到明显的错别字按上下文理解。
输出要求（App 按这个格式排版，务必遵守）：
- 用简体中文和 Markdown；直接从第一个小节开始，不要开场白、不要重复会议标题和时间、不要结尾客套话。
- 小节标题只用「## 标题」；不要用表格、分隔线、代码块、引用。
- 要点用「- 」开头，一条只说一件事，简洁书面；需要强调主题时写成「- **主题**：内容」。
- 待办一律写成「- [ ] 事项 — 负责人 — 时间」，负责人或时间原文没提到就写「未提及」。
- 人名按转写里的称呼；数字、时间、金额保持原文。"""

    /** 一次请求最多带多少字的转写，超过就分段先提炼再合并。 */
    const val CHUNK_CHARS = 20_000

    /** 「[mm:ss] 名字：文字」，同一个人连续说的合成一段。 */
    fun transcript(m: Meeting): String {
        val out = StringBuilder()
        var lastSpeaker: String? = null
        for (l in m.lines.sortedBy { it.start }) {
            if (l.text.isBlank()) continue
            if (l.speakerId == lastSpeaker) { out.append(l.text.trim()); continue }
            if (out.isNotEmpty()) out.append('\n')
            out.append('[').append(MeetingReducer.clock(l.start)).append("] ").append(m.speakerName(l.speakerId)).append('：').append(l.text.trim())
            lastSpeaker = l.speakerId
        }
        return out.toString()
    }

    fun header(m: Meeting, glossary: List<String> = emptyList()): String {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(m.createdAt))
        val people = m.speakers.joinToString("、") { it.name }.ifEmpty { "未知" }
        // 时长写成「18 秒」「22 分钟」：写「00:18」时大模型会读成 18 分钟
        // 热词（常见人名、产品名、术语）：转写可能写成同音字，给模型一份正确写法
        val terms = glossary.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(30)
        val words = if (terms.isEmpty()) "" else "\n常见人名和术语的正确写法：${terms.joinToString("、")}（转写里的同音或近音写法按这里改正）"
        return "会议：${m.title}\n时间：$date，时长 ${spoken(m.durationSeconds)}\n发言人：$people$words\n（转写每行方括号里的时间，是从会议开始算起的分:秒）"
    }

    fun spoken(seconds: Double): String {
        val s = Math.round(seconds).toInt().coerceAtLeast(1)
        return when {
            s < 60 -> "$s 秒"
            s < 3600 -> if (s % 60 == 0) "${s / 60} 分钟" else "${s / 60} 分 ${s % 60} 秒"
            else -> "${s / 3600} 小时 ${(s % 3600) / 60} 分钟"
        }
    }

    /** 按行切段，每段不超过 [limit] 字（单行超长时硬切）。 */
    fun chunks(text: String, limit: Int = CHUNK_CHARS): List<String> {
        if (text.length <= limit) return listOf(text)
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        for (line in text.lines()) {
            var rest = line
            while (rest.length > limit) {
                if (current.isNotEmpty()) { parts += current.toString(); current.clear() }
                parts += rest.take(limit); rest = rest.drop(limit)
            }
            if (current.length + rest.length + 1 > limit && current.isNotEmpty()) { parts += current.toString(); current.clear() }
            if (current.isNotEmpty()) current.append('\n')
            current.append(rest)
        }
        if (current.isNotEmpty()) parts += current.toString()
        return parts
    }

    fun final(m: Meeting, template: SummaryTemplate, body: String, condensed: Boolean, glossary: List<String> = emptyList()) =
        "${template.prompt}\n\n${header(m, glossary)}\n\n" + (if (condensed) "下面是按时间顺序分段提炼的会议记录：\n" else "会议转写：\n") + body

    fun condense(m: Meeting, index: Int, total: Int, part: String, glossary: List<String> = emptyList()) =
        "这是一场长会议转写的第 ${index + 1}/$total 段。提炼这一段的讨论要点、观点（注明是谁说的）、决定和待办（含负责人和时间），保留人名、数字和专有名词，不要遗漏，不要评论。\n\n${header(m, glossary)}\n\n$part"
}
