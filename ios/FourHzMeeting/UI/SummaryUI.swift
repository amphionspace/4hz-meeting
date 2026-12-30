import SwiftUI

/// 详情页的「总结」：已生成的总结、正在生成的进度和失败原因、再生成一份。
struct SummaryPane: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    let meeting: Meeting
    let openSettings: () -> Void
    @State private var summaries: [MeetingSummary] = []
    @State private var choosing = false
    @State private var share: ShareItem?
    @State private var deleting: MeetingSummary?

    var body: some View {
        let job = app.jobs[meeting.id]
        List {
            if let job {
                Section {
                    if job.running {
                        HStack(spacing: 10) {
                            ProgressView()
                            VStack(alignment: .leading) {
                                Text("正在用「\(job.templateName)」生成总结").font(.subheadline)
                                Text(job.step ?? String(localized: "「\(job.modelName)」处理中，长会议要一两分钟")).font(.caption).foregroundStyle(Palette.muted)
                            }
                        }
                    } else if let error = job.error {
                        Banner(kind: .error, text: error, action: ("知道了", { app.dismissJob(meeting.id) }))
                            .listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
                    }
                }
            }
            if summaries.isEmpty && job?.running != true {
                VStack(spacing: 10) {
                    Image(systemName: "doc.text.magnifyingglass").font(.largeTitle).foregroundStyle(Palette.faint)
                    Text(meeting.lines.isEmpty ? "这场会议没有文字，没法总结" : "还没有总结").font(.headline)
                    if settings.models.isEmpty {
                        Text("先在设置里添加一个大模型（如 DeepSeek、通义千问），会议文字会发给它生成总结。")
                            .font(.subheadline).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                        Button("去添加大模型", action: openSettings)
                    }
                }
                .frame(maxWidth: .infinity).padding(.vertical, 32).listRowBackground(Color.clear)
            }
            ForEach(summaries) { s in
                Section {
                    MarkdownView(text: s.text)
                } header: {
                    HStack {
                        Text("\(s.templateName) · \(s.modelName)")
                        Spacer()
                        Menu {
                            Button { UIPasteboard.general.string = s.text } label: { Label("复制", systemImage: "doc.on.doc") }
                            Button { share = ShareItem(text: s.text) } label: { Label("分享", systemImage: "square.and.arrow.up") }
                            Button(role: .destructive) { deleting = s } label: { Label("删除这份总结", systemImage: "trash") }
                        } label: { Image(systemName: "ellipsis") }
                        .accessibilityLabel("总结操作")
                    }
                } footer: {
                    let when = s.createdAt.formatted(.dateTime.month().day().hour().minute())
                    if s.auto { Text("\(when) · 会后自动生成") } else { Text(when) }
                }
            }
        }
        .listStyle(.insetGrouped)
        .safeAreaInset(edge: .bottom) {
            if !settings.models.isEmpty && !meeting.lines.isEmpty {
                Button { choosing = true } label: {
                    Label(summaries.isEmpty ? "生成总结" : "再生成一份", systemImage: "sparkles").frame(maxWidth: .infinity).frame(minHeight: 44)
                }
                .buttonStyle(.borderedProminent).disabled(job?.running == true)
                .padding(.horizontal, 16).padding(.bottom, 8).background(.bar)
            }
        }
        .onAppear(perform: reload)
        .onChange(of: app.revision) { _, _ in reload() }
        .sheet(isPresented: $choosing) { SummaryChooser(meeting: meeting) }
        .sheet(item: $share) { ShareSheet(items: [$0.text]) }
        .alert("删除这份总结？", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), presenting: deleting) { s in
            Button("删除", role: .destructive) { try? app.store.deleteSummary(meeting.id, s.id); reload() }
            Button("取消", role: .cancel) {}
        }
    }

    private func reload() { summaries = app.store.summaries(meeting.id) }
}

/// 选模板和模型，生成一份总结。
struct SummaryChooser: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    let meeting: Meeting
    @State private var templateId = ""
    @State private var modelId = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("模板") {
                    Picker("模板", selection: $templateId) {
                        ForEach(settings.templates) { t in
                            VStack(alignment: .leading) { Text(t.name); Text(t.summaryLine).font(.caption).foregroundStyle(Palette.muted) }.tag(t.id)
                        }
                    }
                    .pickerStyle(.inline).labelsHidden()
                }
                Section {
                    Picker("大模型", selection: $modelId) { ForEach(settings.models) { Text($0.name).tag($0.id) } }
                } footer: { Text("会议文字和热词会发给所选的大模型。") }
            }
            .navigationTitle("生成总结").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("生成") {
                        guard let t = settings.templates.first(where: { $0.id == templateId }),
                              let m = settings.models.first(where: { $0.id == modelId }) else { return }
                        app.summarize(meeting.id, template: t, model: m)
                        dismiss()
                    }
                }
            }
        }
        .onAppear { templateId = settings.summaryTemplateId; modelId = settings.summaryModelId }
    }
}

/// 总结的排版：只认模型被要求的几种 Markdown（## 小节、- 要点、- [ ] 待办、**加粗**）。
struct MarkdownView: View {
    let text: String

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(text.components(separatedBy: "\n").enumerated()), id: \.offset) { _, raw in
                let line = raw.trimmingCharacters(in: .whitespaces)
                if line.isEmpty { EmptyView() }
                else if line.hasPrefix("#") {
                    Text(inline(String(line.drop { $0 == "#" }).trimmingCharacters(in: .whitespaces))).font(.headline).padding(.top, 4)
                } else if line.hasPrefix("- [ ]") || line.hasPrefix("- [x]") || line.hasPrefix("- [X]") {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Image(systemName: line.hasPrefix("- [ ]") ? "square" : "checkmark.square").foregroundStyle(Palette.muted)
                        Text(inline(String(line.dropFirst(5)).trimmingCharacters(in: .whitespaces)))
                    }
                } else if line.hasPrefix("- ") || line.hasPrefix("* ") || line.hasPrefix("• ") {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text("•").foregroundStyle(Palette.muted)
                        Text(inline(String(line.dropFirst(2))))
                    }
                } else {
                    Text(inline(line))
                }
            }
        }
        .font(.body)
        .foregroundStyle(Palette.ink)
        .textSelection(.enabled)
        .padding(.vertical, 4)
    }

    private func inline(_ s: String) -> AttributedString {
        (try? AttributedString(markdown: s, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace))) ?? AttributedString(s)
    }
}
