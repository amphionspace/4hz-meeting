package ai.fourhz.meeting.summary

import ai.fourhz.meeting.data.Meeting
import ai.fourhz.meeting.i18n.Lang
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
    val detail get() = listOf(model.trim().ifEmpty { Lang.pick("接口默认模型", "API default model") }, host).joinToString(" · ")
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
    /** 名称和 Key 说明按当前语言；每次读取时生成，切换语言后跟着变。 */
    val all get() = listOf(
        Provider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat", Lang.pick("在 platform.deepseek.com 的 API keys 里创建", "Create one under API keys at platform.deepseek.com")),
        Provider("qwen", Lang.pick("通义千问（阿里云百炼）", "Qwen (Alibaba Cloud Model Studio)"), "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus", Lang.pick("在阿里云百炼控制台的 API-KEY 里创建", "Create one under API-KEY in the Alibaba Cloud Model Studio console")),
        Provider("kimi", Lang.pick("Kimi（月之暗面）", "Kimi (Moonshot AI)"), "https://api.moonshot.cn/v1", "moonshot-v1-32k", Lang.pick("在 platform.moonshot.cn 的 API Key 管理里创建", "Create one under API Key management at platform.moonshot.cn")),
        Provider("glm", Lang.pick("智谱 GLM", "Zhipu GLM"), "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash", Lang.pick("在 open.bigmodel.cn 的 API Keys 里创建", "Create one under API Keys at open.bigmodel.cn")),
        Provider("doubao", Lang.pick("豆包（火山方舟）", "Doubao (Volcano Engine Ark)"), "https://ark.cn-beijing.volces.com/api/v3", "", Lang.pick("在火山方舟控制台的 API Key 管理里创建；模型名填方舟里的模型 ID 或接入点 ID", "Create one under API Key management in the Volcano Engine Ark console. For the model name, enter the model ID or endpoint ID from Ark")),
        Provider("siliconflow", Lang.pick("硅基流动", "SiliconFlow"), "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3", Lang.pick("在 cloud.siliconflow.cn 的 API 密钥里创建", "Create one under API keys at cloud.siliconflow.cn")),
        Provider("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", Lang.pick("在 platform.openai.com 的 API keys 里创建", "Create one under API keys at platform.openai.com")),
        Provider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "deepseek/deepseek-chat", Lang.pick("在 openrouter.ai 的 Keys 里创建，以 sk-or- 开头", "Create one under Keys at openrouter.ai. It starts with sk-or-")),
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
    /** 内置模板按当前语言生成（每次读取时算，切换语言后跟着变）；id 不随语言变。 */
    val builtIn: List<SummaryTemplate> get() = Lang.pick(zh, en)

    private val zh = listOf(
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

    private val en = listOf(
        SummaryTemplate("minutes", "Meeting minutes", description = "Full record: overview, discussion, decisions and action items. Good for internal meetings", prompt = """
            Write meeting minutes with the following structure:
            ## Overview
            Two or three sentences on what the meeting discussed and what it concluded.
            ## Discussion
            One bullet per topic, written as "- **Topic**: who raised what, and the outcome".
            ## Decisions
            What was clearly decided in the meeting; write "None" if nothing was.
            ## Action items
            One per line as "- [ ] Task — Owner — Due date". If the owner or date wasn't mentioned in the meeting, write "Not mentioned".
        """.trimIndent(), builtIn = true),
        SummaryTemplate("todo", "Action items", description = "Action items only, with owners and due dates", prompt = """
            List only the action items mentioned in the meeting, one per line:
            - [ ] Task — Owner — Due date
            If the owner or date wasn't mentioned, write "Not mentioned". If there are no action items, write only "No clear action items in this meeting".
        """.trimIndent(), builtIn = true),
        SummaryTemplate("brief", "Brief", description = "Up to 5 conclusions and risks for people who missed the meeting", prompt = """
            Write a brief for people who didn't attend the meeting, with no more than 5 points:
            - Start with conclusions and decisions, then key disagreements and risks
            - Keep each point to two sentences at most
        """.trimIndent(), builtIn = true),
        SummaryTemplate("customer", "Customer call", description = "Customer background, needs, concerns, our commitments and next steps", prompt = """
            This is a conversation with a customer (or interviewee). Organize it with the following structure:
            ## Customer background
            ## Needs and pain points
            ## Concerns and objections
            ## Our commitments
            ## Next steps
            Write each one as "- [ ] Task — Owner — Date".
            For any section the transcript doesn't cover, write "Not covered". Don't speculate.
        """.trimIndent(), builtIn = true),
    )

    fun toJson(list: List<SummaryTemplate>) = JSONArray(list.filter { !it.builtIn }.map { JSONObject().put("id", it.id).put("name", it.name).put("prompt", it.prompt).put("description", it.description) })
    fun custom(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }.map { SummaryTemplate(it.getString("id"), it.getString("name"), it.getString("prompt"), description = it.optString("description")) }
}

/** 把会议整理成发给大模型的文字。纯函数，单测覆盖。 */
object SummaryPrompt {
    /** 系统提示词：按当前语言，英文界面要求用英文写总结。 */
    val SYSTEM: String get() = Lang.pick(SYSTEM_ZH, SYSTEM_EN)

    private const val SYSTEM_ZH = """你是专业的会议纪要助手。只根据给出的会议转写写总结，不编造原文没有的内容。转写由语音识别生成，可能有错别字，说话人也可能分错，遇到明显的错别字按上下文理解。
标有【待核对】的文字仅供回听核实。如果决定、否定意见、承诺、负责人或待办仅来自这些文字，将其列为待确认事项。相邻的未确认说话人可能是不同的人。
输出要求（App 按这个格式排版，务必遵守）：
- 用简体中文和 Markdown；直接从第一个小节开始，不要开场白、不要重复会议标题和时间、不要结尾客套话。
- 小节标题只用「## 标题」；不要用表格、分隔线、代码块、引用。
- 要点用「- 」开头，一条只说一件事，简洁书面；需要强调主题时写成「- **主题**：内容」。
- 待办一律写成「- [ ] 事项 — 负责人 — 时间」，负责人或时间原文没提到就写「未提及」。
- 人名按转写里的称呼；数字、时间、金额保持原文。"""

    private const val SYSTEM_EN = """You are a professional meeting-minutes assistant. Write the summary only from the meeting transcript provided, and don't add anything that isn't in it. The transcript comes from speech recognition, so it may contain misrecognized words and speakers may be mislabeled; when a word is obviously wrong, interpret it from context.
Treat lines marked [Check] as uncertain. Keep decisions, objections, commitments, owners and tasks based solely on these lines unconfirmed. Adjacent unidentified speakers may be different people.
Output requirements (the app lays out the summary based on this format, so follow it strictly):
- Write in English, using Markdown. Start directly with the first section: no introduction, don't repeat the meeting title or time, and no closing remarks.
- Use only "## Heading" for section headings. Don't use tables, horizontal rules, code blocks or block quotes.
- Start each point with "- ", one point per item, concise and formal. To highlight a topic, write "- **Topic**: content".
- Always write action items as "- [ ] Task — Owner — Due date". If the transcript doesn't mention the owner or date, write "Not mentioned".
- Refer to people as they are named in the transcript. Keep numbers, times and amounts exactly as in the transcript."""

    /** 一次请求最多带多少字的转写，超过就分段先提炼再合并。 */
    const val CHUNK_CHARS = 20_000

    /** 「[mm:ss] 名字：文字」，同一个人连续说的合成一段。 */
    fun transcript(m: Meeting): String {
        val out = StringBuilder()
        var lastSpeaker: String? = null
        for (l in m.lines.sortedBy { it.start }) {
            if (l.text.isBlank()) continue
            val text = l.text.trim()
            val review = text.startsWith("【待核对】") || text.startsWith("[Check]")
            val content = if (review) {
                Lang.pick("【待核对】", "[Check] ") + text.removePrefix("【待核对】").removePrefix("[Check]").trimStart()
            } else text
            if (!review && l.speakerId.isNotBlank() && l.speakerId == lastSpeaker) {
                out.append(content)
                continue
            }
            if (out.isNotEmpty()) out.append('\n')
            out.append('[').append(MeetingReducer.clock(l.start)).append("] ").append(promptName(m.speakerName(l.speakerId))).append(Lang.pick("：", ": ")).append(content)
            lastSpeaker = if (review) null else l.speakerId
        }
        return out.toString()
    }

    /** 英文时把存储里的默认名（「说话人N」「未确认说话人」）换成英文；用户起的名字和中文原样。 */
    private fun promptName(name: String): String {
        if (Lang.zh) return name
        val n = name.trim()
        if (n == MeetingReducer.UNASSIGNED) return "Unconfirmed speaker"
        return Regex("^说话人\\s*(\\d+)$").matchEntire(n)?.let { "Speaker " + it.groupValues[1] } ?: name
    }

    fun header(m: Meeting, glossary: List<String> = emptyList()): String {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(m.createdAt))
        val people = m.speakers.joinToString(Lang.pick("、", ", ")) { promptName(it.name) }.ifEmpty { Lang.pick("未知", "Unknown") }
        // 时长写成「18 秒」「22 分钟」：写「00:18」时大模型会读成 18 分钟
        // 热词（常见人名、产品名、术语）：转写可能写成同音字，给模型一份正确写法
        val terms = glossary.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(30)
        if (!Lang.zh) {
            val words = if (terms.isEmpty()) "" else "\nCorrect spelling of common names and terms: ${terms.joinToString(", ")} (correct any similar-sounding spellings in the transcript to these)"
            return "Meeting: ${m.title}\nTime: $date, duration ${spoken(m.durationSeconds)}\nSpeakers: $people$words\n(The time in square brackets on each transcript line is minutes:seconds from the start of the meeting)"
        }
        val words = if (terms.isEmpty()) "" else "\n常见人名和术语的正确写法：${terms.joinToString("、")}（转写里的同音或近音写法按这里改正）"
        return "会议：${m.title}\n时间：$date，时长 ${spoken(m.durationSeconds)}\n发言人：$people$words\n（转写每行方括号里的时间，是从会议开始算起的分:秒）"
    }

    fun spoken(seconds: Double): String {
        val s = Math.round(seconds).toInt().coerceAtLeast(1)
        if (!Lang.zh) {
            fun n(v: Int, unit: String) = if (v == 1) "1 $unit" else "$v ${unit}s"
            return when {
                s < 60 -> n(s, "second")
                s < 3600 -> if (s % 60 == 0) n(s / 60, "minute") else n(s / 60, "minute") + " " + n(s % 60, "second")
                else -> n(s / 3600, "hour") + " " + n((s % 3600) / 60, "minute")
            }
        }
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
        "${template.prompt}\n\n${header(m, glossary)}\n\n" + (if (condensed) Lang.pick("下面是按时间顺序分段提炼的会议记录：\n", "Below are notes condensed from the meeting, part by part in chronological order:\n")
            else Lang.pick("会议转写：\n", "Meeting transcript:\n")) + body

    fun condense(m: Meeting, index: Int, total: Int, part: String, glossary: List<String> = emptyList()) =
        if (!Lang.zh) "This is part ${index + 1}/$total of a long meeting transcript. Extract this part's discussion points, opinions (noting who said them), decisions and action items (with owners and dates). Keep names, numbers and proper nouns, don't leave anything out, and don't add commentary.\n\n${header(m, glossary)}\n\n$part"
        else "这是一场长会议转写的第 ${index + 1}/$total 段。提炼这一段的讨论要点、观点（注明是谁说的）、决定和待办（含负责人和时间），保留人名、数字和专有名词，不要遗漏，不要评论。\n\n${header(m, glossary)}\n\n$part"
}
