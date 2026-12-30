import SwiftUI

/// 设置：转写服务、声纹、热词、会议总结、录音、隐私和数据、关于。
struct SettingsView: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    let openConnect: () -> Void
    @State private var clearing = false

    private var version: String {
        let v = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let b = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        return String(localized: "\(v)（\(b)）")
    }

    var body: some View {
        @Bindable var settings = settings
        List {
            Section("转写服务") {
                Button(action: openConnect) {
                    HStack {
                        Label(settings.globalSession == nil ? "注册或登录" : "连接转写服务", systemImage: "antenna.radiowaves.left.and.right")
                        Spacer()
                        Text(verbatim: settings.globalSession?.email ?? (settings.configured ? settings.region.name : String(localized: "未配置"))).foregroundStyle(settings.configured ? Palette.ok : Palette.recordingInk)
                    }
                }
                NavigationLink { HotwordsView() } label: {
                    HStack { Label("热词", systemImage: "text.badge.star"); Spacer(); Text(settings.hotwords.isEmpty ? "未设置" : "\(settings.hotwords.count) 个").foregroundStyle(Palette.muted) }
                }
            }
            if settings.supportsVoices {
                Section {
                    NavigationLink { VoiceLibraryView() } label: {
                        HStack {
                            Label("声纹管理", systemImage: "person.wave.2")
                            Spacer()
                            Text(settings.voiceSelection.isEmpty ? "" : "识别 \(settings.voiceSelection.count) 人").foregroundStyle(Palette.muted)
                        }
                    }
                    .disabled(!settings.configured)
                } footer: { Text(settings.configured ? "注册声纹，开会时自动认出" : "连接转写服务后可以注册声纹") }
            }
            Section {
                NavigationLink { ModelsView() } label: {
                    HStack { Label("大模型", systemImage: "cpu"); Spacer(); Text(settings.models.isEmpty ? "未添加" : "\(settings.models.count) 个").foregroundStyle(Palette.muted) }
                }
                NavigationLink { TemplatesView() } label: { Label("总结模板", systemImage: "doc.text") }
                Toggle("会后自动生成总结", isOn: $settings.summaryAuto).disabled(settings.models.isEmpty)
                if settings.summaryAuto && !settings.models.isEmpty {
                    Picker("默认模板", selection: $settings.summaryTemplateId) { ForEach(settings.templates) { Text($0.name).tag($0.id) } }
                    Picker("默认模型", selection: Binding(get: { settings.summaryModelId }, set: { settings.summaryModelId = $0 })) {
                        ForEach(settings.models) { Text($0.name).tag($0.id) }
                    }
                }
            } header: { Text("会议总结") } footer: { Text("生成会议总结时，会议文字和热词会发给你选的大模型。") }
            Section("录音") {
                Toggle("开会时屏幕常亮", isOn: $settings.keepScreenOn)
            }
            Section {
                NavigationLink { PrivacyView() } label: { Label("录音与隐私", systemImage: "hand.raised") }
                Button("清空本机数据", role: .destructive) { clearing = true }.disabled(app.controller.state.phase != .idle)
            } header: { Text("隐私与数据") }
            Section("关于") {
                HStack { Text("版本"); Spacer(); Text(version).foregroundStyle(Palette.muted) }
                Link(destination: URL(string: "https://github.com/amphionspace/4hz-meeting")!) { Label("开源代码", systemImage: "chevron.left.forwardslash.chevron.right") }
            }
        }
        .navigationTitle("设置")
        .alert("清空本机数据？", isPresented: $clearing) {
            Button("清空", role: .destructive) { app.clearAll() }
            Button("取消", role: .cancel) {}
        } message: { Text("会删除所有会议的录音、文字和总结，以及 Key、大模型和其他设置，不能恢复。声纹库在服务端，不受影响。") }
    }
}

struct PrivacyView: View {
    var body: some View {
        List {
            Section("录音和文字") {
                Text("开会或导入时，录音实时发到转写服务，生成按人分开的文字。服务不保存这次会话的音频。")
                Text("录音、文字和总结只保存在这台手机上，不进 iCloud 备份；删除会议即删除。")
            }
            Section("声纹") {
                Text("注册声纹会把三段录音发到声纹库，用来在之后的会议里认出这个人。注册前请先取得本人同意；可以随时在声纹管理里删除。")
                Text("开会时如果打开了自动识别，会把说话人的一小段声音发到声纹服务比对。")
            }
            Section("会议总结") {
                Text("生成总结时，会议文字和热词会发给你在设置里添加的大模型服务，按该服务的隐私政策处理。")
            }
            Section("密钥") {
                Text("转写 Key 和大模型 Key 只保存在本机钥匙串里，不会随备份迁移到其他设备。")
            }
        }
        .font(.subheadline)
        .navigationTitle("录音与隐私")
    }
}

/// 热词：每行一个人名、产品名或术语，最多 30 个。开会时发给转写服务，总结时也给大模型。
struct HotwordsView: View {
    @Environment(Settings.self) private var settings
    @State private var text = ""

    var body: some View {
        Form {
            Section {
                TextEditor(text: $text).frame(minHeight: 200).autocorrectionDisabled()
            } footer: {
                Text("每行一个人名、产品名或术语，最多 30 个。开会时转写会优先写成这些词，生成总结时也会参考。")
            }
        }
        .navigationTitle("热词")
        .onAppear { text = settings.hotwords.joined(separator: "\n") }
        .onDisappear { settings.hotwords = text.components(separatedBy: .newlines) }
    }
}

/// 大模型列表。
struct ModelsView: View {
    @Environment(Settings.self) private var settings
    @State private var editing: LlmModel?

    var body: some View {
        List {
            if settings.models.isEmpty {
                Text("添加一个 OpenAI 兼容接口的大模型（DeepSeek、通义千问、Kimi 等），用来生成会议总结。")
                    .font(.subheadline).foregroundStyle(Palette.muted)
            }
            ForEach(settings.models) { m in
                Button { editing = m } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(m.name).foregroundStyle(Palette.ink)
                        Text(m.detail).font(.caption).foregroundStyle(Palette.muted)
                    }
                }
            }
            .onDelete { settings.models.remove(atOffsets: $0) }
            Button { editing = LlmModel(id: UUID().uuidString, name: "", baseUrl: "", model: "", key: "") } label: {
                Label("添加大模型", systemImage: "plus")
            }
        }
        .navigationTitle("大模型")
        .sheet(item: $editing) { m in ModelEditor(model: m) }
    }
}

struct ModelEditor: View {
    @Environment(Settings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    @State var model: LlmModel
    @State private var testing = false
    @State private var result: (Bool, String)?
    @State private var available: [String] = []

    private var isNew: Bool { !settings.models.contains { $0.id == model.id } }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("服务商", selection: Binding(get: { model.provider }, set: { pick($0) })) {
                        ForEach(Providers.all) { Text($0.name).tag($0.id) }
                        Text("其他（自己填地址）").tag(Providers.custom)
                    }
                    TextField("名称", text: $model.name)
                    if model.provider == Providers.custom {
                        TextField("接口地址，如 https://api.xxx.com/v1", text: $model.baseUrl)
                            .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                    SecureField("API Key", text: $model.key).textInputAutocapitalization(.never).autocorrectionDisabled()
                    HStack {
                        TextField("模型名（选填）", text: $model.model).textInputAutocapitalization(.never).autocorrectionDisabled()
                        if !available.isEmpty {
                            Menu("选择") { ForEach(available, id: \.self) { id in Button(id) { model.model = id } } }
                        }
                    }
                } footer: {
                    if let p = Providers.find(model.provider) { Text("Key \(p.keyHint)") }
                }
                Section {
                    Button { Task { await test() } } label: {
                        HStack { Text("测试连接"); if testing { Spacer(); ProgressView() } }
                    }
                    .disabled(testing || !model.valid)
                    Button("拉取模型列表") { Task { await fetch() } }.disabled(testing || !model.valid)
                    if let (ok, text) = result { Text(text).font(.footnote).foregroundStyle(ok ? Palette.ok : Palette.danger) }
                }
                if !isNew {
                    Section { Button("删除这个模型", role: .destructive) { settings.models.removeAll { $0.id == model.id }; dismiss() } }
                }
            }
            .navigationTitle(isNew ? "添加大模型" : "编辑大模型").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("保存") { save() }.disabled(!model.valid) }
            }
        }
    }

    private func pick(_ id: String) {
        model.provider = id
        if let p = Providers.find(id) {
            model.baseUrl = p.baseUrl
            if model.model.isEmpty || Providers.all.contains(where: { $0.model == model.model }) { model.model = p.model }
            if model.name.isEmpty || Providers.all.contains(where: { $0.name == model.name }) { model.name = p.name }
        }
    }

    private func save() {
        var m = model
        if m.name.trimmingCharacters(in: .whitespaces).isEmpty { m.name = Providers.find(m.provider)?.name ?? m.host }
        m = m.safe()
        if let i = settings.models.firstIndex(where: { $0.id == m.id }) { settings.models[i] = m } else { settings.models.append(m) }
        dismiss()
    }

    private func test() async {
        testing = true; defer { testing = false }
        do {
            let base = try await LlmClient.test(model)
            if base != LlmClient.normalize(model.baseUrl) { model.baseUrl = base }
            result = (true, String(localized: "连接正常"))
        } catch let e as LlmError { result = (false, e.message) } catch { result = (false, String(localized: "测试失败，请稍后再试")) }
    }

    private func fetch() async {
        testing = true; defer { testing = false }
        do { (available, _) = try await LlmClient.listModels(model); result = (true, String(localized: "找到 \(available.count) 个模型，点「选择」挑一个")) }
        catch let e as LlmError { result = (false, e.message) } catch { result = (false, String(localized: "没能拉取模型列表")) }
    }
}

/// 总结模板：内置的只能看和复制，自建的可以改、删。
struct TemplatesView: View {
    @Environment(Settings.self) private var settings
    @State private var editing: SummaryTemplate?

    var body: some View {
        List {
            Section("内置") {
                ForEach(Templates.builtIn) { t in
                    Button { editing = SummaryTemplate(id: UUID().uuidString, name: String(localized: "\(t.name)（副本）"), prompt: t.prompt, description: t.description) } label: {
                        row(t, hint: String(localized: "点一下复制后修改"))
                    }
                }
            }
            Section("我的模板") {
                ForEach(settings.customTemplates) { t in Button { editing = t } label: { row(t, hint: nil) } }
                    .onDelete { settings.customTemplates.remove(atOffsets: $0) }
                Button { editing = SummaryTemplate(id: UUID().uuidString, name: "", prompt: "") } label: { Label("新建模板", systemImage: "plus") }
            }
        }
        .navigationTitle("总结模板")
        .sheet(item: $editing) { t in TemplateEditor(template: t) }
    }

    private func row(_ t: SummaryTemplate, hint: String?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(t.name).foregroundStyle(Palette.ink)
            Text(hint ?? t.summaryLine).font(.caption).foregroundStyle(Palette.muted).lineLimit(2)
        }
    }
}

struct TemplateEditor: View {
    @Environment(Settings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    @State var template: SummaryTemplate

    var body: some View {
        NavigationStack {
            Form {
                Section("名称") { TextField("如：周例会", text: $template.name) }
                Section("用途说明（选填）") { TextField("一句话说明适合什么场合", text: $template.description) }
                Section {
                    TextEditor(text: $template.prompt).frame(minHeight: 220)
                } header: { Text("要求") } footer: { Text("写清要什么结构、侧重什么。用「## 标题」分小节。") }
            }
            .navigationTitle("编辑模板").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        if let i = settings.customTemplates.firstIndex(where: { $0.id == template.id }) { settings.customTemplates[i] = template }
                        else { settings.customTemplates.append(template) }
                        dismiss()
                    }
                    .disabled(template.name.trimmingCharacters(in: .whitespaces).isEmpty || template.prompt.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
    }
}
