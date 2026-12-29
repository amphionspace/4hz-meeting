import XCTest
@testable import FourHzMeeting

private final class RecordingStub: URLProtocol {
    static let history = Atomic<[URLRequest]>([])
    static let replies = Atomic<[String]>([])

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        Self.history.value.append(request)
        guard !Self.replies.value.isEmpty else {
            client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
            return
        }
        let status = Self.replies.value.removeFirst()
        let code = ["accepted", "cancel_requested"].contains(status) ? 202 : 200
        let response = HTTPURLResponse(url: request.url!, statusCode: code, httpVersion: nil, headerFields: nil)!
        let body = #"{"task_id":"job1","status":"\#(status)","result":{"speakers":[]}}"#
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

final class RecordingTaskTests: XCTestCase {
    private let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    private let endpoint = "https://solution.\(StreamEndpoint.domain)/v1/multi-speaker-separation/pre-recorded"

    override func setUpWithError() throws {
        RecordingStub.history.value = []
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try FileManager.default.removeItem(at: directory)
    }

    private func run(_ replies: [String], cancel: Bool = false, leavePending: Bool = false) throws -> RecordingResult {
        let dir = directory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let wav = dir.appendingPathComponent("audio.wav")
        try Data("wave-fixture".utf8).write(to: wav)
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [RecordingStub.self]
        RecordingStub.replies.value = replies
        let task = try RecordingTask(streamURL: StreamEndpoint.global, key: "sample", wav: wav,
                                     stopping: { cancel && !RecordingStub.history.value.isEmpty }, leavePending: { leavePending }, stage: { _ in }, pause: { _ in })
        let result = try task.run(config: config)
        task.completed()
        return result
    }

    func testResumesPendingUploadAndDoesNotResubmitAcceptedJob() throws {
        XCTAssertThrowsError(try run([]))
        XCTAssertThrowsError(try run(["accepted"]))
        let result = try run(["queued", "reconciling", "unknown", "succeeded"])
        XCTAssertTrue(result.snapshot.done)
        let requests = RecordingStub.history.value
        let posts = requests.filter { $0.httpMethod == "POST" }
        XCTAssertEqual(posts.count, 4)
        XCTAssertTrue(posts.allSatisfy { $0.url?.absoluteString == endpoint })
        XCTAssertTrue(posts.allSatisfy { $0.value(forHTTPHeaderField: "Content-Type")?.hasPrefix("multipart/form-data") == true })
        XCTAssertEqual(Set(posts.compactMap { $0.value(forHTTPHeaderField: "Idempotency-Key") }).count, 1)
        XCTAssertTrue(requests.suffix(4).allSatisfy { $0.httpMethod == "GET" && $0.url?.absoluteString == endpoint + "/job1" })
        XCTAssertTrue(requests.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer sample" })
    }

    func testCancellationWaitsForTerminalStatus() throws {
        XCTAssertThrowsError(try run(["accepted", "cancel_requested", "running", "cancelled"], cancel: true)) {
            guard case RecordingFailure.cancelled = $0 else { return XCTFail("Expected cancellation") }
        }
        XCTAssertEqual(RecordingStub.history.value.dropFirst().first?.url?.absoluteString, endpoint + "/job1/cancel")
        XCTAssertEqual(RecordingStub.history.value.last?.httpMethod, "GET")
    }

    func testLeavingReconciliationResumesWithoutResubmission() throws {
        XCTAssertThrowsError(try run(["accepted", "reconciling"], leavePending: true)) {
            guard case RecordingFailure.pending = $0 else { return XCTFail("Expected a pending task") }
        }
        let result = try run(["succeeded"])
        XCTAssertTrue(result.snapshot.done)
        XCTAssertEqual(RecordingStub.history.value.compactMap { $0.httpMethod }, ["POST", "GET", "GET"])
    }

    func testCancellationPendingResumesByQueryOnly() throws {
        XCTAssertThrowsError(try run(["accepted", "cancel_requested", "reconciling", "reconciling"], cancel: true)) {
            guard case RecordingFailure.pending = $0 else { return XCTFail("Cancellation has not been confirmed") }
        }
        XCTAssertTrue(try run(["succeeded"]).snapshot.done)
        XCTAssertEqual(RecordingStub.history.value.compactMap { $0.httpMethod }, ["POST", "POST", "GET", "GET", "GET"])
    }

    func testCancellationCanLoseRace() throws {
        XCTAssertTrue(try run(["accepted", "succeeded"], cancel: true).snapshot.done)
    }

    func testFailedAndInterruptedAreNotEmptySuccess() {
        XCTAssertThrowsError(try run(["accepted", "failed"]))
        XCTAssertThrowsError(try run(["accepted", "interrupted"]))
    }

    func testOverlappingSpeakersAndMerges() throws {
        let input = """
        {"merges":[{"gone":["old"],"keep":"A"}],"speakers":[
          {"speaker_id":"B","transcripts":[{"segment_id":"1","text":"b","start":2,"end":4,"final":true,"enrollment_used":true}]},
          {"speaker_id":"old","transcripts":[{"segment_id":"1","text":"a","start":1,"end":3,"final":true,"enrollment_used":true}]},
          {"speaker_id":"A","reference_audio":{"data_base64":"sample"},"transcripts":[]}]}
        """
        let result = try RecordingResult(XCTUnwrap(Json.parse(input)))
        XCTAssertEqual(result.snapshot.speakers.map(\.id), ["A", "B"])
        XCTAssertEqual(result.snapshot.lines.map(\.text), ["a", "b"])
        XCTAssertEqual(result.references["A"], "sample")
    }
}
