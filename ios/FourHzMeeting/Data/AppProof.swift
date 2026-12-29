import CryptoKit
import DeviceCheck
import Foundation

/// 注册来源证明：由 Apple 签发，绑定服务端的一次性挑战和注册邮箱，别人拿去也不能用于其他账号。
enum AppProof {
    /// 与服务端 meetingBinding 一致。
    static func binding(challenge: String, email: String) -> Data {
        Data(SHA256.hash(data: Data((challenge + "\n" + email.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()).utf8)))
    }

    /// 设备不支持（如模拟器）或暂时取不到时返回 nil：仍可注册和使用，只是不能领取应用专属优惠。
    static func create(email: String) async throws -> JSON? {
        let service = DCAppAttestService.shared
        guard service.isSupported else { return nil }
        do {
            let key = try await service.generateKey()
            let challenge = try await GlobalPortal.challenge()
            let evidence = try await service.attestKey(key, clientDataHash: binding(challenge: challenge, email: email))
            return ["challenge": challenge, "key_id": key, "evidence": evidence.base64EncodedString()]
        } catch {
            try Task.checkCancellation()
            return nil
        }
    }
}
