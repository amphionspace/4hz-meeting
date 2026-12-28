import SwiftUI

struct GlobalAccountView: View {
    @Environment(Settings.self) private var settings
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var phase
    @Binding var working: Bool
    @Binding var job: Task<Void, Never>?
    let done: () -> Void
    let manual: () -> Void
    @State private var session: PortalSession?
    @State private var register = true
    @State private var email = ""
    @State private var password = ""
    @State private var code = ""
    @State private var sent = false
    @State private var error: String?
    @State private var balance: String?
    @State private var connected = false
    @State private var initialized = false

    private var address: String { email.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var valid: Bool { address.range(of: #"^[^@\s]+@[^@\s]+\.[^@\s]+$"#, options: .regularExpression) != nil }

    var body: some View {
        Group {
            if let session { account(session) } else { credentials }
            if working { ProgressView().frame(maxWidth: .infinity) }
            if let error { Banner(kind: .error, text: error) }
            Button("使用已有 API Key", action: manual)
        }
        .disabled(working)
        .onAppear {
            guard !initialized else { return }
            initialized = true
            session = settings.globalSession
            connected = settings.globalManaged && settings.region == .global && settings.configured
            refresh()
        }
        .onChange(of: phase) { if phase == .active { refresh() } }
    }

    @ViewBuilder private var credentials: some View {
        Section {
            Picker(selection: $register) {
                Text("注册").tag(true)
                Text("登录").tag(false)
            } label: { Text(verbatim: "FourHz") }
                .pickerStyle(.segmented)
                .onChange(of: register) { password = ""; code = ""; sent = false; error = nil }
            TextField("邮箱", text: $email)
                .keyboardType(.emailAddress).textContentType(.emailAddress)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .onChange(of: email) { sent = false; code = ""; error = nil }
            if register {
                HStack {
                    TextField("邮箱验证码", text: $code).textContentType(.oneTimeCode).keyboardType(.numberPad)
                    Button("发送验证码") {
                        run {
                            sent = false
                            try await GlobalPortal.sendCode(address)
                            sent = true
                        }
                    }.buttonStyle(.borderless).disabled(!valid)
                }
                if sent { Text("验证码已发送，请查收邮件。").font(.footnote) }
            }
            SecureField("密码", text: $password).textContentType(register ? .newPassword : .password)
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                if register { Text("6–32 位，包含英文字母和数字，不能有空格") }
                Text("连接时会自动创建或复用此账号的会议 API Key。")
            }
        }
        Section {
            Button(register ? "注册并连接" : "登录并连接") {
                run {
                    let signed = try await GlobalPortal.authenticate(email: address, password: password,
                                                                    code: register ? code.trimmingCharacters(in: .whitespaces) : nil)
                    password = ""
                    code = ""
                    try settings.saveGlobalSession(signed)
                    connected = false
                    session = signed
                    balance = try await GlobalPortal.balance(signed)
                    try await connect(signed)
                }
            }.disabled(!valid || password.isEmpty || (register && code.isEmpty))
        }
    }

    @ViewBuilder private func account(_ account: PortalSession) -> some View {
        Section {
            Text(account.email)
            LabeledContent("可用余额", value: balance ?? "—")
            Button("刷新余额", action: refresh)
            Button("前往网页兑换代金券") {
                openURL(GlobalPortal.vouchers) { ok in
                    if !ok { error = String(localized: "无法打开网页，请检查浏览器设置。") }
                }
            }
        } footer: { Text("请在浏览器用同一邮箱登录，选择「兑换代金券」。返回后自动刷新余额。") }
        Section {
            if connected {
                Button("完成", action: done)
            } else {
                Button("连接海外转写服务") { run { try await connect(account) } }
            }
            Button("退出海外账号", role: .destructive) {
                run {
                    try settings.signOutGlobal()
                    session = nil
                    balance = nil
                    register = false
                    connected = false
                }
            }
        }
    }

    private func connect(_ account: PortalSession) async throws {
        var key = settings.pendingGlobalKey
        if key.isEmpty {
            key = try await GlobalPortal.meetingKey(account)
            try settings.savePendingKey(key)
        }
        let url = settings.urlOf(.global)
        let failure = await StreamClient.probe(url: url, key: key)
        try Task.checkCancellation()
        if failure == .unauthorized { try settings.savePendingKey("") }
        guard failure == nil else { throw PortalFailure.probe }
        guard settings.saveConnection(region: .global, url: url, key: key, managed: true) else { throw PortalFailure.save }
        connected = true
    }

    private func refresh() {
        guard let account = session else { return }
        run {
            balance = nil
            balance = try await GlobalPortal.balance(account)
        }
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard !working else { return }
        working = true
        error = nil
        job = Task { @MainActor in
            defer { working = false }
            do { try await action() }
            catch {
                if Task.isCancelled { return }
                let failure = error as? PortalFailure ?? .network
                if failure == .expired {
                    email = session?.email ?? ""
                    session = nil
                    balance = nil
                    register = false
                }
                self.error = failure.message
            }
        }
    }
}
