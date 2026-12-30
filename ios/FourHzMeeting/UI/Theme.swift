import SwiftUI

/// 语义色（与 Android 的 Palette 同名同值）：品牌色只用于主操作；琥珀只表示正在录音；绿只表示已注册 / 已保存；红只用于错误和删除。
enum Palette {
    private static func pick(_ light: UInt32, _ dark: UInt32) -> Color {
        Color(UIColor { $0.userInterfaceStyle == .dark ? UIColor(hex: dark) : UIColor(hex: light) })
    }
    // 与 Android 同步：深色模式在主色中混入 55% 白色。
    private static let accent: UIColor = {
        guard let value = Bundle.main.object(forInfoDictionaryKey: "TiroBrandRGB") as? String,
              value.count == 6, let rgb = UInt32(value, radix: 16) else {
            assertionFailure("TIRO_BRAND_RGB 应为六位 RGB")
            return .systemBlue
        }
        return UIColor(hex: rgb)
    }()
    static let brandLight = Color(accent)
    static let brand = Color(UIColor { traits in
        guard traits.userInterfaceStyle == .dark else { return accent }
        var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0
        accent.getRed(&red, green: &green, blue: &blue, alpha: nil)
        return UIColor(red: 0.55 + red * 0.45, green: 0.55 + green * 0.45, blue: 0.55 + blue * 0.45, alpha: 1)
    })
    static let brandSoft = brand.opacity(0.10)
    static let ink = pick(0x24344E, 0xE6EDFB)
    static let muted = pick(0x566781, 0xB3C0D4)
    static let faint = pick(0x8A97AB, 0x7D8AA0)
    static let border = pick(0xDCE3EC, 0x2F3D55)
    static let paper = pick(0xFFFFFF, 0x18233A)
    static let page = pick(0xF4F6F9, 0x111A29)
    static let recording = pick(0xD98A00, 0xF2B24A)
    static let recordingSoft = pick(0xFFF4E0, 0x3A2C14)
    static let recordingInk = pick(0x8A5600, 0xF2B24A)
    static let mark = pick(0xFFEBA6, 0x4D3D10)
    static let markCurrent = pick(0xFFC24A, 0x8C6A12)
    static let ok = pick(0x2E7D4F, 0x7CC99C)
    static let okSoft = pick(0xE7F3EC, 0x1C3A2B)
    static let danger = pick(0xC23B3B, 0xFF9F97)
    static let dangerSoft = pick(0xFDEEEE, 0x3D1F22)
    /// 说话人色：按本场第一次出现的顺序循环使用。
    static let speakers: [Color] = [0x315AA6, 0xB4532A, 0x2E7D6B, 0x8A4FB0, 0xB0306A, 0x5F7A1F, 0x1F7FA8, 0x8C6D1F].map { Color(UIColor(hex: $0)) }
    static func speaker(_ label: Int) -> Color { speakers[((label - 1) % speakers.count + speakers.count) % speakers.count] }
}

extension UIColor {
    convenience init(hex: UInt32) {
        self.init(red: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255, blue: CGFloat(hex & 0xFF) / 255, alpha: 1)
    }
}

/// 常驻的提示条：错误和需要用户处理的事不用一闪而过的 Toast。
struct Banner: View {
    enum Kind { case info, warning, error, ok }
    let kind: Kind
    let text: String
    var action: (LocalizedStringKey, () -> Void)?
    var onClose: (() -> Void)?

    private var colors: (Color, Color, String) {
        switch kind {
        case .info: return (Palette.brandSoft, Palette.brand, "info.circle")
        case .warning: return (Palette.recordingSoft, Palette.recordingInk, "exclamationmark.triangle")
        case .error: return (Palette.dangerSoft, Palette.danger, "exclamationmark.octagon")
        case .ok: return (Palette.okSoft, Palette.ok, "checkmark.circle")
        }
    }

    var body: some View {
        let (bg, fg, icon) = colors
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: icon).foregroundStyle(fg).padding(.top, 2)
            Text(text).font(.subheadline).foregroundStyle(Palette.ink).frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
            if let action { Button(action.0, action: action.1).font(.subheadline.weight(.semibold)).foregroundStyle(fg) }
            if let onClose {
                Button(action: onClose) { Image(systemName: "xmark").font(.footnote.weight(.semibold)).foregroundStyle(Palette.muted) }
                    .accessibilityLabel("关闭提示")
            }
        }
        .padding(12)
        .background(bg, in: RoundedRectangle(cornerRadius: 12))
    }
}

/// 说话人的圆形头像：名字的第一个字。
struct Avatar: View {
    let name: String
    let label: Int?
    var size: CGFloat = 32
    var body: some View {
        let color = label.map(Palette.speaker) ?? Palette.faint
        Text(String(name.first ?? "?"))
            .font(.system(size: size * 0.45, weight: .semibold))
            .foregroundStyle(.white)
            .frame(width: size, height: size)
            .background(color, in: Circle())
            .accessibilityHidden(true)
    }
}

func clockText(_ seconds: Double) -> String { MeetingReducer.clock(seconds) }

func durationLabel(_ seconds: Double) -> String {
    let m = Int((seconds / 60).rounded(.up))
    if m < 60 { return String(localized: "\(max(1, m)) 分钟") }
    return String(localized: "\(m / 60) 小时 \(m % 60) 分钟")
}
