import AVFoundation
import SwiftUI
import UniformTypeIdentifiers

/// 从列表、搜索打开的页面。
enum Route: Hashable {
    /// [line]/[query]：从搜索打开，定位到这句并只播这一句。
    case detail(id: String, line: Int? = nil, query: String? = nil, summary: Bool = false)
    case search
    case settings
    case connect
}

/// 页面：欢迎 → 连接服务 → 会议列表；设置、会议详情从列表进入，会议进行中盖在最上面。
struct RootView: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    @State var path: [Route] = []
    @State private var checkedAccount = false
    @State private var importing = false
    @State private var pendingImport: PendingImport?
    @State private var ask: Ask?

    enum Ask: Identifiable { case micDenied, needConnect; var id: Self { self } }

    var body: some View {
        let live = app.controller.state
        Group {
            if !settings.privacyAccepted {
                WelcomeView { settings.privacyAccepted = true }
            } else {
                NavigationStack(path: $path) {
                    HomeView(onStart: startMeeting, onImport: startImport, open: { path.append($0) })
                        .navigationDestination(for: Route.self) { route in
                            switch route {
                            case let .detail(id, line, query, summary):
                                DetailView(id: id, focusLine: line, query: query, summaryTab: summary,
                                           onRetranscribe: { m in pendingImport = PendingImport(url: app.store.audio(m.id), title: m.title, retranscribe: true) },
                                           openSettings: { path.append(.settings) })
                                    .id(id)
                            case .search: SearchView(open: { path.append($0) })
                            case .settings: SettingsView(openConnect: { path.append(.connect) })
                            case .connect: ConnectView(onDone: { path.removeLast() })
                            }
                        }
                }
                .onAppear {
                    // 冷启动时恢复未完成的注册或连接。主动返回首页后允许先录音。
                    guard !checkedAccount else { return }
                    checkedAccount = true
                    if path.isEmpty && (!settings.configured || settings.globalSession == nil) {
                        path = [.connect]
                    }
                }
                .onOpenURL { url in
                    guard url.absoluteString == "fourhzmeeting://offer", live.phase == .idle,
                          settings.globalSession != nil, path.last != .connect else { return }
                    path.append(.connect)
                }
                #if DEBUG
                .onAppear(perform: debugRoute)
                #endif
            }
        }
        .fullScreenCover(isPresented: .constant(live.phase != .idle)) {
            if live.imported { ImportProgressView() } else { LiveView() }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.audio, .mpeg4Audio, .mp3, .wav, .aiff, .movie]) { result in
            guard case .success(let url) = result else { return }
            // 文件在别的 App 的沙盒里：先复制到自己这里再读
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            let copy = FileManager.default.temporaryDirectory.appendingPathComponent("import-\(UUID().uuidString).\(url.pathExtension)")
            do {
                try FileManager.default.copyItem(at: url, to: copy)
                pendingImport = PendingImport(url: copy, title: url.deletingPathExtension().lastPathComponent, retranscribe: false)
            } catch {
                app.controller.report(String(localized: "这个文件读不出来，换一个试试"))
            }
        }
        .sheet(item: $pendingImport) { p in ImportSheet(pending: p, onOpenSettings: { pendingImport = nil; path.append(.settings) }) }
        .alert(item: $ask) { a in
            switch a {
            case .micDenied:
                return Alert(title: Text("需要麦克风权限"), message: Text("开会录音要用麦克风。请在系统设置里允许「Tiro」使用麦克风后再试。"),
                             primaryButton: .default(Text("去系统设置")) { UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!) },
                             secondaryButton: .cancel(Text("取消")))
            case .needConnect:
                return Alert(title: Text("先连接转写服务"), message: Text("登录后即可转写。也可以先录音，稍后在会议详情里转写。"),
                             primaryButton: .default(Text(settings.globalSession == nil ? "注册或登录" : "去连接")) { path.append(.connect) },
                             secondaryButton: .default(Text("只录音")) { beginMic() })
            }
        }
        .onChange(of: live.savedId) { _, id in
            guard let id else { return }
            path = [.detail(id: id, summary: app.runningSummary(id))]
            app.controller.consumeSaved()
        }
        .onChange(of: live.phase) { _, phase in
            // 录音时屏幕常亮（设置里可关）
            UIApplication.shared.isIdleTimerDisabled = phase != .idle && (settings.keepScreenOn || live.imported)
        }
    }

    private func startMeeting() {
        if !settings.configured { ask = .needConnect; return }
        beginMic()
    }

    private func beginMic() {
        switch AVAudioApplication.shared.recordPermission {
        case .granted: launchMic()
        case .denied: ask = .micDenied
        default:
            AVAudioApplication.requestRecordPermission { granted in
                DispatchQueue.main.async { if granted { launchMic() } else { ask = .micDenied } }
            }
        }
    }

    private func launchMic() {
        app.controller.start(imported: false, title: "", summaryPlan: settings.summaryAuto ? app.autoPlan?.0.name : nil) { try MicSource() }
    }

    private func startImport() {
        if !settings.configured { path.append(.connect); return }
        importing = true
    }
}

struct PendingImport: Identifiable {
    let url: URL
    let title: String
    let retranscribe: Bool
    var id: URL { url }
}

/// 第一次打开：说明录音和隐私。
struct WelcomeView: View {
    let onContinue: () -> Void
    private let lines = [
        String(localized: "录音会发到 4Hz 转写服务，生成按人分开的文字。服务可能会保留录音和转写结果，用于提供和维护服务。"),
        String(localized: "录音和文字只保存在这台手机上，可以随时删除。"),
        String(localized: "打开会议总结后，会议文字和热词会发给你选的大模型。"),
        String(localized: "注册声纹前请先取得本人同意。"),
    ]

    @State private var privacy = false

    var body: some View {
        VStack(spacing: 8) {
            GeometryReader { space in
                ScrollView {
                    VStack(spacing: 0) {
                        Image("WelcomeLogo").renderingMode(.original).resizable().frame(width: 160, height: 54)
                            .accessibilityHidden(true)
                        Text("欢迎使用 Tiro").font(.system(size: 26, weight: .semibold))
                            .padding(.top, 44)
                        Text("按人记录发言，随时查找和回听原话。")
                            .font(.subheadline).foregroundStyle(.secondary).lineSpacing(3)
                            .frame(maxWidth: 310).padding(.top, 12)
                    }
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity, minHeight: space.size.height)
                }
                .scrollBounceBehavior(.basedOnSize)
            }
            Button("录音与隐私") { privacy = true }
                .font(.subheadline).foregroundStyle(.secondary).frame(minHeight: 44)
            Button(action: onContinue) {
                Text("注册或登录").font(.headline).frame(maxWidth: .infinity, minHeight: 56)
                    .foregroundStyle(.white).background(Palette.brandLight, in: Capsule())
            }
        }
        .frame(maxWidth: 440)
        .padding(.horizontal, 28).padding(.bottom, 16)
        .environment(\.colorScheme, .light)
        .background(Color.white.ignoresSafeArea())
        .sheet(isPresented: $privacy) {
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        ForEach(lines, id: \.self) { Text(verbatim: $0) }
                    }.padding(24)
                }
                .navigationTitle("录音与隐私")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("完成") { privacy = false } }
            }
            .presentationDetents([.medium, .large])
        }
    }
}

#if DEBUG
extension RootView {
    /// 仅调试包：用启动参数 `-route settings|search|connect|detail` 直接打开某页，便于模拟器截图；
    /// `-importFile 文件名` 打开 App 文稿目录里这个录音的导入页（模拟器上点不了系统文件选择器时用）。
    func debugRoute() {
        if let name = UserDefaults.standard.string(forKey: "importFile"), pendingImport == nil {
            let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent(name)
            // 导入会挪走文件，这里先拷一份，原文件留着下次再用
            let copy = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + "-" + name)
            if (try? FileManager.default.copyItem(at: url, to: copy)) != nil {
                pendingImport = PendingImport(url: copy, title: url.deletingPathExtension().lastPathComponent, retranscribe: false)
                return
            }
        }
        guard path.isEmpty, let r = UserDefaults.standard.string(forKey: "route") else { return }
        switch r {
        case "settings": path = [.settings]
        case "search": path = [.search]
        case "connect": path = [.connect]
        case "detail": if let m = app.store.list().first { path = [.detail(id: m.id)] }
        default: break
        }
    }
}
#endif
