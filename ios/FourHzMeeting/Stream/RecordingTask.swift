import Foundation
import CryptoKit
import AVFoundation

enum ImportStage {
    case preparing, uploading, queued, running, retrying, cancelling, reconciling, saving

    var title: String {
        switch self {
        case .preparing: String(localized: "正在准备录音")
        case .uploading: String(localized: "正在上传录音")
        case .queued: String(localized: "正在排队")
        case .running: String(localized: "云端转写中")
        case .retrying: String(localized: "正在重试连接")
        case .cancelling: String(localized: "正在确认取消结果")
        case .reconciling: String(localized: "正在确认任务结果")
        case .saving: String(localized: "正在保存")
        }
    }
}

enum RecordingFailure: Error { case status(Int), cancelled, pending, invalid }

struct RecordingResult {
    let snapshot: MeetingSnapshot
    let references: [String: String]

    init(_ result: JSON) throws {
        guard let people = result["speakers"] as? [JSON] else { throw RecordingFailure.invalid }
        var merges: [String: String] = [:]
        for merge in result["merges"] as? [JSON] ?? [] {
            let gone = merge["gone"] as? [String] ?? [merge.str("gone")]
            for speaker in gone { merges[speaker] = merge.str("keep") }
        }
        var rows: [Line] = []
        var refs: [String: String] = [:]
        var ids: [String] = []
        for (i, person) in people.enumerated() {
            let original = person.str("speaker_id")
            var id = original
            var seen: Set<String> = []
            while let keep = merges[id] {
                guard seen.insert(id).inserted else { throw RecordingFailure.invalid }
                id = keep
            }
            guard !id.isEmpty, let transcripts = person["transcripts"] as? [JSON] else { throw RecordingFailure.invalid }
            ids.append(id)
            if let audio = person.object("reference_audio")?["data_base64"] as? String, !audio.isEmpty,
               id == original || refs[id] == nil { refs[id] = audio }
            for (j, item) in transcripts.enumerated() {
                guard let text = item["text"] as? String else { throw RecordingFailure.invalid }
                if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { continue }
                guard item.bool("final"), item.bool("enrollment_used") else { throw RecordingFailure.invalid }
                let start = item.double("start"), end = item.double("end")
                guard start.isFinite, end.isFinite, start >= 0, end >= start else { throw RecordingFailure.invalid }
                rows.append(Line(key: "\(i):\(j)", speakerId: id, segment: item.str("segment_id"),
                                 start: start, end: end, text: text, partial: false))
            }
        }
        rows.sort { $0.start < $1.start }
        var seen: Set<String> = []
        let ordered = (rows.compactMap(\.speakerId) + ids).filter { seen.insert($0).inserted }
        let speakers = ordered.enumerated().map {
            Speaker(id: $0.element, label: $0.offset + 1, enrolled: refs[$0.element] != nil, progress: 1, name: nil)
        }
        references = refs
        snapshot = MeetingSnapshot(sessionId: nil, readySeconds: 0, speakers: speakers, lines: rows,
                                   pendingTargets: nil, notices: [], done: true, gatewayClosed: false)
    }
}

// Run on the meeting worker thread. Upload from disk to bound memory on long recordings.
final class RecordingTask: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let endpoint: URL
    private let key: String
    private let wav: URL
    private let stopping: () -> Bool
    private let leavePending: () -> Bool
    private let stage: (ImportStage) -> Void
    private let pause: (TimeInterval) -> Void
    private let fm = FileManager.default
    private var receipt: URL?
    private let limit = 100 * 1024 * 1024

    init(streamURL: String, key: String, wav: URL, stopping: @escaping () -> Bool,
         leavePending: @escaping () -> Bool = { false },
         stage: @escaping (ImportStage) -> Void, pause: @escaping (TimeInterval) -> Void = Thread.sleep(forTimeInterval:)) throws {
        guard var url = URLComponents(string: streamURL), url.scheme == "wss", url.path == StreamEndpoint.path else {
            throw RecordingFailure.invalid
        }
        url.scheme = "https"
        url.path = "/v1/multi-speaker-separation/pre-recorded"
        guard let endpoint = url.url else { throw RecordingFailure.invalid }
        self.endpoint = endpoint
        self.key = key
        self.wav = wav
        self.stopping = stopping
        self.leavePending = leavePending
        self.stage = stage
        self.pause = pause
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    private func pendingFile() throws -> URL {
        var hash = SHA256()
        hash.update(data: Data((endpoint.absoluteString + "\n" + key + "\n").utf8))
        let input = try FileHandle(forReadingFrom: wav)
        defer { try? input.close() }
        while let chunk = try input.read(upToCount: 65536), !chunk.isEmpty { hash.update(data: chunk) }
        let name = "pending-" + hash.finalize().map { String(format: "%02x", $0) }.joined() + ".json"
        let dir = wav.deletingLastPathComponent()
        let folders = try fm.contentsOfDirectory(at: dir.deletingLastPathComponent(), includingPropertiesForKeys: nil)
        return (folders.first { fm.fileExists(atPath: $0.appendingPathComponent(name).path) } ?? dir).appendingPathComponent(name)
    }

    func completed() {
        if let receipt { try? fm.removeItem(at: receipt) }
    }

    private func waitUnlessStopped(_ duration: TimeInterval) {
        var remaining = duration
        while remaining > 0 && !stopping() && !leavePending() {
            let step = min(remaining, 0.1)
            pause(step)
            remaining -= step
        }
    }

    private func request(_ session: URLSession, _ request: URLRequest, file: URL? = nil, expected: Int = 200,
                         cancelDeadline: DispatchTime? = nil) throws -> JSON {
        var request = request
        request.setValue("Bearer " + key, forHTTPHeaderField: "Authorization")
        for attempt in 0...2 {
            let done = DispatchSemaphore(value: 0)
            let reply = Atomic<(Data?, HTTPURLResponse?, Error?)>((nil, nil, nil))
            let handle: @Sendable (Data?, URLResponse?, Error?) -> Void = { data, response, error in
                reply.value = (data, response as? HTTPURLResponse, error)
                done.signal()
            }
            let task: URLSessionTask
            if let file { task = session.uploadTask(with: request, fromFile: file, completionHandler: handle) }
            else { task = session.dataTask(with: request, completionHandler: handle) }
            task.resume()
            while done.wait(timeout: .now() + .milliseconds(100)) == .timedOut {
                if let cancelDeadline {
                    if DispatchTime.now() < cancelDeadline { continue }
                } else if !stopping() && !leavePending() {
                    continue
                }
                task.cancel()
                throw RecordingFailure.pending
            }
            let (data, response, error) = reply.value
            let status = response?.statusCode ?? 0
            if error == nil && (status == expected || (status == 202 && request.url?.lastPathComponent == "cancel")) {
                guard let data, let json = try JSONSerialization.jsonObject(with: data) as? JSON else { throw RecordingFailure.invalid }
                return json
            }
            if cancelDeadline != nil || stopping() || leavePending() { throw RecordingFailure.pending }
            let delay = Double(response?.value(forHTTPHeaderField: "Retry-After") ?? "") ?? Double(1 << attempt)
            guard attempt < 2, delay <= 120, error != nil || status == 429 || status >= 500 else {
                throw error ?? RecordingFailure.status(status)
            }
            stage(.retrying)
            waitUnlessStopped(max(1, delay))
            if stopping() || leavePending() { throw RecordingFailure.pending }
        }
        throw RecordingFailure.invalid
    }

    private func compress(to output: URL) throws {
        let input = try AVAudioFile(forReading: wav)
        let format = input.processingFormat
        let settings: [String: Any] = [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 16000,
                                       AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 48000]
        let writer = try AVAudioFile(forWriting: output, settings: settings)
        guard let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 16384) else { throw RecordingFailure.invalid }
        while input.framePosition < input.length {
            if stopping() { throw RecordingFailure.cancelled }
            try input.read(into: buffer)
            guard buffer.frameLength > 0 else { throw RecordingFailure.invalid }
            try writer.write(from: buffer)
        }
    }

    private func submit(_ session: URLSession, submission: String) throws -> String {
        let dir = fm.temporaryDirectory
        let compressed = dir.appendingPathComponent(submission + ".m4a")
        let body = dir.appendingPathComponent(submission + ".multipart")
        defer {
            try? fm.removeItem(at: body)
            try? fm.removeItem(at: compressed)
        }
        let large = (try wav.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0) > limit
        if large { try compress(to: compressed) }
        let audio = large ? compressed : wav
        guard let size = try audio.resourceValues(forKeys: [.fileSizeKey]).fileSize, (1...limit).contains(size) else {
            throw RecordingFailure.status(413)
        }
        let boundary = "meeting-" + submission
        let name = large ? "audio.m4a" : "audio.wav"
        let type = large ? "audio/mp4" : "audio/wav"
        let header = "--\(boundary)\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"\(name)\"\r\nContent-Type: \(type)\r\n\r\n"
        try Data(header.utf8).write(to: body)
        let output = try FileHandle(forWritingTo: body)
        let input = try FileHandle(forReadingFrom: audio)
        defer { try? input.close(); try? output.close() }
        try output.seekToEnd()
        while let chunk = try input.read(upToCount: 65536), !chunk.isEmpty {
            if stopping() { throw RecordingFailure.cancelled }
            try output.write(contentsOf: chunk)
        }
        try output.write(contentsOf: Data("\r\n--\(boundary)--\r\n".utf8))
        try output.close()
        var post = URLRequest(url: endpoint)
        post.httpMethod = "POST"
        post.setValue("multipart/form-data; boundary=" + boundary, forHTTPHeaderField: "Content-Type")
        post.setValue(submission, forHTTPHeaderField: "Idempotency-Key")
        stage(.uploading)
        return try request(session, post, file: body, expected: 202).str("task_id")
    }

    func run(config: URLSessionConfiguration = .ephemeral) throws -> RecordingResult {
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 90
        config.timeoutIntervalForResource = 900
        let session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let file = try pendingFile()
        receipt = file
        var state: [String: String]
        if fm.fileExists(atPath: file.path) {
            state = try JSONDecoder().decode([String: String].self, from: Data(contentsOf: file))
        } else {
            state = ["submission": UUID().uuidString]
            try JSONEncoder().encode(state).write(to: file, options: .atomic)
        }
        guard let submission = state["submission"], UUID(uuidString: submission) != nil else { throw RecordingFailure.invalid }
        if state["task"] == nil {
            let id: String
            do {
                id = try submit(session, submission: submission)
            } catch RecordingFailure.status(let status) {
                if [400, 401, 403, 413, 415, 422].contains(status) { completed() }
                throw RecordingFailure.status(status)
            }
            guard !id.isEmpty else { throw RecordingFailure.invalid }
            state["task"] = id
            try JSONEncoder().encode(state).write(to: file, options: .atomic)
        }
        guard let id = state["task"], !id.isEmpty, !id.contains("/"), id != ".", id != ".." else { throw RecordingFailure.invalid }
        let url = endpoint.appendingPathComponent(id)
        var checksLeft = 2
        var cancelDeadline: DispatchTime?
        let deadline = Date().addingTimeInterval(4 * 3600)
        while Date() < deadline {
            var query = URLRequest(url: url)
            if stopping() && cancelDeadline == nil {
                stage(.cancelling)
                cancelDeadline = .now() + .seconds(6)
                query = URLRequest(url: url.appendingPathComponent("cancel"))
                query.httpMethod = "POST"
            }
            let reply: JSON
            do {
                reply = try request(session, query, cancelDeadline: cancelDeadline)
            } catch RecordingFailure.pending where cancelDeadline == nil && stopping() {
                continue
            } catch RecordingFailure.status(410) {
                completed()
                throw RecordingFailure.status(410)
            }
            guard reply.str("task_id") == id else { throw RecordingFailure.invalid }
            switch reply.str("status") {
            case "succeeded":
                guard let result = reply.object("result") else { throw RecordingFailure.invalid }
                return try RecordingResult(result)
            case "failed", "interrupted", "cancelled":
                completed()
                throw reply.str("status") == "cancelled" ? RecordingFailure.cancelled : RecordingFailure.status(0)
            case "reconciling": stage(.reconciling)
            case "queued", "submitted", "accepted": stage(cancelDeadline == nil ? .queued : .cancelling)
            default: stage(cancelDeadline == nil ? .running : .cancelling)
            }
            if let cancelDeadline {
                guard checksLeft > 0, DispatchTime.now() + .seconds(1) < cancelDeadline else {
                    throw RecordingFailure.pending
                }
                checksLeft -= 1
                pause(1)
            } else {
                waitUnlessStopped(2)
            }
            if leavePending() { throw RecordingFailure.pending }
        }
        throw URLError(.timedOut)
    }
}
