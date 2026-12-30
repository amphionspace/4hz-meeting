import Foundation
import os

/// 实时协议的第一帧。known_speakers 打开服务端的说话人指令（会中合并要用）；热词放在 start 里。
func startFrame(key: String, hotwords: [String]) -> JSON {
    var start: JSON = ["type": "start", "api_key": key, "sample_rate": 16000, "latency": "low", "long_session": true,
                       "continue_on_target_error": true, "known_speakers": true]
    if !hotwords.isEmpty { start["hotwords"] = Array(hotwords.prefix(30)) }
    return start
}

/// 连接失败的原因，界面按它给出可操作的中文提示。
enum StreamFailure { case unauthorized, unreachable, closed }

private let log = Logger(subsystem: "ai.fourhz.meeting", category: "stream")

/// 多人会议转写服务（实时分离协议）的 WebSocket 连接，行为与 Android 版 StreamClient 一致。
/// 音频：16 kHz、单声道、s16le，调用方每 100 ms 给一帧。
///
/// [resumable] 为真时用 v2：音频带 seq、按 200 ms 一帧发，服务端确认前留在本机（ResumeLedger）；
/// 网络断了就在续接窗口内退避重连，回到同一场会话，补发没确认的音频，回放的事件按 event_seq 跳过。
/// 服务端不认 v2 时退回旧协议（二进制音频帧，积压超过约 2 秒就不再推，只保存本地录音）。
final class StreamClient: NSObject, URLSessionWebSocketDelegate, @unchecked Sendable {
    private static let v2Frame = 6_400
    private static let maxQueue = 256_000
    private static let resumeWindow: TimeInterval = 290
    private static let retry: [TimeInterval] = [1, 2, 3, 5, 8, 10, 15]

    private let url: URL
    private let key: String
    private let hotwords: [String]
    private let onEvent: (JSON) -> Void
    private let onFailure: (StreamFailure) -> Void
    private let onClosed: () -> Void
    private let onLink: (Bool) -> Void

    private let lock = NSCondition()
    private var session: URLSession!
    private var socket: URLSessionWebSocketTask?
    private var gens: [Int: (gen: Int, resume: Bool)] = [:]
    private var reported = Set<Int>()
    private var gen = 0
    private var commands = false
    private var hotwordFrames = false
    private(set) var ready = false
    /// 转写跟不上了（旧协议积压，或 v2 断线太久、缓存满了）：之后的音频只保存在本机。
    private(set) var stalled = false
    /// 正在重连（v2）。
    private(set) var reconnecting = false
    private var finished = false
    private var outstanding = 0

    private var v2: Bool
    private var triedV2: Bool
    private var ledger = ResumeLedger()
    private var sessionId: String?
    private var token: String? // 只在内存里，不写日志
    private var live = false
    private var lostAt: Date?
    private var dialing = false
    private var attempt = 0
    private var nextDial = Date.distantPast
    private var sent: Int64 = 0
    private var nextSendAt = Date.distantPast
    private var stopping = false
    private var stopSent = false
    private var done = false
    private var chunk = Data()
    private var pump: Thread?

    init(url: String, key: String, hotwords: [String] = [], resumable: Bool,
         onEvent: @escaping (JSON) -> Void, onFailure: @escaping (StreamFailure) -> Void,
         onClosed: @escaping () -> Void, onLink: @escaping (Bool) -> Void = { _ in }) {
        self.url = URL(string: url)!
        self.key = key
        self.hotwords = hotwords
        self.onEvent = onEvent; self.onFailure = onFailure; self.onClosed = onClosed; self.onLink = onLink
        v2 = resumable; triedV2 = resumable
        super.init()
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 10
        config.waitsForConnectivity = false
        session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
    }

    var isReady: Bool { lock.withLock { ready } }
    var isStalled: Bool { lock.withLock { stalled } }
    var isReconnecting: Bool { lock.withLock { reconnecting } }

    func connect() { lock.withLock { open(resume: false) } }

    /// 调用时已持有 lock。
    private func open(resume: Bool) {
        gen += 1
        live = false
        var request = URLRequest(url: url)
        request.timeoutInterval = 10
        let task = session.webSocketTask(with: request)
        task.maximumMessageSize = 16 << 20
        gens[task.taskIdentifier] = (gen, resume)
        socket = task
        task.resume()
        receive(task, gen)
        ping(task, gen)
    }

    private func current(_ mine: Int) -> Bool { mine == gen && !finished }

    private func receive(_ task: URLSessionWebSocketTask, _ mine: Int) {
        task.receive { [weak self] result in
            guard let self else { return }
            if case .success(let message) = result {
                if case .string(let text) = message { self.handle(text, task, mine) }
                self.receive(task, mine)
            }
        }
    }

    /// 每 10 秒一次心跳：URLSession 不会自动发 ping，长时间安静时中间的网络设备可能断开连接。
    private func ping(_ task: URLSessionWebSocketTask, _ mine: Int) {
        DispatchQueue.global().asyncAfter(deadline: .now() + 10) { [weak self] in
            guard let self, self.lock.withLock({ mine == self.gen && !self.finished }) else { return }
            task.sendPing { _ in }
            self.ping(task, mine)
        }
    }

    // MARK: URLSession 回调

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        let frame: JSON? = lock.withLock {
            guard let info = gens[webSocketTask.taskIdentifier], current(info.gen) else { return nil }
            if info.resume {
                return ["type": "resume", "protocol_version": 2, "api_key": key, "session_id": sessionId ?? "",
                        "resume_token": token ?? "", "last_event_seq": ledger.lastEvent]
            }
            var start = startFrame(key: key, hotwords: hotwords)
            if v2 { start["protocol_version"] = 2 }
            return start
        }
        if let frame { webSocketTask.send(.string(Json.string(frame))) { _ in } }
    }

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        lost(webSocketTask, auth: nil, clean: true)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let code = (task.response as? HTTPURLResponse)?.statusCode
        lost(task, auth: code == 401 || code == 403 ? .unauthorized : nil, clean: error == nil)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }

    // MARK: 事件

    private func handle(_ text: String, _ task: URLSessionWebSocketTask, _ mine: Int) {
        let event = Json.parse(text)
        let type = event?.str("type")
        var link: Bool?
        var failed: StreamFailure?
        var apply = true
        lock.lock()
        guard current(mine) else { lock.unlock(); return }
        switch type {
        case "audio_ack":
            ledger.ack(Int64(event!.double("audio_seq", 0)))
            lock.broadcast(); lock.unlock(); return
        case "resumed":
            ledger.ack(Int64(event!.double("audio_ack_seq", 0)))
            sent = ledger.acked; live = true; lostAt = nil; dialing = false; attempt = 0; stopSent = false
            reconnecting = false; link = false
            log.info("resumed at audio \(self.ledger.acked)/\(self.ledger.lastSeq)")
            lock.broadcast()
            apply = false
        default: break
        }
        if link == nil {
            if let event, event.has("event_seq"), !ledger.accept(Int64(event.double("event_seq", 0))) { lock.unlock(); return }
            switch type {
            case "ready":
                let options = event?.object("options")
                commands = options?.bool("known_speakers") == true
                hotwordFrames = options?.bool("hotwords") == true
                if v2 {
                    let t = event!.str("resume_token"), s = event!.str("session_id")
                    token = t.isEmpty ? nil : t; sessionId = s.isEmpty ? nil : s
                    if token == nil || sessionId == nil { v2 = false } else { startPump() }
                }
                live = true
                ready = true
            case "done":
                done = true
            case "error", "cancelled", nil:
                // 服务端不认 v2 的开场：换旧协议重开一次
                if v2 && triedV2 && !ready && gens[task.taskIdentifier]?.resume == false && event?.int("code") == 400 {
                    v2 = false; triedV2 = false
                    reported.insert(task.taskIdentifier)
                    task.cancel(with: .normalClosure, reason: nil)
                    open(resume: false)
                    lock.unlock(); return
                }
                finished = true
                reported.insert(task.taskIdentifier)
                lock.broadcast()
                log.warning("service ended the session: \(type ?? "-") \(event?.int("code") ?? 0)")
                let code = event?.int("code")
                failed = code == 401 || code == 403 ? .unauthorized : (ready ? .closed : .unreachable)
            default: break
            }
        }
        lock.unlock()
        if let failed {
            onFailure(failed)
            task.cancel(with: .normalClosure, reason: nil)
            return
        }
        if let link { onLink(link) }
        if let event, apply { onEvent(event) }
    }

    /// 连接断了：v2 会话还在续接窗口里就重连，否则按原来的方式结束。
    private func lost(_ task: URLSessionTask, auth: StreamFailure?, clean: Bool) {
        var after: (() -> Void)?
        lock.lock()
        guard let info = gens[task.taskIdentifier], current(info.gen), !reported.contains(task.taskIdentifier) else { lock.unlock(); return }
        reported.insert(task.taskIdentifier)
        log.info("connection lost (clean=\(clean), done=\(self.done), v2=\(self.v2), ready=\(self.ready))")
        if auth == nil && v2 && token != nil && !done {
            live = false; dialing = false
            if lostAt == nil { lostAt = Date(); attempt = 0; reconnecting = true; after = { [onLink] in onLink(true) } }
            nextDial = Date().addingTimeInterval(backoff(attempt)); attempt += 1
            lock.broadcast()
        } else {
            finished = true
            lock.broadcast()
            if let auth { after = { [onFailure] in onFailure(auth) } }
            else if clean || done { after = onClosed }
            else { let f: StreamFailure = ready ? .closed : .unreachable; after = { [onFailure] in onFailure(f) } }
        }
        lock.unlock()
        after?()
    }

    // MARK: 发送

    private func sendText(_ text: String) {
        guard let ws = socket else { return }
        let n = text.utf8.count
        outstanding += n
        ws.send(.string(text)) { [weak self] _ in self?.lock.withLock { self?.outstanding -= n; self?.lock.broadcast() } }
    }

    private func sendJson(_ json: JSON) {
        lock.withLock {
            switch json.str("type") {
            case "hotwords": if !hotwordFrames { return }
            case "merge_speakers": if !commands { return }
            default: break
            }
            // v2 断线期间的指令发不出去，服务端也不会收到；不补发
            if v2 && !live { return }
            sendText(Json.string(json))
        }
    }

    func sendHotwords(_ words: [String]) { sendJson(["type": "hotwords", "hotwords": Array(words.prefix(30))]) }

    func merge(from: String, into: String) { sendJson(["type": "merge_speakers", "from_speaker": from, "into_speaker": into]) }

    /// 推一帧音频。旧协议：积压超过约 2 秒就停推。v2：攒成 200 ms 一帧交给发送线程；断线时先留在本机，缓存满了才停。
    func sendAudio(_ pcm: Data) {
        lock.withLock {
            if stalled || finished { return }
            if v2 {
                var at = pcm.startIndex
                while at < pcm.endIndex {
                    let n = min(pcm.endIndex - at, Self.v2Frame - chunk.count)
                    chunk.append(pcm[at..<(at + n)])
                    at += n
                    if chunk.count == Self.v2Frame { queueChunk() }
                }
                return
            }
            guard let ws = socket else { return }
            if outstanding > 64_000 { stalled = true; return }
            let n = pcm.count
            outstanding += n
            ws.send(.data(pcm)) { [weak self] _ in self?.lock.withLock { self?.outstanding -= n } }
        }
    }

    private func queueChunk() {
        if chunk.isEmpty { return }
        if ledger.add(chunk) == nil { stalled = true }
        chunk = Data()
        lock.broadcast()
    }

    /// 音频结束。v2 等服务端确认了全部音频再发 stop（带最后的 seq），断线重连后会再发一次。
    func stop() {
        lock.withLock {
            if !v2 { sendText(Json.string(["type": "stop"])); return }
            queueChunk()
            stopping = true
            lock.broadcast()
        }
    }

    /// 关掉连接。v2 会话还没结束时先发 cancel，让服务端马上释放名额。
    func cancel() {
        let (ws, graceful): (URLSessionWebSocketTask?, Bool) = lock.withLock {
            finished = true
            lock.broadcast()
            return (socket, v2 && live && !done)
        }
        if let ws, graceful {
            ws.send(.string(Json.string(["type": "cancel"]))) { _ in ws.cancel(with: .normalClosure, reason: nil) }
        } else {
            ws?.cancel(with: .normalClosure, reason: nil)
        }
        session.finishTasksAndInvalidate()
    }

    private func startPump() {
        if pump != nil { return }
        let t = Thread { [weak self] in self?.runPump() }
        t.name = "meeting-stream"
        t.qualityOfService = .userInitiated
        pump = t
        t.start()
    }

    /// v2 发送线程：按 seq 顺序发没确认的音频，补发时约 2 倍速；断线时在续接窗口内退避重连；音频都确认了再发 stop。
    private func runPump() {
        lock.lock(); defer { lock.unlock() }
        while !finished {
            let t = Date()
            if let lostAt {
                if t.timeIntervalSince(lostAt) > Self.resumeWindow {
                    finished = true
                    reconnecting = false
                    log.warning("resume window passed")
                    let f = onFailure
                    DispatchQueue.global().async { f(.closed) }
                    return
                }
                if !dialing && t >= nextDial { dialing = true; open(resume: true); continue }
                lock.wait(until: min(max(nextDial, t.addingTimeInterval(0.05)), t.addingTimeInterval(1)))
                continue
            }
            if live, socket != nil {
                let next = ledger.after(sent)
                if next != nil && t < nextSendAt { lock.wait(until: nextSendAt); continue }
                if let next, outstanding < Self.maxQueue {
                    sendText(Json.string(["type": "audio", "seq": next.seq, "pcm16_b64": next.pcm.base64EncodedString()]))
                    sent = next.seq
                    // 还落后两帧以上就是在补发：每 100 ms 发一帧 200 ms 的音频（约 2 倍速）；赶上后来一帧发一帧
                    nextSendAt = ledger.lastSeq - sent > 2 ? Date().addingTimeInterval(0.1) : .distantPast
                    continue
                }
                if next == nil && stopping && !stopSent && ledger.allAcked {
                    sendText(Json.string(["type": "stop", "last_audio_seq": ledger.lastSeq]))
                    stopSent = true
                }
                if next != nil { lock.wait(until: Date().addingTimeInterval(0.1)); continue }
            }
            lock.wait(until: Date().addingTimeInterval(0.5))
        }
    }

    private func backoff(_ attempt: Int) -> TimeInterval {
        let base = Self.retry[min(attempt, Self.retry.count - 1)]
        return base + Double.random(in: 0...(base * 0.3))
    }

    /// 测试连接：连上并收到 ready 就算成功。
    static func probe(url: String, key: String) async -> StreamFailure? {
        await withCheckedContinuation { (cont: CheckedContinuation<StreamFailure?, Never>) in
            let once = OSAllocatedUnfairLock(initialState: false)
            var client: StreamClient?
            func finish(_ r: StreamFailure?) {
                if once.withLock({ let was = $0; $0 = true; return was }) { return }
                client?.cancel()
                cont.resume(returning: r)
            }
            client = StreamClient(url: url, key: key, resumable: false,
                                  onEvent: { e in if e.str("type") == "ready" { finish(nil) } },
                                  onFailure: { finish($0) }, onClosed: { finish(.unreachable) })
            client?.connect()
            DispatchQueue.global().asyncAfter(deadline: .now() + 15) { finish(.unreachable) }
        }
    }
}
