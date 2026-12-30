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
    @State private var timeline = PlaybackTimeline([])
    @State private var loading = true
    @State private var focused = false
    private var active: Int? {
        guard player.playing || player.position > 0 || player.clipLine != nil else { return nil }
        return player.clipLine ?? timeline.active(at: player.position, selected: nil)
    }
    @State private var tab = 0
    @State private var search = ""
    @State private var hitIndex = 0
    @State private var naming: SavedSpeaker?
    @State private var renaming = false
    @State private var deleting = false
    @State private var share: ShareItem?
    @State private var note: String?

    private var hits: [TranscriptSearch.Hit] {
        guard !search.isEmpty else { return [] }
        let matches = TranscriptSearch.find(timeline.lines, search)
        let byLine = Dictionary(uniqueKeysWithValues: matches.map { ($0.line, $0) })
        return timeline.order.compactMap { byLine[$0] }
    }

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
            } else if loading {
                ProgressView()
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
        .task(id: app.revision) {
            guard let saved = app.store.load(id) else {
                meeting = nil
                loading = false
                return
            }
            let store = app.store
            let result = await Task.detached(priority: .userInitiated) { store.playbackTimeline(saved) }.value
            guard !Task.isCancelled else { return }
            timeline = result
            meeting = saved
            loading = false
        }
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
        if summaryTab { tab = 1 }
        if let query, search.isEmpty { search = query }
        player.load(app.store.audio(id))
    }

    private func transcript(_ m: Meeting) -> some View {
        let currentHit = hits[safe: hitIndex]?.line
        let activeLine = active
        return ScrollViewReader { proxy in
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
                    if !timeline.shared.isEmpty {
                        Text("同一时段的发言共用回听起点，点按可播放该时段。").font(.footnote).foregroundStyle(Palette.muted)
                    }
                    ForEach(timeline.order, id: \.self) { i in
                        let line = timeline.lines[i]
                        TranscriptRow(meeting: m, line: line, index: i, query: search,
                                      current: currentHit == i,
                                      playing: player.playing && player.clipLine == i,
                                      highlightedRow: timeline.highlighted(i, active: activeLine, selected: player.clipLine),
                                      shared: timeline.shared.contains(i),
                                      canPlay: TranscriptSearch.segment(line, duration: player.duration) != nil && player.duration > 0,
                                      onPlay: { togglePlay(i) },
                                      onSpeaker: { if let sp = m.speakers.first(where: { $0.id == line.speakerId }) { naming = sp } })
                            .id(i)
                    }
                }
            }
            .listStyle(.insetGrouped)
            .onChange(of: activeLine) { _, index in
                guard let index, player.playing else { return }
                withAnimation(.easeOut(duration: 0.2)) { proxy.scrollTo(index, anchor: .center) }
            }
            .task {
                guard let focusLine, !focused, timeline.lines.indices.contains(focusLine) else { return }
                await Task.yield()
                guard !Task.isCancelled else { return }
                focused = true
                proxy.scrollTo(focusLine, anchor: .center)
                togglePlay(focusLine)
                if let k = hits.firstIndex(where: { $0.line == focusLine }) { hitIndex = k }
            }
        }
    }

    private func step(_ d: Int, _ proxy: ScrollViewProxy) {
        guard !hits.isEmpty else { return }
        hitIndex = (hitIndex + d + hits.count) % hits.count
        withAnimation { proxy.scrollTo(hits[hitIndex].line, anchor: .center) }
    }

    private func togglePlay(_ i: Int) {
        if player.playing && player.clipLine == i { player.pause(); return }
        guard let seg = timeline.segment(i, duration: player.duration) else { return }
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
    let highlightedRow: Bool
    let shared: Bool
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
                Text(shared ? "\(clockText(line.start))–\(clockText(line.end))" : clockText(line.start)).font(.caption.monospacedDigit()).foregroundStyle(Palette.faint)
                Spacer()
                if canPlay {
                    Button(action: onPlay) {
                        Image(systemName: playing ? "stop.circle.fill" : "play.circle").font(.title3)
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel(playing ? Text("停止") : shared ? Text("播放这段") : Text("只播放这一句"))
                }
            }
            Text(highlighted).font(.body).foregroundStyle(Palette.ink).textSelection(.enabled)
                .onTapGesture { if canPlay { onPlay() } }
        }
        .padding(.vertical, 4)
        .listRowBackground(highlightedRow ? Palette.brandSoft : Palette.paper)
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
    @State private var dragging = false
    @State private var preview = 0.0

    var body: some View {
        HStack(spacing: 12) {
            Button(action: player.toggle) { Image(systemName: player.playing ? "pause.fill" : "play.fill").font(.title3).frame(width: 44, height: 44) }
                .accessibilityLabel(player.playing ? "暂停" : "播放录音")
            Text(clockText(dragging ? preview : player.position)).font(.caption.monospacedDigit())
                .accessibilityIdentifier("playbackTime")
            Slider(value: Binding(get: { dragging ? preview : player.position }, set: { value in
                if dragging { preview = value } else { player.seek(value) }
            }), in: 0...max(player.duration, 0.1)) { editing in
                if editing { preview = player.position }
                if !editing && dragging { player.seek(preview) }
                dragging = editing
            }
            .onChange(of: player.clipLine) { _, _ in dragging = false }
            Text(clockText(player.duration)).font(.caption.monospacedDigit()).foregroundStyle(Palette.muted)
            Button(action: player.nextSpeed) {
                Text(verbatim: player.speed.formatted() + "×")
                    .font(.subheadline.monospacedDigit()).frame(minWidth: 44, minHeight: 44)
            }
            .accessibilityIdentifier("playbackSpeed")
        }
        .padding(.horizontal, 16).padding(.vertical, 6)
        .background(.bar)
    }
}
