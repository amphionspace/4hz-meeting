import SwiftUI

/// 会议详情：按时间的发言（点一句只播这一句）、会内搜索、给说话人起名并存入声纹库、会议总结。
struct DetailView: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    let id: String
    let focusLine: Int?
    let query: String?
    let summaryTab: Bool
    let onRetranscribe: (Meeting) -> Void
    let openSettings: () -> Void

    @State private var meeting: Meeting?
    @State private var player = ClipPlayer()
    @State private var tab = 0
    @State private var search = ""
    @State private var hitIndex = 0
    @State private var naming: SavedSpeaker?
    @State private var renaming = false
    @State private var deleting = false
    @State private var share: ShareItem?
    @State private var note: String?

    private var hits: [TranscriptSearch.Hit] { meeting.map { TranscriptSearch.find($0.lines, search) } ?? [] }

    var body: some View {
        Group {
            if let meeting {
                VStack(spacing: 0) {
                    Picker("", selection: $tab) { Text("文字").tag(0); Text("总结").tag(1) }
                        .pickerStyle(.segmented).padding(.horizontal, 16).padding(.vertical, 8)
                    if tab == 0 { transcript(meeting) } else { SummaryPane(meeting: meeting, openSettings: openSettings) }
                }
                .background(Palette.page)
                .safeAreaInset(edge: .bottom) { if tab == 0 && !player.failed && player.duration > 0 { PlayerBar(player: player) } }
            } else {
                ContentUnavailableView("这场会议已经删除", systemImage: "trash")
            }
        }
        .navigationTitle(meeting?.title ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button { renaming = true } label: { Label("重命名", systemImage: "pencil") }
                    if let m = meeting { Button { share = ShareItem(text: exportText(m)) } label: { Label("导出文字", systemImage: "square.and.arrow.up") } }
                    if let m = meeting, settings.configured, FileManager.default.fileExists(atPath: app.store.audio(m.id).path) {
                        Button { player.stop(); onRetranscribe(m) } label: { Label("重新转写", systemImage: "arrow.clockwise") }
                    }
                    Button(role: .destructive) { deleting = true } label: { Label("删除会议", systemImage: "trash") }
                } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("更多操作")
            }
        }
        .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "在这场会里搜索")
        .onAppear(perform: load)
        .onDisappear { player.stop() }
        .onChange(of: app.revision) { _, _ in meeting = app.store.load(id) }
        .onChange(of: search) { _, _ in hitIndex = 0 }
        .sheet(isPresented: $renaming) {
            RenameSheet(title: "重命名", initial: meeting?.title ?? "") { name in
                guard var m = meeting else { return }
                m.title = name; try? app.store.save(m); meeting = m; app.revision += 1
            }
        }
        .sheet(item: $naming) { sp in
            SpeakerNameSheet(meeting: meeting!, speaker: sp) { updated, message in
                meeting = updated; note = message; app.revision += 1
            }
        }
        .sheet(item: $share) { ShareSheet(items: [$0.text]) }
        .alert("删除这场会议？", isPresented: $deleting) {
            Button("删除会议", role: .destructive) { player.stop(); app.store.delete(id); app.revision += 1; dismiss() }
            Button("取消", role: .cancel) {}
        } message: { Text("「\(meeting?.title ?? "")」的录音、文字和总结都会删除，不能恢复。") }
    }

    private func load() {
        meeting = app.store.load(id)
        if summaryTab { tab = 1 }
        if let query, search.isEmpty { search = query }
        player.load(app.store.audio(id))
    }

    @ViewBuilder private func transcript(_ m: Meeting) -> some View {
        ScrollViewReader { proxy in
            List {
                if let note {
                    Banner(kind: .ok, text: note, onClose: { self.note = nil }).listRowBackground(Color.clear).listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
                }
                statusNote(m).map { Banner(kind: .warning, text: $0).listRowBackground(Color.clear).listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16)) }
                Section {
                    HStack {
                        Text("\(m.createdAt.formatted(.dateTime.year().month().day().hour().minute())) · \(clockText(m.durationSeconds))")
                        Spacer()
                    }
                    .font(.footnote).foregroundStyle(Palette.muted)
                    if !m.speakers.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(m.speakers) { sp in
                                    Button { naming = sp } label: {
                                        HStack(spacing: 6) { Avatar(name: sp.display, label: sp.label, size: 22); Text(sp.display).font(.subheadline) }
                                            .padding(.horizontal, 10).padding(.vertical, 6).background(Palette.page, in: Capsule())
                                    }
                                    .buttonStyle(.plain)
                                    .accessibilityHint("改名，或存入声纹库")
                                }
                            }
                        }
                        Text("点名字可以改名，并存入声纹库，以后开会自动认出 TA").font(.caption).foregroundStyle(Palette.faint)
                    }
                }
                if !search.trimmingCharacters(in: .whitespaces).isEmpty {
                    HStack {
                        Text(hits.isEmpty ? "没有找到「\(search)」" : "第 \(hitIndex + 1) / \(hits.count) 处").font(.footnote).foregroundStyle(Palette.muted)
                        Spacer()
                        Button { step(-1, proxy) } label: { Image(systemName: "chevron.up") }.disabled(hits.isEmpty).accessibilityLabel("上一处")
                        Button { step(1, proxy) } label: { Image(systemName: "chevron.down") }.disabled(hits.isEmpty).accessibilityLabel("下一处")
                    }
                    .buttonStyle(.borderless)
                }
                Section {
                    if m.lines.isEmpty && m.status != .incomplete {
                        Text(m.status == .audioOnly ? "这场只有录音。连接转写服务后，可以在右上角「重新转写」补上文字。" : "这场会议没有识别出文字。")
                            .font(.subheadline).foregroundStyle(Palette.muted)
                    }
                    ForEach(Array(m.lines.enumerated()), id: \.offset) { i, line in
                        TranscriptRow(meeting: m, line: line, index: i, query: search,
                                      current: hits.indices.contains(hitIndex) && hits[hitIndex].line == i,
                                      playing: player.clipLine == i,
                                      canPlay: TranscriptSearch.segment(line, duration: player.duration) != nil && player.duration > 0,
                                      onPlay: { togglePlay(line, i) },
                                      onSpeaker: { if let sp = m.speakers.first(where: { $0.id == line.speakerId }) { naming = sp } })
                            .id(i)
                    }
                }
            }
            .listStyle(.insetGrouped)
            .onAppear {
                if let focusLine {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
                        proxy.scrollTo(focusLine, anchor: .center)
                        if let line = meeting?.lines[safe: focusLine] { togglePlay(line, focusLine) }
                        if let k = hits.firstIndex(where: { $0.line == focusLine }) { hitIndex = k }
                    }
                }
            }
        }
    }

    private func step(_ d: Int, _ proxy: ScrollViewProxy) {
        guard !hits.isEmpty else { return }
        hitIndex = (hitIndex + d + hits.count) % hits.count
        withAnimation { proxy.scrollTo(hits[hitIndex].line, anchor: .center) }
    }

    private func togglePlay(_ line: SavedLine, _ i: Int) {
        if player.clipLine == i { player.pause(); return }
        guard let seg = TranscriptSearch.segment(line, duration: player.duration) else { return }
        player.playClip(seg, line: i)
    }

    private func statusNote(_ m: Meeting) -> String? {
        guard m.status != .complete else { return nil }
        if m.imported {
            switch m.reason {
            case .notWaited: return String(localized: "云端仍在确认结果。稍后点击「重新转写」继续查询。")
            case .network: return String(localized: "连接中断，已保留录音和任务信息。请点击「重新转写」继续。")
            case .service: return String(localized: "未能完成文件转写，已保留录音。")
            case .notConnected: return String(localized: "请重新登录，然后重试文件转写。")
            default: break
            }
        }
        switch m.reason {
        case .network?: return String(localized: "网络断开太久，后面一段没有转写。录音是完整的，可以「重新转写」。")
        case .service?: return String(localized: "转写服务中途断开，后面一段没有转写。录音是完整的，可以「重新转写」。")
        case .notWaited?: return String(localized: "结束时没等最后几句整理完，可能缺最后几句。")
        case .cancelPending?: return String(localized: "已保存录音，云端尚未确认取消。稍后可点击「重新转写」查看结果。")
        case .stoppedImport?: return String(localized: "已停止文件转写，录音已保留。")
        case .interrupted?: return String(localized: "上次会议意外中断，已保留录音和已转写的文字。")
        // 没有文字时下面的列表里已经说明「只有录音」，这里不重复提示
        case .notConnected?: return m.lines.isEmpty ? nil : String(localized: "这场没连上转写服务，只有录音。连接后可以「重新转写」。")
        case .background?: return String(localized: "App 在后台太久，转写中断了。录音是完整的，可以「重新转写」。")
        case nil: return m.status == .audioOnly && !m.lines.isEmpty ? String(localized: "这场只有录音。") : nil
        }
    }
}

extension Array {
    subscript(safe i: Int) -> Element? { indices.contains(i) ? self[i] : nil }
}

struct TranscriptRow: View {
    let meeting: Meeting
    let line: SavedLine
    let index: Int
    let query: String
    let current: Bool
    let playing: Bool
    let canPlay: Bool
    let onPlay: () -> Void
    let onSpeaker: () -> Void

    var body: some View {
        let label = meeting.label(line.speakerId)
        let name = meeting.speakerName(line.speakerId)
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Button(action: onSpeaker) {
                    HStack(spacing: 6) {
                        Avatar(name: name, label: label, size: 22)
                        Text(name).font(.subheadline.weight(.semibold)).foregroundStyle(label.map(Palette.speaker) ?? Palette.faint)
                    }
                }
                .buttonStyle(.borderless)
                .disabled(label == nil)
                Text(clockText(line.start)).font(.caption.monospacedDigit()).foregroundStyle(Palette.faint)
                Spacer()
                if canPlay {
                    Button(action: onPlay) {
                        Image(systemName: playing ? "stop.circle.fill" : "play.circle").font(.title3)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel(playing ? "停止" : "只播放这一句")
                }
            }
            Text(highlighted).font(.body).foregroundStyle(Palette.ink).textSelection(.enabled)
        }
        .padding(.vertical, 4)
        .listRowBackground(playing ? Palette.brandSoft : Palette.paper)
    }

    private var highlighted: AttributedString {
        var s = AttributedString(line.text)
        let ranges = TranscriptSearch.ranges(line.text, query)
        for r in ranges {
            let start = s.characters.index(s.startIndex, offsetBy: r.lowerBound)
            let end = s.characters.index(start, offsetBy: r.count)
            s[start..<end].backgroundColor = current ? Palette.markCurrent : Palette.mark
        }
        return s
    }
}

/// 底部播放条：播放 / 暂停、拖动。
struct PlayerBar: View {
    @Bindable var player: ClipPlayer
    @State private var dragging: Double?

    var body: some View {
        HStack(spacing: 12) {
            Button(action: player.toggle) { Image(systemName: player.playing ? "pause.fill" : "play.fill").font(.title3).frame(width: 44, height: 44) }
                .accessibilityLabel(player.playing ? "暂停" : "播放录音")
            Text(clockText(dragging ?? player.position)).font(.caption.monospacedDigit())
            Slider(value: Binding(get: { dragging ?? player.position }, set: { dragging = $0 }), in: 0...max(player.duration, 0.1)) { editing in
                if !editing, let d = dragging { player.seek(d); dragging = nil }
            }
            Text(clockText(player.duration)).font(.caption.monospacedDigit()).foregroundStyle(Palette.muted)
        }
        .padding(.horizontal, 16).padding(.vertical, 6)
        .background(.bar)
    }
}
