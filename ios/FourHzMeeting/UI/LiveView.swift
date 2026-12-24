import SwiftUI

/// 转写状态条：文字说明当前状态（不只靠颜色）。
struct StatusLine: View {
    let live: LiveState
    var body: some View {
        let (text, color): (LocalizedStringKey, Color) = {
            switch live.transcribing {
            case .connecting: return ("正在连接转写服务…", Palette.muted)
            case .on: return (live.phase == .finishing ? "正在整理最后几句…" : "正在转写", Palette.ok)
            case .reconnecting: return ("网络断了，正在重连；录音照常保存，连上后补上文字", Palette.recordingInk)
            case .pausedNetwork: return ("网络断开太久，转写已停止，录音继续保存；会后可以重新转写", Palette.recordingInk)
            case .serviceDown: return ("转写中断（网络或服务问题），录音继续保存；会后可以重新转写", Palette.danger)
            case .authFailed: return ("API Key 无效或没有权限，这场只录音；请到设置里重新连接", Palette.danger)
            case .audioOnly: return ("这场只录音；连接转写服务后可以重新转写", Palette.recordingInk)
            }
        }()
        HStack(spacing: 6) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text(text).font(.footnote).foregroundStyle(color == Palette.ok ? Palette.muted : color)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// 会议进行中：计时、转写状态、按时间的发言，点说话人可以改名（并存入声纹库）或合并。
struct LiveView: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    @State private var confirmStop = false
    @State private var naming: Speaker?

    var body: some View {
        let live = app.controller.state
        let snap = live.snapshot
        NavigationStack {
            VStack(spacing: 0) {
                header(live)
                Divider()
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 14) {
                            if let snap, !snap.lines.isEmpty {
                                ForEach(snap.lines) { line in
                                    LiveLineRow(line: line, speaker: snap.speakers.first { $0.id == line.speakerId }, live: live) { naming = $0 }
                                        .id(line.key)
                                }
                            } else {
                                VStack(spacing: 8) {
                                    Text("说完一句后会出现在这里").font(.headline).foregroundStyle(Palette.muted)
                                    Text("每个人说满约 \(Int(settings.readySeconds)) 秒清晰的话后，会按人出文字。")
                                        .font(.subheadline).foregroundStyle(Palette.faint).multilineTextAlignment(.center)
                                }
                                .frame(maxWidth: .infinity).padding(.top, 60)
                            }
                            Color.clear.frame(height: 1).id("bottom")
                        }
                        .padding(16)
                    }
                    .onChange(of: snap?.lines.count) { _, _ in withAnimation { proxy.scrollTo("bottom") } }
                }
                footer(live)
            }
            .background(Palette.paper)
            .navigationBarHidden(true)
        }
        .alert("结束会议？", isPresented: $confirmStop) {
            Button("结束", role: .destructive) { app.controller.requestStop() }
            Button("继续开会", role: .cancel) {}
        } message: { Text("录音和文字会保存，结束后会整理最后几句。") }
        .sheet(item: $naming) { sp in
            LiveSpeakerSheet(speaker: sp, live: live)
        }
    }

    private func header(_ live: LiveState) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                if live.phase == .live {
                    RecordingDot()
                    Text("录音中").font(.subheadline.weight(.semibold)).foregroundStyle(Palette.recordingInk)
                } else {
                    ProgressView()
                    Text("正在保存").font(.subheadline.weight(.semibold))
                }
                Spacer()
                Text(clockText(live.elapsed)).font(.title3.monospacedDigit().weight(.semibold))
            }
            StatusLine(live: live)
            if let input = live.input, live.phase == .live {
                Text("收音：\(input)").font(.caption).foregroundStyle(Palette.faint)
            }
            if let notice = live.inputNotice {
                Banner(kind: .warning, text: notice, onClose: app.controller.clearInputNotice)
            }
            if live.voiceError { Banner(kind: .warning, text: String(localized: "部分声纹比对失败，可在会后核对姓名")) }
            if live.snapshot?.notices.contains(.speakerLimit) == true {
                Banner(kind: .warning, text: String(localized: "说话的人太多，超出部分可能分到已有的人名下，会后请核对"))
            }
        }
        .padding(16)
        .background(Palette.recordingSoft.opacity(live.phase == .live ? 1 : 0))
    }

    private func footer(_ live: LiveState) -> some View {
        VStack(spacing: 8) {
            if live.phase == .live {
                Button(role: .destructive) { confirmStop = true } label: {
                    Label("结束会议", systemImage: "stop.fill").font(.headline).frame(maxWidth: .infinity).frame(minHeight: 50)
                }
                .buttonStyle(.borderedProminent).tint(Palette.danger)
                Text("可以锁屏或切到后台，录音不会停。").font(.caption).foregroundStyle(Palette.faint)
            } else {
                if let pending = live.snapshot?.pendingTargets { Text("还剩 \(pending) 段").font(.footnote).foregroundStyle(Palette.muted) }
                if live.canSkipWait {
                    Button("不等了，先保存") { app.controller.skipWaiting() }.frame(minHeight: 44)
                    Text("已转写的部分会保存，这场会标为「转写不完整」。").font(.caption).foregroundStyle(Palette.faint)
                }
            }
        }
        .padding(16)
        .background(.bar)
    }
}

struct RecordingDot: View {
    @State private var on = false
    var body: some View {
        Circle().fill(Palette.recording).frame(width: 10, height: 10)
            .opacity(on ? 0.35 : 1)
            .animation(.easeInOut(duration: 0.8).repeatForever(autoreverses: true), value: on)
            .onAppear { on = true }
            .accessibilityLabel("正在录音")
    }
}

struct LiveLineRow: View {
    let line: Line
    let speaker: Speaker?
    let live: LiveState
    let onSpeaker: (Speaker) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                if let speaker {
                    Button { onSpeaker(speaker) } label: {
                        HStack(spacing: 6) {
                            Avatar(name: live.name(speaker), label: speaker.label, size: 22)
                            Text(live.name(speaker)).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.speaker(speaker.label))
                        }
                    }
                    .accessibilityHint("改名或合并")
                } else {
                    Text(line.partial ? String(localized: "正在听…") : MeetingReducer.unassigned).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.faint)
                }
                Text(clockText(line.start)).font(.caption.monospacedDigit()).foregroundStyle(Palette.faint)
            }
            if line.failed {
                Text("这段没有识别出来").font(.body).italic().foregroundStyle(Palette.faint)
            } else {
                Text(line.text).font(.body).foregroundStyle(line.partial ? Palette.muted : Palette.ink).textSelection(.enabled)
            }
        }
    }
}

/// 会中点说话人：改名（可同时存入声纹库）、和别人合并。
struct LiveSpeakerSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    let speaker: Speaker
    let live: LiveState
    @State private var name = ""
    @State private var register = false
    @State private var mergeTarget: Speaker?
    @State private var registering = false
    @State private var note: String?

    var body: some View {
        let others = (live.snapshot?.speakers ?? []).filter { $0.id != speaker.id }
        NavigationStack {
            Form {
                Section("名字") {
                    TextField("说话人\(speaker.label)", text: $name)
                    if settings.supportsVoices && settings.configured {
                        Toggle("同时存入声纹库，以后开会自动认出 TA", isOn: $register)
                        if register { Text("用 TA 在这场会里说的话注册，请先取得本人同意").font(.footnote).foregroundStyle(Palette.muted) }
                    }
                }
                if let note { Section { Banner(kind: .warning, text: note) }.listRowBackground(Color.clear).listRowInsets(EdgeInsets()) }
                if !others.isEmpty {
                    Section {
                        ForEach(others) { o in
                            Button { mergeTarget = o } label: { Text("和「\(live.name(o))」是同一个人") }
                        }
                    } header: { Text("合并") } footer: { Text("服务把一个人分成了两个时用。") }
                }
            }
            .navigationTitle(live.name(speaker)).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if registering { ProgressView() } else {
                        Button(register ? "保存并注册" : "保存") { Task { await save() } }
                            .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
            }
            .alert("把「\(live.name(speaker))」并到「\(mergeTarget.map(live.name) ?? "")」？",
                   isPresented: Binding(get: { mergeTarget != nil }, set: { if !$0 { mergeTarget = nil } })) {
                Button("合并", role: .destructive) {
                    if let t = mergeTarget { app.controller.merge(from: speaker.id, into: t.id) }
                    dismiss()
                }
                Button("取消", role: .cancel) {}
            } message: { Text("两人的话会合到「\(mergeTarget.map(live.name) ?? "")」名下，合并后不能撤销。") }
        }
        .presentationDetents([.medium, .large])
        .onAppear { name = live.names[speaker.id] ?? live.matchedNames[speaker.id] ?? (speaker.name ?? ""); register = settings.nameRegisters }
    }

    private func save() async {
        let n = name.trimmingCharacters(in: .whitespaces)
        app.controller.rename(speaker.id, n)
        settings.nameRegisters = register
        guard register, let api = Voiceprints(settings: settings) else { dismiss(); return }
        let clips = app.controller.registrationSamples(speaker.id)
        if clips.count < 3 { note = String(localized: "TA 说的话还不够（需要约 15 秒清晰的单人发言），名字已保存；会后可以在详情里再注册。"); register = false; return }
        registering = true
        defer { registering = false }
        do {
            let voice = try await api.register(name: n, clips: clips)
            settings.enlist(voice)
            dismiss()
        } catch {
            note = (error as? VoiceError)?.message ?? String(localized: "注册失败，请稍后在声纹库里重试")
        }
    }
}

/// 导入转写的进度页：按原速转写，显示进度和预计剩余时间。
struct ImportProgressView: View {
    @Environment(AppModel.self) private var app
    @State private var confirmStop = false

    var body: some View {
        let live = app.controller.state
        let total = live.total ?? 0
        let fraction = total > 0 ? min(1, live.elapsed / total) : 0
        let left = Int(((total - live.elapsed) / 60).rounded(.up))
        let lines = (live.snapshot?.lines ?? []).filter { !$0.partial && !$0.text.isEmpty }
        VStack(alignment: .leading, spacing: 16) {
            Text(live.phase == .live ? "正在导入转写" : "正在保存").font(.title2.weight(.semibold))
            Text(live.title).font(.subheadline).foregroundStyle(Palette.muted).lineLimit(2)
            ProgressView(value: fraction)
            HStack {
                Text("\(clockText(live.elapsed)) / \(clockText(total))").font(.footnote.monospacedDigit())
                Spacer()
                if live.phase == .live { Text(left <= 1 ? "还要不到 1 分钟" : "还要约 \(left) 分钟").font(.footnote).foregroundStyle(Palette.muted) }
            }
            StatusLine(live: live)
            if live.suspended {
                Banner(kind: .warning, text: String(localized: "App 在后台，转写已暂停；回到这里后会接着转写（5 分钟内回来不影响结果）。"))
            } else {
                Text("转写按录音原速进行。iOS 会暂停后台的 App，请让 4Hz 会议保持在前台，屏幕会保持常亮。")
                    .font(.footnote).foregroundStyle(Palette.faint)
            }
            if let plan = live.summaryPlan { Text("完成后用模板「\(plan)」生成总结").font(.footnote).foregroundStyle(Palette.muted) }
            Divider()
            Text("最近识别的话").font(.subheadline.weight(.semibold))
            ForEach(lines.suffix(4)) { l in
                Text(l.text).font(.subheadline).foregroundStyle(Palette.ink).lineLimit(3)
            }
            if lines.isEmpty { Text("说完一句后会出现在这里").font(.subheadline).foregroundStyle(Palette.faint) }
            Spacer()
            if live.phase == .live {
                Button("停止导入转写", role: .destructive) { confirmStop = true }.frame(maxWidth: .infinity, minHeight: 44)
            } else if live.canSkipWait {
                Button("不等了，先保存") { app.controller.skipWaiting() }.frame(maxWidth: .infinity, minHeight: 44)
            }
        }
        .padding(24)
        .alert("停止导入转写？", isPresented: $confirmStop) {
            Button("停止", role: .destructive) { app.controller.requestStop() }
            Button("继续转写", role: .cancel) {}
        } message: { Text("已转写的部分会保存，这场会标为「转写不完整」，之后可以在详情页重新转写。") }
    }
}

/// 确认导入：显示时长，选是否会后总结。
struct ImportSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    let pending: PendingImport
    let onOpenSettings: () -> Void
    @State private var title = ""
    @State private var summarize = false
    @State private var duration: Double?
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                Section("名称") { TextField("会议名称", text: $title) }
                Section {
                    if let duration {
                        Text("时长 \(clockText(duration)) · 转写约需 \(durationLabel(duration))")
                    } else if error == nil { ProgressView() }
                    if let error { Text(error).foregroundStyle(Palette.danger) }
                } footer: { Text("按录音原速转写，期间请让 App 保持在前台。") }
                Section {
                    if app.autoPlan != nil {
                        Toggle("完成后生成总结", isOn: $summarize)
                        if summarize { Text("会议文字会发给所选的大模型").font(.footnote).foregroundStyle(Palette.muted) }
                    } else {
                        Button("配置大模型后可以自动生成总结") { onOpenSettings() }
                    }
                }
            }
            .navigationTitle(pending.retranscribe ? "重新转写" : "导入录音").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("开始转写") { begin() }.disabled(duration == nil || !settings.configured)
                }
            }
        }
        .onAppear {
            title = pending.title
            summarize = app.autoPlan != nil && (settings.summaryAuto || !pending.retranscribe)
            do { duration = try FileSource(url: pending.url).totalSeconds } catch {
                switch error as? AudioFailure {
                case .tooLong: self.error = String(localized: "录音超过 4 小时，请先剪短再导入")
                case .tooShort: self.error = String(localized: "录音太短（不到 1 秒），换一个文件试试")
                default: self.error = String(localized: "这个文件读不出来，换一个试试")
                }
            }
            if let d = duration, d > 3 * 3600 { error = String(localized: "当前服务单次最多转写 3 小时，请分段后导入。"); duration = nil }
        }
    }

    private func begin() {
        let url = pending.url, temp = !pending.retranscribe
        app.controller.start(imported: true, title: title.trimmingCharacters(in: .whitespaces), summaryPlan: summarize ? app.autoPlan?.0.name : nil) {
            let source = try FileSource(url: url)
            if temp { DispatchQueue.global().asyncAfter(deadline: .now() + 2) { try? FileManager.default.removeItem(at: url) } }
            return source
        }
        dismiss()
    }
}
