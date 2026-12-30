import SwiftUI

/// 首页「我的会议」：会议列表、开始会议、导入录音、搜索、设置。
struct HomeView: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    let onStart: () -> Void
    let onImport: () -> Void
    let open: (Route) -> Void
    @State private var meetings: [Meeting] = []
    @State private var renaming: Meeting?
    @State private var deleting: Meeting?
    @State private var shareText: ShareItem?

    var body: some View {
        let live = app.controller.state
        List {
            if let error = live.error {
                Banner(kind: .error, text: error, onClose: app.controller.clearError)
                    .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16)).listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
            if app.recovered > 0 {
                Banner(kind: .warning, text: String(localized: "上次会议意外中断，已保留录音（\(app.recovered) 场）"), onClose: { app.recovered = 0 })
                    .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16)).listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
            if settings.globalSession == nil {
                Banner(kind: .info, text: String(localized: "登录 4Hz，查看可领取的新用户优惠。"), action: ("注册或登录", { open(.connect) }))
                    .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16)).listRowBackground(Color.clear).listRowSeparator(.hidden)
            } else if !settings.configured {
                Banner(kind: .info, text: String(localized: "还没连接转写服务，开会只能录音。"), action: ("去连接", { open(.connect) }))
                    .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16)).listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
            if meetings.isEmpty {
                VStack(spacing: 12) {
                    Image(systemName: "text.bubble").font(.system(size: 40)).foregroundStyle(Palette.faint)
                    Text("还没有会议").font(.headline)
                    Text("开始一场会议，或导入已有的录音。每个人说满约 \(Int(settings.readySeconds)) 秒清晰的话后，就会按人出文字。")
                        .font(.subheadline).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                    Button(action: onImport) { Label("导入录音", systemImage: "square.and.arrow.down") }.padding(.top, 4)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 48)
                .listRowBackground(Color.clear).listRowSeparator(.hidden)
            } else {
                Section {
                    ForEach(meetings) { m in
                        Button { open(.detail(id: m.id)) } label: { MeetingRow(meeting: m, summarizing: app.runningSummary(m.id)) }
                            .swipeActions {
                                Button("删除", role: .destructive) { deleting = m }
                                Button("重命名") { renaming = m }.tint(Palette.brand)
                            }
                            .contextMenu {
                                Button { renaming = m } label: { Label("重命名", systemImage: "pencil") }
                                Button { shareText = ShareItem(text: exportText(m)) } label: { Label("导出文字", systemImage: "square.and.arrow.up") }
                                Button(role: .destructive) { deleting = m } label: { Label("删除", systemImage: "trash") }
                            }
                    }
                } header: { Text("我的会议 · \(meetings.count) 场") }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle("我的会议")
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button { open(.settings) } label: { Image(systemName: "gearshape") }.accessibilityLabel("设置")
            }
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { open(.search) } label: { Image(systemName: "magnifyingglass") }.accessibilityLabel("搜索会议文字")
                    .disabled(meetings.isEmpty)
                Button(action: onImport) { Image(systemName: "square.and.arrow.down") }.accessibilityLabel("导入录音")
            }
        }
        .safeAreaInset(edge: .bottom) {
            Button(action: onStart) {
                Label("开始会议", systemImage: "mic.fill").font(.headline).frame(maxWidth: .infinity).frame(minHeight: 50)
            }
            .buttonStyle(.borderedProminent)
            .padding(.horizontal, 16).padding(.bottom, 8)
            .background(.bar)
        }
        .onAppear(perform: reload)
        .onChange(of: app.revision) { _, _ in reload() }
        .refreshable { reload() }
        .alert("删除这场会议？", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), presenting: deleting) { m in
            Button("删除会议", role: .destructive) { app.store.delete(m.id); reload() }
            Button("取消", role: .cancel) {}
        } message: { m in Text("「\(m.title)」的录音、文字和总结都会删除，不能恢复。") }
        .sheet(item: $renaming) { m in
            RenameSheet(title: "重命名", initial: m.title) { name in
                var copy = m; copy.title = name
                try? app.store.save(copy); reload()
            }
        }
        .sheet(item: $shareText) { ShareSheet(items: [$0.text]) }
    }

    private func reload() { meetings = app.store.list() }
}

struct MeetingRow: View {
    let meeting: Meeting
    let summarizing: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(meeting.title).font(.body.weight(.medium)).foregroundStyle(Palette.ink).lineLimit(2)
            HStack(spacing: 6) {
                Text(meeting.createdAt.formatted(.dateTime.month().day().hour().minute()))
                Text("·")
                Text(clockText(meeting.durationSeconds))
                if !meeting.speakers.isEmpty { Text("·"); Text("\(meeting.speakers.count) 人") }
                if meeting.imported { Text("·"); Text("导入") }
            }
            .font(.footnote).foregroundStyle(Palette.muted)
            .lineLimit(1).minimumScaleFactor(0.85)
            if let preview = meeting.lines.first(where: { !$0.text.isEmpty }) {
                Text(preview.text).font(.subheadline).foregroundStyle(Palette.muted).lineLimit(1)
            }
            HStack(spacing: 6) {
                switch meeting.status {
                case .complete: EmptyView()
                case .incomplete: Tag(text: "转写不完整", color: Palette.recordingInk, bg: Palette.recordingSoft)
                case .audioOnly: Tag(text: "只有录音", color: Palette.muted, bg: Palette.page)
                }
                if summarizing { Tag(text: "正在生成总结", color: Palette.brand, bg: Palette.brandSoft) }
            }
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }
}

struct Tag: View {
    let text: LocalizedStringKey
    let color: Color
    let bg: Color
    var body: some View {
        Text(text).font(.caption.weight(.medium)).foregroundStyle(color)
            .padding(.horizontal, 8).padding(.vertical, 3).background(bg, in: Capsule())
    }
}

struct RenameSheet: View {
    let title: LocalizedStringKey
    let initial: String
    let onSave: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""

    var body: some View {
        NavigationStack {
            Form { TextField("名称", text: $name).submitLabel(.done) }
                .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("保存") { onSave(name.trimmingCharacters(in: .whitespaces)); dismiss() }
                            .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
        }
        .presentationDetents([.height(200)])
        .onAppear { name = initial }
    }
}

struct ShareItem: Identifiable { let id = UUID(); let text: String }

struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController { UIActivityViewController(activityItems: items, applicationActivities: nil) }
    func updateUIViewController(_ vc: UIActivityViewController, context: Context) {}
}

/// 导出的纯文字稿。
func exportText(_ m: Meeting) -> String {
    let when = m.createdAt.formatted(.dateTime.year().month().day().hour().minute())
    let head = m.title + "\n" + String(localized: "\(when) · 时长 \(clockText(m.durationSeconds))") + "\n"
    let body = m.lines.filter { !$0.text.isEmpty }.map { String(localized: "\(m.speakerName($0.speakerId)) \(clockText($0.start))：\($0.text)") }
    return head + "\n" + body.joined(separator: "\n")
}
