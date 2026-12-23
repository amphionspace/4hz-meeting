import SwiftUI

/// 连接转写服务：填 API Key（默认地址是正式服务），连上并收到 ready 才保存。
struct ConnectView: View {
    @Environment(Settings.self) private var settings
    let onDone: () -> Void
    @State private var url = ""
    @State private var key = ""
    @State private var testing = false
    @State private var error: String?
    @State private var showAddress = false

    private var urlValid: Bool { StreamEndpoint.allowed(url.trimmingCharacters(in: .whitespaces)) }

    var body: some View {
        Form {
            Section {
                SecureField("API Key", text: $key)
                    .textContentType(.password)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .disabled(testing)
            } header: {
                Text("API Key")
            } footer: {
                Text("使用当前服务签发的 API Key。连接成功后，密钥保存在本机钥匙串里，不会随备份迁移。")
            }

            Section {
                DisclosureGroup("服务地址", isExpanded: $showAddress) {
                    TextField("wss://", text: $url, axis: .vertical)
                        .font(.footnote.monospaced())
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .keyboardType(.URL)
                        .disabled(testing)
                    if !urlValid {
                        Text("请使用默认地址，或输入有效的 wss:// 实时转写服务地址").font(.footnote).foregroundStyle(Palette.danger)
                    }
                    if url != StreamEndpoint.buildDefault {
                        Button("恢复默认地址") { url = StreamEndpoint.buildDefault }.disabled(testing)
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
                        if testing { ProgressView().padding(.trailing, 6); Text("正在连接…") } else { Text("连接") }
                        Spacer()
                    }
                    .frame(minHeight: 44)
                }
                .disabled(testing || key.trimmingCharacters(in: .whitespaces).isEmpty || !urlValid)
                if settings.configured {
                    Button("断开并清除 Key", role: .destructive) { settings.clearConnection(); key = "" }.disabled(testing)
                }
            }
        }
        .navigationTitle("连接转写服务")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            url = settings.streamUrl
            key = settings.apiKey
        }
    }

    private func connect() async {
        testing = true; error = nil
        let u = url.trimmingCharacters(in: .whitespacesAndNewlines), k = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let failure = await StreamClient.probe(url: u, key: k)
        testing = false
        switch failure {
        case nil:
            settings.saveConnection(url: u, key: k)
            onDone()
        case .unauthorized?: error = "API Key 无效或没有权限，请核对后重试"
        case .unreachable?, .closed?: error = "连不上转写服务，请检查网络和服务地址后重试"
        }
    }
}
