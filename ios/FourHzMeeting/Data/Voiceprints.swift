import Foundation

struct Voiceprint: Identifiable, Equatable, Hashable { let id: String; var name: String; var usable = true }

/// 声纹库（开放平台 speaker-enrollments 接口）。按服务和 Key 区分；Key 直接放在 Authorization 头里（不加 Bearer）。
struct Voiceprints {
    static let max = 8
    private static let list = "speaker-enrollments"
    private static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 20
        c.timeoutIntervalForResource = 30
        return URLSession(configuration: c, delegate: NoRedirect(), delegateQueue: nil)
    }()

    private let key: String
    private let root: String

    init?(settings: Settings) {
        guard let root = StreamEndpoint.voiceRoot(settings.streamUrl) else { return nil }
        self.root = root
        self.key = settings.apiKey
    }

    static func matched(_ result: JSON, _ candidates: [String: String]) -> String? {
        guard result.str("status") == "matched" else { return nil }
        return candidates[result.str("enrollment_id")]
    }

    private func request(_ path: String, method: String = "GET", body: Data? = nil, contentType: String? = nil) async throws -> JSON {
        if key.trimmingCharacters(in: .whitespaces).isEmpty { throw VoiceError(String(localized: "请先连接转写服务")) }
        guard let url = URL(string: root + path) else { throw VoiceError(String(localized: "声纹服务暂时不可用，请稍后重试")) }
        var r = URLRequest(url: url)
        r.httpMethod = method
        r.setValue(key, forHTTPHeaderField: "Authorization")
        if let contentType { r.setValue(contentType, forHTTPHeaderField: "Content-Type") }
        r.httpBody = body
        let data: Data, response: URLResponse
        do { (data, response) = try await Self.session.data(for: r) } catch { throw VoiceError(String(localized: "连不上声纹服务，请检查网络后重试")) }
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            switch code {
            case 401, 403: throw VoiceError(String(localized: "请检查转写密钥和声纹服务权限"))
            case 404: throw VoiceError(String(localized: "找不到这条声纹，请刷新声纹库"))
            case 400, 422: throw VoiceError(String(localized: "样本或候选声纹无效，请使用清晰的单人录音并刷新声纹库"))
            case 429: throw VoiceError(String(localized: "请求过于频繁，请稍后重试"))
            default: throw VoiceError(String(localized: "声纹服务暂时不可用，请稍后重试"))
            }
        }
        if method == "DELETE" || method == "PATCH" { return [:] }
        guard let j = (try? JSONSerialization.jsonObject(with: data)) as? JSON else { throw VoiceError(String(localized: "声纹服务暂时不可用，请稍后重试")) }
        return j
    }

    func list() async throws -> [Voiceprint] {
        var voices: [Voiceprint] = []
        while true {
            let page = try await request("\(Self.list)?limit=100&offset=\(voices.count)")
            let items = (page.array("enrollments") ?? []).compactMap { $0 as? JSON }
            for e in items {
                let id = e.str("enrollment_id")
                let usable = e.int("member_count") == 3 && e.bool("speaker_identity_available", true)
                let name = e.str("name").trimmingCharacters(in: .whitespaces)
                voices.append(Voiceprint(id: id, name: name.isEmpty ? String(localized: "未命名 · \(String(id.suffix(6)))") : name, usable: usable))
            }
            if items.isEmpty || voices.count >= page.int("total") { break }
        }
        var seen = Set<String>()
        return voices.filter { seen.insert($0.id).inserted }
    }

    private struct Form {
        let boundary = "fourhz-\(UUID().uuidString)"
        var body = Data()
        mutating func field(_ name: String, _ value: String) {
            body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n".utf8))
        }
        mutating func file(_ name: String, _ filename: String, _ data: Data) {
            body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"; filename=\"\(filename)\"\r\nContent-Type: audio/wav\r\n\r\n".utf8))
            body.append(data); body.append(Data("\r\n".utf8))
        }
        func finished() -> Data { body + Data("--\(boundary)--\r\n".utf8) }
        var type: String { "multipart/form-data; boundary=\(boundary)" }
    }

    func register(name: String, clips: [Data]) async throws -> Voiceprint {
        precondition(clips.count == 3)
        var form = Form()
        for (i, wav) in clips.enumerated() { form.file("audio", "clip-\(i).wav", wav) }
        form.field("name", name)
        form.field("scope", "api_key")
        let result = try await request(Self.list, method: "POST", body: form.finished(), contentType: form.type)
        let id = result.str("enrollment_id")
        if !result.bool("speaker_identity_available") || result.str("status") != "ready" {
            do { try await delete(id) } catch { throw VoiceError(String(localized: "样本未通过一致性校验，请刷新声纹库并删除刚才的记录")) }
            throw VoiceError(String(localized: "三段语音未通过校验，请确保是同一人清晰、不同的发言"))
        }
        return Voiceprint(id: id, name: name)
    }

    func rename(_ voice: Voiceprint) async throws {
        _ = try await request("\(Self.list)/\(voice.id)", method: "PATCH", body: Data(Json.string(["name": voice.name]).utf8), contentType: "application/json")
    }

    func delete(_ id: String) async throws { _ = try await request("\(Self.list)/\(id)", method: "DELETE") }

    func identify(_ wav: Data, candidates: [String: String]) async throws -> String? {
        precondition((1...Self.max).contains(candidates.count))
        var form = Form()
        form.file("audio", "voice.wav", wav)
        form.field("candidate_enrollment_ids", Json.string(Array(candidates.keys)))
        return Self.matched(try await request("speaker-identify", method: "POST", body: form.finished(), contentType: form.type), candidates)
    }
}

extension Settings {
    /// 把一条声纹加进识别名单（名单满 8 人时不加）。返回是否在名单里。
    @discardableResult func enlist(_ voice: Voiceprint) -> Bool {
        if voiceSelection[voice.id] != nil { voiceSelection[voice.id] = voice.name; return true }
        if voiceSelection.count >= Voiceprints.max { return false }
        voiceSelection[voice.id] = voice.name
        return true
    }
}
