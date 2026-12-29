import Foundation

/// 一个大模型接口（OpenAI 兼容 /chat/completions）。[key] 在内存里是明文，落盘时存在钥匙串。
/// [model] 选填：有的接口自带默认模型，不填时请求里不带 model 字段。
struct LlmModel: Identifiable, Equatable {
    var id: String
    var name: String
    var baseUrl: String
    var model: String
    var key: String
    var provider: String = Providers.custom

    var valid: Bool { baseUrl.trimmingCharacters(in: .whitespaces).hasPrefix("https://") && !key.trimmingCharacters(in: .whitespaces).isEmpty }
    var host: String {
        let u = baseUrl.trimmingCharacters(in: .whitespaces)
        return String((u.hasPrefix("https://") ? String(u.dropFirst(8)) : u).split(separator: "/").first ?? "")
    }
    /// 名称里误填了 Key 时不显示它，改用服务商 / 模型名 / 主机。
    func safe() -> LlmModel {
        guard looksLikeSecret(name, key) else { return self }
        var m = self
        let trimmed = model.trimmingCharacters(in: .whitespaces)
        m.name = Providers.find(provider)?.name ?? (trimmed.isEmpty ? host : trimmed)
        return m
    }
    /// 列表里第二行：模型名 · 主机。
    var detail: String {
        let m = model.trimmingCharacters(in: .whitespaces)
        return [m.isEmpty ? String(localized: "接口默认模型") : m, host].joined(separator: " · ")
    }
}

/// 看起来像密钥：和 Key 相同、以 sk- 等开头的长串，或 24 位以上不含空格的高熵串。
func looksLikeSecret(_ text: String, _ key: String = "") -> Bool {
    let t = text.trimmingCharacters(in: .whitespaces)
    if t.isEmpty { return false }
    let k = key.trimmingCharacters(in: .whitespaces)
    if !k.isEmpty && (t == k || (t.count >= 12 && k.contains(t))) { return true }
    if t.range(of: "^(sk|ak|pk|key|api)[-_][A-Za-z0-9_\\-]{12,}$", options: [.regularExpression, .caseInsensitive]) != nil { return true }
    if t.contains(" ") || t.count < 24 { return false }
    let mixed = t.contains(where: \.isUppercase) && t.contains(where: \.isLowercase) && t.filter(\.isNumber).count >= 3
    return mixed || t.range(of: "^[0-9a-fA-F.]{32,}$", options: .regularExpression) != nil
}

/// 常用官方服务商：选了就自动填好接口地址和常用模型，用户只填 Key。
struct Provider: Identifiable { let id: String; let name: String; let baseUrl: String; let model: String; let keyHint: String }

enum Providers {
    static let custom = "custom"
    /// 名称和 Key 说明按界面语言。
    static let all: [Provider] = [
        Provider(id: "deepseek", name: "DeepSeek", baseUrl: "https://api.deepseek.com/v1", model: "deepseek-chat", keyHint: String(localized: "在 platform.deepseek.com 的 API keys 里创建")),
        Provider(id: "qwen", name: String(localized: "通义千问（阿里云百炼）"), baseUrl: "https://dashscope.aliyuncs.com/compatible-mode/v1", model: "qwen-plus", keyHint: String(localized: "在阿里云百炼控制台的 API-KEY 里创建")),
        Provider(id: "kimi", name: String(localized: "Kimi（月之暗面）"), baseUrl: "https://api.moonshot.cn/v1", model: "moonshot-v1-32k", keyHint: String(localized: "在 platform.moonshot.cn 的 API Key 管理里创建")),
        Provider(id: "glm", name: String(localized: "智谱 GLM"), baseUrl: "https://open.bigmodel.cn/api/paas/v4", model: "glm-4-flash", keyHint: String(localized: "在 open.bigmodel.cn 的 API Keys 里创建")),
        Provider(id: "doubao", name: String(localized: "豆包（火山方舟）"), baseUrl: "https://ark.cn-beijing.volces.com/api/v3", model: "", keyHint: String(localized: "在火山方舟控制台的 API Key 管理里创建；模型名填方舟里的模型 ID 或接入点 ID")),
        Provider(id: "siliconflow", name: String(localized: "硅基流动"), baseUrl: "https://api.siliconflow.cn/v1", model: "deepseek-ai/DeepSeek-V3", keyHint: String(localized: "在 cloud.siliconflow.cn 的 API 密钥里创建")),
        Provider(id: "openai", name: "OpenAI", baseUrl: "https://api.openai.com/v1", model: "gpt-4o-mini", keyHint: String(localized: "在 platform.openai.com 的 API keys 里创建")),
        Provider(id: "openrouter", name: "OpenRouter", baseUrl: "https://openrouter.ai/api/v1", model: "deepseek/deepseek-chat", keyHint: String(localized: "在 openrouter.ai 的 Keys 里创建，以 sk-or- 开头")),
    ]
    static func find(_ id: String) -> Provider? { all.first { $0.id == id } }
}

/// 总结模板：[prompt] 写清要什么结构；内置模板不能改，可以复制后改。
struct SummaryTemplate: Identifiable, Equatable {
    var id: String
    var name: String
    var prompt: String
    var builtIn = false
    var description = ""

    /// 总结会包含的小节：要求里「## 标题」的行。
    var sections: [String] {
        prompt.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { $0.hasPrefix("## ") }.map { String($0.dropFirst(3)).trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    var summaryLine: String {
        let d = description.trimmingCharacters(in: .whitespaces)
        if !d.isEmpty { return d }
        if !sections.isEmpty { return sections.joined(separator: " · ") }
        return prompt.split(separator: "\n").map { $0.trimmingCharacters(in: CharacterSet(charactersIn: " ：:")) }.first { !$0.isEmpty } ?? ""
    }
}

/// 一份会议总结。同一场会可以用不同模板、不同模型各生成几份。
struct MeetingSummary: Identifiable, Equatable {
    let id: String; let templateName: String; let modelName: String; let text: String; let createdAt: Date; let auto: Bool

    var json: JSON { ["id": id, "template": templateName, "model": modelName, "text": text, "created_at": Int64(createdAt.timeIntervalSince1970 * 1000), "auto": auto] }

    static func parse(_ j: JSON) -> MeetingSummary? {
        guard let id = j["id"] as? String, let text = j["text"] as? String else { return nil }
        return MeetingSummary(id: id, templateName: j.str("template"), modelName: j.str("model"), text: text,
                              createdAt: Date(timeIntervalSince1970: j.double("created_at", 0) / 1000), auto: j.bool("auto"))
    }
}

enum Templates {
    /// 内置模板按界面语言（英文文字与 Android 版一致）；id 不随语言变，已保存的选择继续有效。
    static var builtIn: [SummaryTemplate] { builtIn(.current) }

    static func builtIn(_ lang: AppLanguage) -> [SummaryTemplate] { lang.pick(zh, en) }

    private static let zh: [SummaryTemplate] = [
        SummaryTemplate(id: "minutes", name: "会议纪要", prompt: """
            按下面的结构写会议纪要：
            ## 会议概要
            两三句话说明这场会讨论了什么、结论是什么。
            ## 讨论要点
            按议题分条，写成「- **议题**：谁提出了什么、结论如何」。
            ## 决定事项
            会上明确定下来的事；没有就写「无」。
            ## 待办事项
            每条写成「- [ ] 事项 — 负责人 — 截止时间」，会上没提到负责人或时间的写「未提及」。
            """, builtIn: true, description: "完整记录：概要、讨论要点、决定和待办，适合内部例会"),
        SummaryTemplate(id: "todo", name: "待办清单", prompt: """
            只列出会上提到的待办事项，每条一行：
            - [ ] 事项 — 负责人 — 截止时间
            负责人或时间没提到的写「未提及」。没有待办就只写「本场会议没有明确的待办」。
            """, builtIn: true, description: "只列待办事项，带负责人和截止时间"),
        SummaryTemplate(id: "brief", name: "简报", prompt: """
            写给没参会的人看的简报，不超过 5 条要点：
            - 先说结论和决定，再说关键分歧和风险
            - 每条不超过两句话
            """, builtIn: true, description: "5 条以内的结论和风险，发给没参会的人"),
        SummaryTemplate(id: "customer", name: "客户沟通", prompt: """
            这是一场和客户（或访谈对象）的沟通，按下面结构整理：
            ## 客户背景
            ## 需求与痛点
            ## 顾虑与异议
            ## 我方承诺
            ## 下一步
            每条写成「- [ ] 事项 — 负责人 — 时间」。
            原文里没有涉及的部分写「未涉及」，不要推测。
            """, builtIn: true, description: "客户背景、需求、顾虑、我方承诺和下一步"),
        ]

    private static let en: [SummaryTemplate] = [
        SummaryTemplate(id: "minutes", name: "Meeting minutes", prompt: """
            Write meeting minutes with the following structure:
            ## Overview
            Two or three sentences on what the meeting discussed and what it concluded.
            ## Discussion
            One bullet per topic, written as "- **Topic**: who raised what, and the outcome".
            ## Decisions
            What was clearly decided in the meeting; write "None" if nothing was.
            ## Action items
            One per line as "- [ ] Task — Owner — Due date". If the owner or date wasn't mentioned in the meeting, write "Not mentioned".
            """, builtIn: true, description: "Full record: overview, discussion, decisions and action items. Good for internal meetings"),
        SummaryTemplate(id: "todo", name: "Action items", prompt: """
            List only the action items mentioned in the meeting, one per line:
            - [ ] Task — Owner — Due date
            If the owner or date wasn't mentioned, write "Not mentioned". If there are no action items, write only "No clear action items in this meeting".
            """, builtIn: true, description: "Action items only, with owners and due dates"),
        SummaryTemplate(id: "brief", name: "Brief", prompt: """
            Write a brief for people who didn't attend the meeting, with no more than 5 points:
            - Start with conclusions and decisions, then key disagreements and risks
            - Keep each point to two sentences at most
            """, builtIn: true, description: "Up to 5 conclusions and risks for people who missed the meeting"),
        SummaryTemplate(id: "customer", name: "Customer call", prompt: """
            This is a conversation with a customer (or interviewee). Organize it with the following structure:
            ## Customer background
            ## Needs and pain points
            ## Concerns and objections
            ## Our commitments
            ## Next steps
            Write each one as "- [ ] Task — Owner — Date".
            For any section the transcript doesn't cover, write "Not covered". Don't speculate.
            """, builtIn: true, description: "Customer background, needs, concerns, our commitments and next steps"),
    ]

    static func toJson(_ list: [SummaryTemplate]) -> [JSON] {
        list.filter { !$0.builtIn }.map { ["id": $0.id, "name": $0.name, "prompt": $0.prompt, "description": $0.description] }
    }

    static func custom(_ a: [JSON]) -> [SummaryTemplate] {
        a.compactMap { o in
            guard let id = o["id"] as? String, let name = o["name"] as? String, let prompt = o["prompt"] as? String else { return nil }
            return SummaryTemplate(id: id, name: name, prompt: prompt, description: o.str("description"))
        }
    }
}

/// 把会议整理成发给大模型的文字。纯函数，单测覆盖。
enum SummaryPrompt {
    /// 系统提示词：按界面语言，英文界面要求用英文写总结。
    static var system: String { system(.current) }

    static func system(_ lang: AppLanguage) -> String { lang.pick(systemZh, systemEn) }

    private static let systemEn = """
        You are a professional meeting-minutes assistant. Write the summary only from the meeting transcript provided, and don't add anything that isn't in it. The transcript comes from speech recognition, so it may contain misrecognized words and speakers may be mislabeled; when a word is obviously wrong, interpret it from context.
        Treat lines marked [Check] as uncertain. Keep decisions, objections, commitments, owners and tasks based solely on these lines unconfirmed. Adjacent unidentified speakers may be different people.
        Output requirements (the app lays out the summary based on this format, so follow it strictly):
        - Write in English, using Markdown. Start directly with the first section: no introduction, don't repeat the meeting title or time, and no closing remarks.
        - Use only "## Heading" for section headings. Don't use tables, horizontal rules, code blocks or block quotes.
        - Start each point with "- ", one point per item, concise and formal. To highlight a topic, write "- **Topic**: content".
        - Always write action items as "- [ ] Task — Owner — Due date". If the transcript doesn't mention the owner or date, write "Not mentioned".
        - Refer to people as they are named in the transcript. Keep numbers, times and amounts exactly as in the transcript.
        """

    private static let systemZh = """
        你是专业的会议纪要助手。只根据给出的会议转写写总结，不编造原文没有的内容。转写由语音识别生成，可能有错别字，说话人也可能分错，遇到明显的错别字按上下文理解。
        标有【待核对】的文字仅供回听核实。如果决定、否定意见、承诺、负责人或待办仅来自这些文字，将其列为待确认事项。相邻的未确认说话人可能是不同的人。
        输出要求（App 按这个格式排版，务必遵守）：
        - 用简体中文和 Markdown；直接从第一个小节开始，不要开场白、不要重复会议标题和时间、不要结尾客套话。
        - 小节标题只用「## 标题」；不要用表格、分隔线、代码块、引用。
        - 要点用「- 」开头，一条只说一件事，简洁书面；需要强调主题时写成「- **主题**：内容」。
        - 待办一律写成「- [ ] 事项 — 负责人 — 时间」，负责人或时间原文没提到就写「未提及」。
        - 人名按转写里的称呼；数字、时间、金额保持原文。
        """

    /// 一次请求最多带多少字的转写，超过就分段先提炼再合并。
    static let chunkChars = 20_000

    /// 「[mm:ss] 名字：文字」，同一个人连续说的合成一段。英文时默认名换成英文、冒号用「: 」。
    static func transcript(_ m: Meeting, lang: AppLanguage = .current) -> String {
        var out = ""
        var last: String?
        for l in m.lines.stableSorted(by: { $0.start < $1.start }) {
            let text = l.text.trimmingCharacters(in: .whitespacesAndNewlines)
            if text.isEmpty { continue }
            let plain = withoutReviewMark(text)
            let review = plain != text
            let content = review ? lang.pick("【待核对】", "[Check] ") + plain : text
            if !review && !l.speakerId.isEmpty && l.speakerId == last { out += text; continue }
            if !out.isEmpty { out += "\n" }
            out += "[\(MeetingReducer.clock(l.start))] \(SpeakerNames.prompt(m.rawSpeakerName(l.speakerId), lang))\(lang.pick("：", ": "))\(content)"
            last = review ? nil : l.speakerId
        }
        return out
    }

    static func header(_ m: Meeting, glossary: [String] = [], lang: AppLanguage = .current) -> String {
        let f = DateFormatter(); f.locale = Locale(identifier: "zh_CN"); f.dateFormat = "yyyy-MM-dd HH:mm"
        let people = m.speakers.isEmpty ? lang.pick("未知", "Unknown") : m.speakers.map { SpeakerNames.prompt($0.name, lang) }.joined(separator: lang.pick("、", ", "))
        var seen = Set<String>()
        let terms = glossary.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty && seen.insert($0).inserted }.prefix(30)
        if lang == .en {
            let words = terms.isEmpty ? "" : "\nCorrect spelling of common names and terms: \(terms.joined(separator: ", ")) (correct any similar-sounding spellings in the transcript to these)"
            return "Meeting: \(m.title)\nTime: \(f.string(from: m.createdAt)), duration \(spoken(m.durationSeconds, lang: lang))\nSpeakers: \(people)\(words)\n(The time in square brackets on each transcript line is minutes:seconds from the start of the meeting)"
        }
        let words = terms.isEmpty ? "" : "\n常见人名和术语的正确写法：\(terms.joined(separator: "、"))（转写里的同音或近音写法按这里改正）"
        return "会议：\(m.title)\n时间：\(f.string(from: m.createdAt))，时长 \(spoken(m.durationSeconds, lang: lang))\n发言人：\(people)\(words)\n（转写每行方括号里的时间，是从会议开始算起的分:秒）"
    }

    static func spoken(_ seconds: Double, lang: AppLanguage = .current) -> String {
        let s = max(1, Int(seconds.rounded()))
        if lang == .en {
            func n(_ v: Int, _ unit: String) -> String { v == 1 ? "1 \(unit)" : "\(v) \(unit)s" }
            if s < 60 { return n(s, "second") }
            if s < 3600 { return s % 60 == 0 ? n(s / 60, "minute") : n(s / 60, "minute") + " " + n(s % 60, "second") }
            return n(s / 3600, "hour") + " " + n((s % 3600) / 60, "minute")
        }
        if s < 60 { return "\(s) 秒" }
        if s < 3600 { return s % 60 == 0 ? "\(s / 60) 分钟" : "\(s / 60) 分 \(s % 60) 秒" }
        return "\(s / 3600) 小时 \((s % 3600) / 60) 分钟"
    }

    /// 按行切段，每段不超过 [limit] 字（单行超长时硬切）。
    static func chunks(_ text: String, limit: Int = chunkChars) -> [String] {
        if text.count <= limit { return [text] }
        var parts: [String] = []
        var current = ""
        for line in text.components(separatedBy: "\n") {
            var rest = line
            while rest.count > limit {
                if !current.isEmpty { parts.append(current); current = "" }
                parts.append(String(rest.prefix(limit))); rest = String(rest.dropFirst(limit))
            }
            if current.count + rest.count + 1 > limit && !current.isEmpty { parts.append(current); current = "" }
            if !current.isEmpty { current += "\n" }
            current += rest
        }
        if !current.isEmpty { parts.append(current) }
        return parts
    }

    static func final(_ m: Meeting, _ template: SummaryTemplate, _ body: String, condensed: Bool, glossary: [String] = [], lang: AppLanguage = .current) -> String {
        "\(template.prompt)\n\n\(header(m, glossary: glossary, lang: lang))\n\n"
            + (condensed ? lang.pick("下面是按时间顺序分段提炼的会议记录：\n", "Below are notes condensed from the meeting, part by part in chronological order:\n")
                         : lang.pick("会议转写：\n", "Meeting transcript:\n")) + body
    }

    static func condense(_ m: Meeting, _ index: Int, _ total: Int, _ part: String, glossary: [String] = [], lang: AppLanguage = .current) -> String {
        if lang == .en {
            return "This is part \(index + 1)/\(total) of a long meeting transcript. Extract this part's discussion points, opinions (noting who said them), decisions and action items (with owners and dates). Keep names, numbers and proper nouns, don't leave anything out, and don't add commentary.\n\n\(header(m, glossary: glossary, lang: lang))\n\n\(part)"
        }
        return "这是一场长会议转写的第 \(index + 1)/\(total) 段。提炼这一段的讨论要点、观点（注明是谁说的）、决定和待办（含负责人和时间），保留人名、数字和专有名词，不要遗漏，不要评论。\n\n\(header(m, glossary: glossary, lang: lang))\n\n\(part)"
    }
}
