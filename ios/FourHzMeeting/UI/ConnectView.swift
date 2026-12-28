import SwiftUI

/// 连接转写服务：选地区（中国大陆 / 海外）或自建服务，填 API Key，连上并收到 ready 才保存并切换过去。
/// 每个地区的 Key 分开保存，切换不会清掉另一个地区的 Key。与 Android 的连接页一致。
struct ConnectView: View {
    @Environment(Settings.self) private var settings
    @Environment(\.openURL) private var openURL
    let onDone: () -> Void
    @State private var region: Region = .cn
    @State private var url = ""
    @State private var key = ""
    @State private var manual = false
    @State private var testing = false
    @State private var accountTask: Task<Void, Never>?
    @State private var error: String?
    @State private var confirmClear = false

    private var target: String { region == .custom ? url.trimmingCharacters(in: .whitespacesAndNewlines) : settings.urlOf(region) }
    private var saved: Bool { settings.configured(region) && (region != .custom || target == settings.customUrl) }
    private var keyHelp: URL {
        let zh = Bundle.main.preferredLocalizations.first?.hasPrefix("zh") ?? true
        return URL(string: zh ? "https://github.com/amphionspace/4hz-meeting/blob/main/README.zh-CN.md#获取-api-key"
                              : "https://github.com/amphionspace/4hz-meeting#getting-an-api-key")!
    }

    var body: some View {
        Form {
            if settings.hasGlobal && region != .custom {
                Section("服务地区") {
                    Picker("服务地区", selection: Binding(get: { region }, set: { pick($0) })) {
                        Text(Region.cn.name).tag(Region.cn)
                        Text(Region.global.name).tag(Region.global)
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                    .disabled(testing)
                }
            }

            Section {
                HStack(alignment: .firstTextBaseline) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(serviceName)
                        Text(status).font(.footnote).foregroundStyle(saved ? Palette.ok : Palette.muted)
                    }
                    Spacer()
                    Button(region == .custom ? "使用 4Hz 服务" : "使用自建服务") {
                        pick(region == .custom ? (settings.region == .custom ? .cn : settings.region) : .custom)
                    }
                    .buttonStyle(.borderless)
                    .disabled(testing)
                }
                if region == .custom {
                    TextField("wss://", text: $url, axis: .vertical)
                        .font(.footnote.monospaced())
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .keyboardType(.URL)
                        .disabled(testing)
                        .onChange(of: url) { error = nil }
                }
            }

            if region == .global && !manual {
                GlobalAccountView(working: $testing, job: $accountTask, done: onDone) {
                    key = settings.globalManaged ? "" : settings.keyOf(.global)
                    manual = true
                }
            } else {
                if region == .global {
                    Button("使用 FourHz 账号") { manual = false; error = nil }.disabled(testing)
                }
                Section {
                    SecureField("API Key", text: $key)
                        .textContentType(.password)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .disabled(testing)
                        .onChange(of: key) { error = nil }
                } header: {
                    Text("API Key")
                } footer: {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(region == .custom ? String(localized: "使用这个服务签发的 API Key。密钥保存在本机钥匙串里，不会随备份迁移。")
                                               : String(localized: "使用\(region.name)服务签发的 API Key，中国大陆和海外的 Key 不通用。密钥保存在本机钥匙串里，不会随备份迁移。"))
                        if region != .custom {
                            Button("没有 Key？查看获取方式") { openURL(keyHelp) }.font(.footnote)
                        }
                    }
                }

                if let error {
                    Section { Banner(kind: .error, text: error) }.listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
                }

                Section {
                    Button {
                        Task { await connect() }
                    } label: {
                        HStack {
                            Spacer()
                            if testing { ProgressView().padding(.trailing, 6); Text("正在连接…") } else { Text("测试并保存") }
                            Spacer()
                        }
                        .frame(minHeight: 44)
                    }
                    .disabled(testing || key.trimmingCharacters(in: .whitespaces).isEmpty || target.isEmpty)
                    if Region.allCases.contains(where: { settings.configured($0) }) {
                        Button("清除所有地区的 Key", role: .destructive) { confirmClear = true }.disabled(testing)
                    }
                }
            }
        }
        .navigationTitle("连接转写服务")
        .onDisappear { accountTask?.cancel() }
        .navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("清除所有地区的 Key？", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("清除", role: .destructive) { settings.clearConnection(); pick(region) }
        } message: {
            Text("清除后要重新填写 Key 才能转写，会议记录不受影响。")
        }
        .onAppear {
            region = settings.region
            manual = settings.configured(.global) && settings.globalSession == nil
            url = settings.customUrl
            key = settings.apiKey
        }
    }

    private var serviceName: String {
        switch region {
        case .cn: String(localized: "4Hz（中国大陆）")
        case .global: String(localized: "4Hz（海外）")
        case .custom: String(localized: "自建转写服务")
        }
    }

    private var status: String {
        if saved && region == settings.region { return String(localized: "正在使用") }
        if saved { return String(localized: "已保存 Key，测试并保存后切换到这个地区") }
        return String(localized: "未配置")
    }

    private func pick(_ r: Region) {
        region = r
        key = settings.keyOf(r)
        if r == .custom { url = settings.customUrl }
        error = nil
    }

    private func connect() async {
        let k = key.trimmingCharacters(in: .whitespacesAndNewlines), u = target
        if region == .custom && !StreamEndpoint.allowed(u) {
            error = String(localized: "请输入有效的 wss:// 实时转写服务地址")
            return
        }
        testing = true; error = nil
        let failure = await StreamClient.probe(url: u, key: k)
        testing = false
        switch failure {
        case nil:
            guard settings.saveConnection(region: region, url: u, key: k) else {
                error = PortalFailure.save.message
                return
            }
            onDone()
        case .unauthorized?: error = String(localized: "API Key 无效或没有权限，请核对后重试")
        case .unreachable?, .closed?: error = String(localized: "连不上转写服务，请检查网络和服务地址后重试")
        }
    }
}
