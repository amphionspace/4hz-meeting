import Foundation

/// 调用失败的原因，界面按它给出可操作的提示。[needsModel] 为真时界面应该让用户选模型。
struct LlmError: Error { let message: String; var needsModel = false }

/// 不跟随跳转：接口地址填错时明确提示，不把 Key 带到别的地方。
final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}

/// OpenAI 兼容的 /chat/completions，非流式。地址和参数容错规则与 Android 版一致。
enum LlmClient {
    private static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 180
        c.timeoutIntervalForResource = 240
        return URLSession(configuration: c, delegate: NoRedirect(), delegateQueue: nil)
    }()

    static func normalize(_ url: String) -> String {
        var u = url.trimmingCharacters(in: .whitespacesAndNewlines)
        while u.hasSuffix("/") { u.removeLast() }
        for suffix in ["/chat/completions", "/completions", "/models"] where u.hasSuffix(suffix) {
            u.removeLast(suffix.count)
            while u.hasSuffix("/") { u.removeLast() }
        }
        return u
    }

    /// 依次尝试的地址：原样；没写版本号（/v1、/v4、/api/v3…）时再试加 /v1。
    static func candidates(_ url: String) -> [String] {
        let u = normalize(url)
        return u.range(of: "/v\\d+[a-z]*$", options: .regularExpression) != nil ? [u] : [u, u + "/v1"]
    }

    private static func cleanKey(_ key: String) -> String {
        var k = key.trimmingCharacters(in: .whitespaces)
        for p in ["Bearer ", "bearer "] where k.hasPrefix(p) { k.removeFirst(p.count) }
        return k.trimmingCharacters(in: .whitespaces)
    }

    /// 服务商返回的错误原因（各家格式不同），截短。
    static func reason(_ body: String) -> String? {
        guard let j = Json.parse(body) else { return nil }
        var msg: String
        if let e = j.object("error") { msg = e.str("message"); if msg.isEmpty { msg = e.str("code") } }
        else if let e = j["error"] as? String { msg = e }
        else { msg = j.str("message"); if msg.isEmpty { msg = j.str("msg") } }
        msg = msg.replacingOccurrences(of: "\\s*\\(?request[ _-]?id[^)]*\\)?", with: "", options: [.regularExpression, .caseInsensitive])
            .trimmingCharacters(in: .whitespaces)
        return msg.isEmpty ? nil : String(msg.prefix(80))
    }

    private static func mentionsModel(_ t: String) -> Bool { t.range(of: "model", options: .caseInsensitive) != nil || t.contains("模型") }

    private static func send(_ request: URLRequest, _ name: String) async throws -> (Int, String, String?) {
        do {
            let (data, response) = try await session.data(for: request)
            let http = response as? HTTPURLResponse
            return (http?.statusCode ?? 0, String(decoding: data, as: UTF8.self), http?.value(forHTTPHeaderField: "Content-Type"))
        } catch let e as URLError {
            switch e.code {
            case .timedOut: throw LlmError(message: String(localized: "「\(name)」响应超时，稍后再试，或换一个模型"))
            case .cannotFindHost, .dnsLookupFailed: throw LlmError(message: String(localized: "找不到「\(name)」的接口地址，检查域名是否填错、网络是否可用"))
            default: throw LlmError(message: String(localized: "连不上「\(name)」，检查网络和接口地址"))
            }
        }
    }

    private static func chatAt(_ model: LlmModel, _ system: String, _ user: String, maxTokens: Int?, allowEmpty: Bool) async throws -> (String, String) {
        if !model.valid { throw LlmError(message: String(localized: "「\(model.name)」的地址或 Key 不完整，请到设置里补全")) }
        let name = model.name
        var lastHtml = false
        bases: for base in candidates(model.baseUrl) {
            var temperature = true
            var tokens = maxTokens != nil
            for _ in 0..<3 {
                var body: JSON = ["messages": [["role": "system", "content": system], ["role": "user", "content": user]]]
                let m = model.model.trimmingCharacters(in: .whitespaces)
                if !m.isEmpty { body["model"] = m }
                if temperature { body["temperature"] = 0.3 }
                if tokens, let maxTokens { body["max_tokens"] = maxTokens }
                guard let url = URL(string: base + "/chat/completions"), url.scheme == "https" else {
                    throw LlmError(message: String(localized: "「\(name)」的接口地址格式不对，应以 https:// 开头"))
                }
                var request = URLRequest(url: url)
                request.httpMethod = "POST"
                request.setValue("Bearer \(cleanKey(model.key))", forHTTPHeaderField: "Authorization")
                request.setValue("application/json", forHTTPHeaderField: "Content-Type")
                request.httpBody = Data(Json.string(body).utf8)
                let (code, text, type) = try await send(request, name)
                let why = reason(text)
                let html = type?.contains("html") == true || text.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("<")
                switch true {
                case (200...299).contains(code) && !html:
                    guard let j = Json.parse(text), let choice = (j.array("choices")?.first as? JSON)?.object("message") else {
                        throw LlmError(message: String(localized: "「\(name)」返回的内容格式不对，确认它兼容 OpenAI 接口"))
                    }
                    let content = (choice["content"] as? String) ?? ""
                    let cleaned = content.replacingOccurrences(of: "(?s)<think>.*?</think>", with: "", options: .regularExpression)
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                    if cleaned.isEmpty && !allowEmpty { throw LlmError(message: String(localized: "「\(name)」没有返回内容，换一个模型试试")) }
                    return (cleaned, base)
                case code == 404 && why != nil && mentionsModel(why!):
                    throw LlmError(message: String(localized: "「\(name)」没有这个模型：\(why!)"), needsModel: true)
                case code == 404 || code == 405 || html:
                    lastHtml = html; continue bases
                case code == 400 && temperature && why?.localizedCaseInsensitiveContains("temperature") == true:
                    temperature = false
                case code == 400 && tokens && why?.localizedCaseInsensitiveContains("max_tokens") == true:
                    tokens = false
                case (code == 400 || code == 422) && m.isEmpty:
                    throw LlmError(message: why.map { String(localized: "「\(name)」需要选择模型（\($0)）") } ?? String(localized: "「\(name)」需要选择模型"), needsModel: true)
                case (code == 400 || code == 422) && why != nil && mentionsModel(why!)
                    && why!.range(of: "not (found|exist|support)|invalid|does not|不存在|无效|不支持", options: [.regularExpression, .caseInsensitive]) != nil:
                    throw LlmError(message: String(localized: "「\(name)」的模型名不对：\(why!)"), needsModel: true)
                case code == 401 || code == 403:
                    throw LlmError(message: why.map { String(localized: "「\(name)」的 Key 无效或没有权限：\($0)") } ?? String(localized: "「\(name)」的 Key 无效或没有权限"))
                case code == 402: throw LlmError(message: why.map { String(localized: "「\(name)」余额不足：\($0)") } ?? String(localized: "「\(name)」余额不足"))
                case code == 429:
                    throw LlmError(message: why.map { String(localized: "「\(name)」请求太频繁或额度用完了，稍后再试：\($0)") } ?? String(localized: "「\(name)」请求太频繁或额度用完了，稍后再试"))
                case (300...399).contains(code): throw LlmError(message: String(localized: "「\(name)」的接口地址不对（发生了跳转），请对照服务商文档填写接口地址"))
                default: throw LlmError(message: why.map { String(localized: "「\(name)」暂时不可用：\($0)") } ?? String(localized: "「\(name)」暂时不可用，稍后再试"))
                }
            }
            throw LlmError(message: String(localized: "「\(name)」拒绝了请求，换一个模型试试"))
        }
        throw LlmError(message: lastHtml ? String(localized: "「\(name)」的地址返回的是网页，不是接口。可能填成了官网地址，接口地址一般形如 https://api.xxx.com/v1")
                                         : String(localized: "「\(name)」的接口地址不对，请对照服务商文档填写（一般以 /v1 结尾）"))
    }

    static func chat(_ model: LlmModel, system: String, user: String, maxTokens: Int? = nil) async throws -> String {
        try await chatAt(model, system, user, maxTokens: maxTokens, allowEmpty: false).0
    }

    /// 设置页的「测试」：发一句很短的话。推理模型回复为空也算通过。返回实际可用的地址。
    static func test(_ model: LlmModel) async throws -> String {
        let lang = AppLanguage.current
        return try await chatAt(model, lang.pick("你是测试助手。", "You are a test assistant."), lang.pick("只回复两个字：可以", "Reply with one word: OK"), maxTokens: 64, allowEmpty: true).1
    }

    /// 拉取接口提供的模型列表（GET /models）。
    static func listModels(_ model: LlmModel) async throws -> ([String], String) {
        if !model.baseUrl.trimmingCharacters(in: .whitespaces).hasPrefix("https://") || model.key.trimmingCharacters(in: .whitespaces).isEmpty {
            throw LlmError(message: String(localized: "先填好接口地址和 Key"))
        }
        let name = model.name.isEmpty ? String(localized: "这个接口") : model.name
        for base in candidates(model.baseUrl) {
            guard let url = URL(string: base + "/models") else { throw LlmError(message: String(localized: "接口地址格式不对，应以 https:// 开头")) }
            var request = URLRequest(url: url)
            request.setValue("Bearer \(cleanKey(model.key))", forHTTPHeaderField: "Authorization")
            let (code, text, type) = try await send(request, name)
            if code == 404 || code == 405 || type?.contains("html") == true || text.hasPrefix("<") { continue }
            if code == 401 || code == 403 { throw LlmError(message: reason(text).map { String(localized: "Key 无效或没有权限：\($0)") } ?? String(localized: "Key 无效或没有权限")) }
            if !(200...299).contains(code) { throw LlmError(message: reason(text).map { String(localized: "没能拉取模型列表：\($0)") } ?? String(localized: "没能拉取模型列表，请手动填写模型名")) }
            var ids: [String] = []
            if let j = Json.parse(text) {
                for item in j.array("data") ?? j.array("models") ?? [] {
                    if let o = item as? JSON { let id = o.str("id"); ids.append(id.isEmpty ? o.str("name") : id) }
                    else if let s = item as? String { ids.append(s) }
                }
            }
            let clean = Array(Set(ids.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty })).sorted()
            if clean.isEmpty { throw LlmError(message: String(localized: "接口没有返回模型列表，请手动填写模型名")) }
            return (clean, base)
        }
        throw LlmError(message: String(localized: "这个接口不支持拉取模型列表，请手动填写模型名"))
    }
}
