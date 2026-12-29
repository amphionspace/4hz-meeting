import Foundation

struct PortalSession: Codable, Equatable {
    let email: String
    let token: String
}

enum PortalFailure: Error {
    case expired, credentials, registration, conflict, limit, key, save, probe, network, password, linked, proof, voices

    var message: String {
        switch self {
        case .expired: String(localized: "登录已过期，请重新登录查看余额。")
        case .credentials: String(localized: "请核对邮箱和密码后重试。")
        case .registration: String(localized: "请核对邮箱、验证码和密码，或重新获取验证码。")
        case .conflict: String(localized: "该邮箱已注册，请直接登录。")
        case .limit: String(localized: "请求过于频繁，请稍后重试。")
        case .key: String(localized: "转写服务配置失败，请检查账号或重试。")
        case .save: String(localized: "无法在本机安全保存账号，请重试。")
        case .probe: String(localized: "转写连接失败，请检查余额和网络后重试。")
        case .network: String(localized: "暂时无法连接 FourHz，请稍后重试。")
        case .password: String(localized: "密码不正确。")
        case .linked: String(localized: "该账号还用于其他 FourHz 服务，请到 FourHz 网站处理或联系客服。")
        case .proof: String(localized: "无法验证当前应用，请从 App Store 安装后重试。")
        case .voices: String(localized: "暂时无法删除声纹，账号未删除，请稍后重试。")
        }
    }
}

struct MeetingSetup {
    let id: Int
    let key: String
    let balance: String
    let state: String
    let name: String
}

enum GlobalPortal {
    private static let client: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 18
        return URLSession(configuration: config)
    }()

    private static func request(_ path: String, token: String? = nil, body: JSON? = nil) async throws -> JSON {
        var request = URLRequest(url: URL(string: "https://portal.\(StreamEndpoint.domain)/api/" + path)!)
        if let token { request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        if let body {
            request.httpMethod = "POST"
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let (data, response) = try await client.data(for: request)
        try Task.checkCancellation()
        guard let http = response as? HTTPURLResponse else { throw PortalFailure.network }
        switch http.statusCode {
        case 200...299: break
        case 429: throw PortalFailure.limit
        case 409 where path == "auth/register": throw PortalFailure.conflict
        case 409 where path == "meeting/bootstrap": throw PortalFailure.key
        case 403 where path == "meeting/delete": throw PortalFailure.password
        case 409 where path == "meeting/delete": throw PortalFailure.linked
        case 403 where path == "auth/register": throw PortalFailure.proof
        case 401 where token != nil: throw PortalFailure.expired
        case 400...499 where path == "auth/login": throw PortalFailure.credentials
        case 400 where path.hasPrefix("auth/"): throw PortalFailure.registration
        default: throw PortalFailure.network
        }
        guard let result = try JSONSerialization.jsonObject(with: data) as? JSON,
              ["success", "0", "200"].contains(result.str("code")) else { throw PortalFailure.network }
        return result.object("data") ?? [:]
    }

    static func sendCode(_ email: String) async throws {
        _ = try await request("auth/send-code", body: ["email": email, "purpose": "register"])
    }

    static func challenge() async throws -> String {
        let value = try await request("meeting/challenge", body: [:]).str("challenge")
        guard !value.isEmpty else { throw PortalFailure.network }
        return value
    }

    /// 删除账号：先核对密码，再删这个账号下的声纹，最后删账号。中途失败可以重试。
    static func deleteAccount(_ session: PortalSession, password: String, voices: Voiceprints?) async throws {
        let fresh: PortalSession
        do { fresh = try await authenticate(email: session.email, password: password, code: nil) }
        catch PortalFailure.credentials { throw PortalFailure.password }
        if let voices {
            do { for voice in try await voices.list() { try await voices.delete(voice.id) } }
            catch { throw PortalFailure.voices }
        }
        _ = try await request("meeting/delete", token: fresh.token, body: ["password": password])
    }

    static func authenticate(email: String, password: String, code: String?, proof: JSON? = nil) async throws -> PortalSession {
        var body: JSON = ["email": email, "password": password]
        if let code {
            body["verification_code"] = code
            var meeting: JSON = ["channel": "4hz-meeting", "platform": "ios", "store": "app-store",
                                 "version": Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"]
            if let proof { meeting["proof"] = proof }
            body["meeting"] = meeting
        }
        let result = try await request(code == nil ? "auth/login" : "auth/register", body: body)
        guard let address = result.object("user")?["email"] as? String, address.lowercased() == email.lowercased(),
              let token = result["token"] as? String, !token.isEmpty else { throw PortalFailure.network }
        return PortalSession(email: address, token: token)
    }

    static func bootstrap(_ session: PortalSession) async throws -> MeetingSetup {
        let data = try await request("meeting/bootstrap", token: session.token, body: [:])
        return try parseSetup(data, session: session)
    }

    static func parseSetup(_ data: JSON, session: PortalSession) throws -> MeetingSetup {
        guard data.str("email").lowercased() == session.email.lowercased() else { throw PortalFailure.expired }
        guard let key = data["raw_key"] as? String, !key.isEmpty, data.int("key_id") > 0 else { throw PortalFailure.key }
        guard let offer = data.object("offer"), !data.str("currency").isEmpty,
              let amount = Decimal(string: data.str("balance"), locale: Locale(identifier: "en_US_POSIX")) else {
            throw PortalFailure.network
        }
        return MeetingSetup(id: data.int("key_id"), key: key, balance: data.str("currency") + " " + amount.description,
                            state: offer.str("state"), name: offer.str("name"))
    }

    static func claimURL(_ session: PortalSession, keyID: Int) async throws -> URL {
        let data = try await request("meeting/ticket", token: session.token, body: ["key_id": keyID])
        let ticket = data.str("ticket")
        guard ticket.range(of: "^[A-F0-9]{64}$", options: .regularExpression) != nil,
              let url = URL(string: "https://\(StreamEndpoint.domain)/meeting-offer.html#\(ticket)") else { throw PortalFailure.network }
        return url
    }
}
