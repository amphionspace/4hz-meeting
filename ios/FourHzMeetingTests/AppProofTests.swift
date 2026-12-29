import XCTest
@testable import FourHzMeeting

final class AppProofTests: XCTestCase {
    /// 与服务端、Android 使用同一个期望值，三端格式不一致时注册来源会验证失败。
    func testBindingMatchesServer() {
        let value = AppProof.binding(challenge: String(repeating: "A", count: 64), email: " User@example.com ")
        let text = value.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        XCTAssertEqual(text, "ICEf2ao9hdL8YSd_7EFwqg2lFevLBGuLcUlRM68C3OA")
    }
}
