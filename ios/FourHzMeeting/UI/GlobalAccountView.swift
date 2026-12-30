import SwiftUI

struct GlobalAccountView: View {
    @Environment(Settings.self) private var settings
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var phase
    @Binding var working: Bool
    @Binding var job: Task<Void, Never>?
    let done: () -> Void
    @State private var session: PortalSession?
    @State private var register = true
    @State private var email = ""
    @State private var password = ""
    @State private var code = ""
    @State private var sent = false
    @State private var error: String?
    @State private var setup: MeetingSetup?
    @State private var connected = false
    @State private var initialized = false
    @State private var deleting = false
    @State private var confirm = ""

    private var address: String { email.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var valid: Bool { address.range(of: #"^[^@\s]+@[^@\s]+\.[^@\s]+$"#, options: .regularExpression) != nil }

    var body: some View {
        Group {
            if let session {
                Form {
                    account(session)
                    feedback
                }
                .navigationTitle("4Hz 账号")
            } else {
                ScrollView {
                    VStack(spacing: 16) {
                        credentials
                    }
                    .padding(.horizontal, 24).padding(.vertical, 28)
                    .frame(maxWidth: 480)
                    .frame(maxWidth: .infinity)
                }
                .scrollDismissesKeyboard(.interactively)
                .navigationBarTitleDisplayMode(.inline)
                .background(Color.white.ignoresSafeArea())
                .tint(Palette.brandLight)
                .environment(\.colorScheme, .light)
            }
        }
        .disabled(working)
        .navigationBarBackButtonHidden(working && session != nil && !connected)
        .onAppear {
            guard !initialized else { return }
            initialized = true
            session = settings.globalSession
            connected = settings.globalManaged && settings.region == .global && settings.configured
            refresh()
        }
        .onChange(of: phase) { if phase == .active { refresh() } }
    }

    @ViewBuilder private var feedback: some View {
        if working { ProgressView().frame(maxWidth: .infinity) }
        if let error { Banner(kind: .error, text: error) }
    }

    @ViewBuilder private var credentials: some View {
        Text(register ? "创建账号" : "欢迎回来").font(.title.bold())
        Text(register ? "用邮箱注册 4Hz 账号，开启会议转写。活动期间，符合条件的新用户可领取免费额度。" : "使用邮箱登录 4Hz，开启会议转写。")
            .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center).padding(.bottom, 18)
        feedback
        TextField("邮箱", text: $email)
            .keyboardType(.emailAddress).textContentType(.emailAddress)
            .textInputAutocapitalization(.never).autocorrectionDisabled()
            .onChange(of: email) { sent = false; code = ""; error = nil }
            .accountField()
        if register {
            HStack {
                TextField("邮箱验证码", text: $code).textContentType(.oneTimeCode).keyboardType(.numberPad)
                    .accountField()
                Button("发送验证码") {
                    run {
                        sent = false
                        try await GlobalPortal.sendCode(address)
                        sent = true
                    }
                }.font(.subheadline.weight(.medium)).disabled(!valid).frame(minHeight: 44)
            }
            if sent { Text("验证码已发送，请查收邮件。").font(.footnote) }
        }
        SecureField("密码", text: $password)
            .textContentType(.password)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .accountField()
        if register {
            Text("6–32 位，包含英文字母和数字，不能有空格")
                .font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
        }
        let validForm = valid && !password.isEmpty && (!register || !code.isEmpty)
        Button {
            run {
                let proof = register ? try await AppProof.create(email: address) : nil
                let signed = try await GlobalPortal.authenticate(email: address, password: password,
                                                                code: register ? code.trimmingCharacters(in: .whitespaces) : nil, proof: proof)
                password = ""
                code = ""
                try settings.saveGlobalSession(signed)
                connected = false
                session = signed
                try await connect(signed)
            }
        } label: {
            Text(register ? "注册" : "登录").font(.headline).frame(maxWidth: .infinity, minHeight: 56)
                .foregroundStyle(.white).background(validForm ? Palette.brandLight : Color.gray, in: Capsule())
        }
        .disabled(!validForm)
        Button(register ? "已有账号？登录" : "还没有账号？注册") {
            register.toggle()
            password = ""
            sent = false
            code = ""
            error = nil
        }
        .font(.subheadline.weight(.medium)).frame(minHeight: 44)
    }

    @ViewBuilder private func account(_ account: PortalSession) -> some View {
        Section {
            Text(account.email)
            LabeledContent("可用余额", value: setup?.balance ?? "—")
            Button("刷新", action: refresh)
            if let setup {
                switch setup.state {
                case "available":
                    Button("领取免费额度") {
                        run {
                            let url = try await GlobalPortal.claimURL(account, keyID: setup.id)
                            openURL(url) { ok in
                                if !ok { error = String(localized: "无法打开网页，请检查浏览器设置。") }
                            }
                        }
                    }
                case "claimed": LabeledContent("已领取", value: setup.name)
                case "conflict": Text("当前已绑定其他优惠。")
                default: EmptyView()
                }
            }
        }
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
                    setup = nil
                    register = false
                    connected = false
                }
            }
        }
        Section {
            Button("删除账号", role: .destructive) { error = nil; confirm = ""; deleting = true }
                .alert("删除账号", isPresented: $deleting) {
                    SecureField("密码", text: $confirm)
                    Button("取消", role: .cancel) { confirm = "" }
                    Button("删除", role: .destructive) { remove(account) }
                } message: {
                    Text("将永久删除你的 4Hz 账号、声纹、剩余余额和优惠，无法恢复。这台手机上的会议会保留。账单记录会保留，但不含你的邮箱。")
                }
        }
    }

    private func remove(_ account: PortalSession) {
        let password = confirm
        confirm = ""
        guard !password.isEmpty else { error = PortalFailure.password.message; return }
        run {
            try await GlobalPortal.deleteAccount(account, password: password)
            try settings.signOutGlobal()
            session = nil
            setup = nil
            email = ""
            register = true
            connected = false
        }
    }

    private func connect(_ account: PortalSession) async throws {
        let result = try await GlobalPortal.bootstrap(account)
        setup = result
        let key = result.key
        if connected && settings.apiKey == key { return }
        connected = false
        let url = settings.urlOf(.global)
        let failure = await StreamClient.probe(url: url, key: key)
        try Task.checkCancellation()
        guard failure == nil else { throw PortalFailure.probe }
        guard settings.saveConnection(region: .global, url: url, key: key, managed: true) else { throw PortalFailure.save }
        connected = true
    }

    private func refresh() {
        guard let account = session else { return }
        run {
            try await connect(account)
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
                    setup = nil
                    register = false
                }
                if failure == .conflict {
                    register = false
                    code = ""
                    sent = false
                    password = ""
                }
                self.error = failure.message
            }
        }
    }
}

private extension View {
    func accountField() -> some View {
        padding(.horizontal, 16).frame(minHeight: 56)
            .background(Color(white: 0.96), in: RoundedRectangle(cornerRadius: 16))
    }
}
