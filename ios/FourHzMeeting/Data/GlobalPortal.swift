import Foundation

struct PortalSession: Codable, Equatable {
    let email: String
    let token: String
}

enum PortalFailure: Error {
    case expired, credentials, registration, conflict, limit, key, save, probe, network

    var message: String {
        switch self {
        case .expired: String(localized: "登录已过期，请重新登录查看余额。")
        case .credentials: String(localized: "请核对邮箱和密码后重试。")
        case .registration: String(localized: "请核对邮箱、验证码和密码，或重新获取验证码。")
        case .conflict: String(localized: "该邮箱已注册，请直接登录。")
        case .limit: String(localized: "请求过于频繁，请稍后重试。")
        case .key: String(localized: "无法自动配置转写服务，请检查账号中的 API Key 或手动填写。")
        case .save: String(localized: "无法在本机安全保存账号，请重试。")
        case .probe: String(localized: "转写连接失败，请检查余额和网络后重试。")
        case .network: String(localized: "暂时无法连接 FourHz，请稍后重试。")
        }
    }
}

enum GlobalPortal {
    static let vouchers = URL(string: "https://fourhz.ai/#/console/recharge")!
    private static let client: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 18
        return URLSession(configuration: config)
    }()

    private static func request(_ path: String, token: String? = nil, body: JSON? = nil) async throws -> JSON {
        var request = URLRequest(url: URL(string: "https://portal.fourhz.ai/api/" + path)!)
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
        case 409: throw PortalFailure.conflict
        case 401 where token != nil: throw PortalFailure.expired
        case 400...499 where path == "auth/login": throw PortalFailure.credentials
        case 400: throw PortalFailure.registration
        default: throw path.hasPrefix("user/api-keys") ? PortalFailure.key : PortalFailure.network
        }
        guard let result = try JSONSerialization.jsonObject(with: data) as? JSON,
              ["success", "0", "200"].contains(result.str("code")) else { throw PortalFailure.network }
        return result.object("data") ?? [:]
    }

    static func sendCode(_ email: String) async throws {
        _ = try await request("auth/send-code", body: ["email": email, "purpose": "register"])
    }

    static func authenticate(email: String, password: String, code: String?) async throws -> PortalSession {
        var body = ["email": email, "password": password]
        body["verification_code"] = code
        let result = try await request(code == nil ? "auth/login" : "auth/register", body: body)
        guard let address = result.object("user")?["email"] as? String, address.lowercased() == email.lowercased(),
              let token = result["token"] as? String, !token.isEmpty else { throw PortalFailure.network }
        return PortalSession(email: address, token: token)
    }

    static func balance(_ session: PortalSession) async throws -> String {
        let data = try await request("user/balance", token: session.token)
        guard data.str("email").lowercased() == session.email.lowercased() else { throw PortalFailure.expired }
        guard !data.str("currency").isEmpty, let amount = Decimal(string: data.str("balance"), locale: Locale(identifier: "en_US_POSIX")) else {
            throw PortalFailure.network
        }
        return data.str("currency") + " " + amount.description
    }

    static func meetingKey(_ session: PortalSession) async throws -> String {
        try await resolveKey { path, body in try await request(path, token: session.token, body: body) }
    }

    static func resolveKey(call: (String, JSON?) async throws -> JSON) async throws -> String {
        let name = "4Hz Meeting"
        let path = "user/api-keys"
        let list = try await call(path, nil)
        guard let keys = list["keys"] as? [JSON] else { throw PortalFailure.key }
        let matches = keys.filter { $0.str("key_name") == name }
        let result: JSON
        if matches.isEmpty && keys.count < list.int("limit") {
            result = try await call(path, ["key_name": name])
        } else if matches.count == 1, let item = matches.first, item.bool("has_secret"), item.int("id") > 0 {
            result = try await call("\(path)/\(item.int("id"))/secret", nil)
        } else {
            throw PortalFailure.key
        }
        guard let key = result["raw_key"] as? String, !key.isEmpty else { throw PortalFailure.key }
        return key
    }
}
