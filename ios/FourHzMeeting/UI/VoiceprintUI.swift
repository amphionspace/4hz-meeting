import AVFoundation
import SwiftUI

/// 会后给说话人起名：可以同时用 TA 在这场会里的话注册声纹（存入声纹库、加进识别名单）。
struct SpeakerNameSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(Settings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    let meeting: Meeting
    let speaker: SavedSpeaker
    let onSaved: (Meeting, String?) -> Void
    @State private var name = ""
    @State private var register = false
    @State private var working = false
    @State private var error: String?
    @State private var recording = false

    private var canRegister: Bool { settings.supportsVoices && settings.configured }

    var body: some View {
        NavigationStack {
            Form {
                Section("名字") { TextField("说话人\(speaker.label)", text: $name) }
                if canRegister {
                    Section {
                        Toggle("同时存入声纹库，以后开会自动认出 TA", isOn: $register)
                    } footer: { Text("用 TA 在这场会里说的话注册，请先取得本人同意。") }
                }
                if let error {
                    Section { Banner(kind: .error, text: error, action: ("改为现场录音", { recording = true })) }
                        .listRowBackground(Color.clear).listRowInsets(EdgeInsets())
                }
            }
            .navigationTitle("给说话人起名").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() }.disabled(working) }
                ToolbarItem(placement: .confirmationAction) {
                    if working { ProgressView() } else {
                        Button(register ? "保存并注册" : "保存") { Task { await save() } }
                            .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
            }
            .sheet(isPresented: $recording) {
                RegisterVoiceSheet(initialName: name) { voice in
                    let m = rename()
                    onSaved(m, enlistNote(voice))
                    dismiss()
                }
            }
        }
        .interactiveDismissDisabled(working)
        .onAppear { name = speaker.name.hasPrefix("说话人") ? "" : speaker.name; register = canRegister && settings.nameRegisters }
    }

    @discardableResult private func rename() -> Meeting {
        var m = app.store.load(meeting.id) ?? meeting
        let n = name.trimmingCharacters(in: .whitespaces)
        if let i = m.speakers.firstIndex(where: { $0.id == speaker.id }) { m.speakers[i].name = n }
        try? app.store.save(m)
        return m
    }

    private func enlistNote(_ voice: Voiceprint) -> String {
        settings.enlist(voice) ? String(localized: "「\(voice.name)」已存入声纹库，以后开会会自动认出 TA")
                               : String(localized: "「\(voice.name)」已存入声纹库；识别名单已满 \(Voiceprints.max) 人，到声纹管理里调整后才会自动认出")
    }

    private func save() async {
        let n = name.trimmingCharacters(in: .whitespaces)
        settings.nameRegisters = register
        if !register { onSaved(rename(), nil); dismiss(); return }
        guard let api = Voiceprints(settings: settings) else { return }
        working = true; error = nil
        defer { working = false }
        do {
            if try await api.list().contains(where: { $0.name == n }) {
                error = String(localized: "声纹库里已经有「\(n)」了。换个名字，或先到声纹管理里删掉旧的"); return
            }
            var clips = VoiceSample.meeting(audio: app.store.audio(meeting.id), lines: meeting.lines, speaker: speaker.id, maxSeconds: 18)
                .map(VoiceSample.split) ?? []
            if clips.count < 3, let ref = app.store.enrollments(meeting.id)[speaker.id], let wav = VoiceSample.reference(ref, minSeconds: 15) {
                clips = VoiceSample.split(wav)
            }
            if clips.count < 3 { error = String(localized: "TA 在这场会里清晰的单人发言不够 15 秒，没法注册。可以改为现场录一段。"); return }
            let voice = try await api.register(name: n, clips: clips)
            let m = rename()
            onSaved(m, enlistNote(voice))
            dismiss()
        } catch {
            self.error = (error as? VoiceError)?.message ?? String(localized: "注册失败，请稍后重试")
        }
    }
}

/// 声纹管理：声纹库列表、哪些人参与自动识别、注册、改名、删除。
struct VoiceLibraryView: View {
    @Environment(Settings.self) private var settings
    @State private var voices: [Voiceprint] = []
    @State private var loading = true
    @State private var error: String?
    @State private var registering = false
    @State private var renaming: Voiceprint?
    @State private var deleting: Voiceprint?

    var body: some View {
        List {
            Section {
                Text("注册过的人，开会和导入时会自动认出来，显示 TA 的名字。注册前请先取得本人同意。")
                    .font(.subheadline).foregroundStyle(Palette.muted)
                Button { registering = true } label: { Label("注册声纹", systemImage: "plus") }
            }
            if let error {
                Banner(kind: .error, text: error, action: ("重试", { Task { await load() } }))
                    .listRowBackground(Color.clear).listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
            }
            if loading && voices.isEmpty {
                HStack { ProgressView(); Text("正在读取声纹库…").foregroundStyle(Palette.muted) }
            } else if voices.isEmpty && error == nil {
                Text("声纹库是空的。点「注册声纹」录三段话，或在会议详情里给说话人起名时勾选「存入声纹库」。")
                    .font(.subheadline).foregroundStyle(Palette.muted)
            } else if !voices.isEmpty {
                Section {
                    ForEach(voices) { v in row(v) }
                } header: {
                    Text("声纹库 · \(voices.count) 人 · 自动识别 \(settings.voiceSelection.count) / \(Voiceprints.max) 人")
                }
            }
        }
        .navigationTitle("声纹管理")
        .refreshable { await load() }
        .task { await load() }
        .sheet(isPresented: $registering) { RegisterVoiceSheet(initialName: "") { v in settings.enlist(v); Task { await load() } } }
        .sheet(item: $renaming) { v in
            RenameSheet(title: "改名", initial: v.name) { name in
                Task {
                    guard let api = Voiceprints(settings: settings) else { return }
                    do {
                        var u = v; u.name = name
                        try await api.rename(u)
                        if settings.voiceSelection[v.id] != nil { settings.voiceSelection[v.id] = name }
                        await load()
                    } catch { self.error = (error as? VoiceError)?.message ?? String(localized: "改名失败，请重试") }
                }
            }
        }
        .alert("删除「\(deleting?.name ?? "")」的声纹？", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), presenting: deleting) { v in
            Button("删除声纹", role: .destructive) {
                Task {
                    guard let api = Voiceprints(settings: settings) else { return }
                    do { try await api.delete(v.id); settings.voiceSelection[v.id] = nil; await load() }
                    catch { self.error = (error as? VoiceError)?.message ?? String(localized: "删除失败，请重试") }
                }
            }
            Button("取消", role: .cancel) {}
        } message: { _ in Text("删除后开会时不会再认出 TA，已保存会议里的名字不受影响。") }
    }

    @ViewBuilder private func row(_ v: Voiceprint) -> some View {
        let on = settings.voiceSelection[v.id] != nil
        let full = !on && settings.voiceSelection.count >= Voiceprints.max
        HStack(spacing: 12) {
            Avatar(name: v.name, label: nil, size: 34).overlay(Circle().fill(v.usable ? Palette.brand : Palette.faint).opacity(0.0001))
            VStack(alignment: .leading, spacing: 2) {
                Text(v.name).lineLimit(1)
                if !v.usable {
                    Text("样本不完整，认不出来。请删除后重新注册").font(.caption).foregroundStyle(Palette.danger)
                } else {
                    Text(on ? "开会时自动认出" : full ? "识别名单已满 \(Voiceprints.max) 人，先关掉一位" : "不参与识别")
                        .font(.caption).foregroundStyle(on ? Palette.ok : Palette.muted)
                }
            }
            Spacer()
            if v.usable {
                Toggle("自动认出\(v.name)", isOn: Binding(get: { on }, set: { if $0 { settings.enlist(v) } else { settings.voiceSelection[v.id] = nil } }))
                    .labelsHidden().disabled(full)
            }
        }
        .swipeActions {
            Button("删除", role: .destructive) { deleting = v }
            Button("改名") { renaming = v }.tint(Palette.brand)
        }
        .contextMenu {
            Button { renaming = v } label: { Label("改名", systemImage: "pencil") }
            Button(role: .destructive) { deleting = v } label: { Label("删除声纹", systemImage: "trash") }
        }
    }

    private func load() async {
        guard let api = Voiceprints(settings: settings) else { error = String(localized: "当前服务不支持声纹库"); loading = false; return }
        loading = true
        do {
            voices = try await api.list()
            error = nil
            // 声纹库里已经没有的，从识别名单去掉
            let ids = Set(voices.map(\.id))
            for id in settings.voiceSelection.keys where !ids.contains(id) { settings.voiceSelection[id] = nil }
        } catch { self.error = (error as? VoiceError)?.message ?? String(localized: "读取声纹库失败，请重试") }
        loading = false
    }
}

/// 注册声纹：连续录三段话（约 18 秒），可暂停、提前完成、放弃；每段可试听、删除后补录。
struct RegisterVoiceSheet: View {
    @Environment(Settings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    let initialName: String
    let onRegistered: (Voiceprint) -> Void

    @State private var name = ""
    @State private var clips: [Data] = []
    @State private var control: VoiceSample.Control?
    @State private var paused = false
    @State private var seconds = 0.0
    @State private var level: Float = 0
    @State private var notice: String?
    @State private var error: String?
    @State private var submitting = false
    @State private var player: AVAudioPlayer?
    @State private var playingIndex: Int?

    private static let prompts = [
        String(localized: "今天的会议主要讨论下周的工作安排和分工。"),
        String(localized: "我负责的部分已经完成了一大半，周五前可以提交。"),
        String(localized: "如果有问题，我们会后再单独沟通一下细节。"),
    ]

    private var need: Int { 3 - clips.count }
    private var recording: Bool { control != nil }

    var body: some View {
        NavigationStack {
            Form {
                Section("名字") { TextField("姓名", text: $name).disabled(recording || submitting) }
                Section {
                    if recording { recordingPanel } else {
                        ClipProgress(done: clips.count)
                        if need > 0 {
                            Button { begin() } label: {
                                Label(clips.isEmpty ? "开始录音" : "继续录剩下 \(need) 段", systemImage: "mic.fill").frame(maxWidth: .infinity).frame(minHeight: 44)
                            }
                            .buttonStyle(.borderedProminent)
                        }
                    }
                } header: { Text("录三段话，每段约 6 秒") } footer: {
                    if !recording { Text("在安静的地方，用平时说话的音量照着提示读。") }
                }
                if !clips.isEmpty && !recording {
                    Section("已录好") {
                        ForEach(Array(clips.enumerated()), id: \.offset) { i, clip in
                            HStack {
                                Image(systemName: "checkmark.circle.fill").foregroundStyle(Palette.ok)
                                Text("第 \(i + 1) 段 · \(Int(Double(clip.count - 44) / 32000)) 秒")
                                Spacer()
                                Button(playingIndex == i ? "停止" : "试听") { toggle(i) }.buttonStyle(.borderless)
                                Button("删除", role: .destructive) { player?.stop(); playingIndex = nil; clips.remove(at: i); notice = nil }.buttonStyle(.borderless)
                            }
                        }
                    }
                }
                if let notice { Section { Banner(kind: clips.count == 3 ? .ok : .info, text: notice) }.listRowBackground(Color.clear).listRowInsets(EdgeInsets()) }
                if let error { Section { Banner(kind: .error, text: error) }.listRowBackground(Color.clear).listRowInsets(EdgeInsets()) }
            }
            .navigationTitle("注册声纹").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { player?.stop(); dismiss() }.disabled(recording || submitting) }
                ToolbarItem(placement: .confirmationAction) {
                    if submitting { ProgressView() } else {
                        Button("注册") { Task { await submit() } }
                            .disabled(clips.count < 3 || name.trimmingCharacters(in: .whitespaces).isEmpty || recording)
                    }
                }
            }
        }
        .interactiveDismissDisabled(recording || submitting)
        .onAppear { name = initialName }
    }

    private var recordingPanel: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                if paused { Image(systemName: "pause.circle.fill").foregroundStyle(Palette.muted) } else { RecordingDot() }
                Text(paused ? "已暂停" : "正在录音").font(.subheadline.weight(.semibold)).foregroundStyle(paused ? Palette.muted : Palette.recordingInk)
                Spacer()
                Text("\(clockText(seconds)) / \(clockText(Double(need * 6)))").font(.subheadline.monospacedDigit())
            }
            ProgressView(value: Double(level)).tint(Palette.ok).accessibilityLabel("音量")
            if !paused && level < 0.35 && seconds > 1 { Text("声音有点小，请靠近手机说话").font(.caption).foregroundStyle(Palette.recordingInk) }
            Text(Self.prompts[min(clips.count + Int(seconds / 6), 2)]).font(.title3).foregroundStyle(Palette.ink)
                .padding(12).frame(maxWidth: .infinity, alignment: .leading).background(Palette.page, in: RoundedRectangle(cornerRadius: 12))
            HStack(spacing: 12) {
                Button(paused ? "继续" : "暂停") { paused.toggle(); control?.paused = paused }
                    .buttonStyle(.bordered).frame(maxWidth: .infinity)
                Button("完成") { control?.finish = true }
                    .buttonStyle(.borderedProminent).frame(maxWidth: .infinity).disabled(seconds < 5)
            }
            HStack {
                Text(seconds < 5 ? "至少录 5 秒才能保存" : "「完成」保存已录的整段").font(.caption).foregroundStyle(Palette.faint)
                Spacer()
                Button("放弃这次录音", role: .destructive) { control?.cancel = true }.font(.caption).buttonStyle(.borderless)
            }
        }
        .padding(.vertical, 4)
    }

    private func begin() {
        error = nil; notice = nil; seconds = 0; level = 0; paused = false
        switch AVAudioApplication.shared.recordPermission {
        case .granted: break
        case .denied: error = String(localized: "没有麦克风权限。请在系统设置里允许「4Hz 会议」使用麦克风"); return
        default:
            AVAudioApplication.requestRecordPermission { ok in DispatchQueue.main.async { if ok { begin() } else { error = String(localized: "没有麦克风权限。请在系统设置里允许「4Hz 会议」使用麦克风") } } }
            return
        }
        let c = VoiceSample.Control()
        control = c
        let need = self.need
        Thread {
            let result: Result<[Data], Error> = Result {
                let mic = try MicSource()
                return try VoiceSample.record(mic, need: need, control: c) { s, l in DispatchQueue.main.async { seconds = s; level = l } }
            }
            DispatchQueue.main.async {
                control = nil
                switch result {
                case .success(let got) where c.cancel || got.isEmpty: notice = String(localized: "已取消，这次没有保存")
                case .success(let got):
                    clips += got.prefix(3 - clips.count)
                    notice = clips.count == 3 ? String(localized: "三段都录好了，可以试听后点「注册」") : String(localized: "已保存 \(got.count) 段，还差 \(3 - clips.count) 段")
                case .failure(let e): error = (e as? VoiceError)?.message ?? (e is AudioFailure ? String(localized: "麦克风正被其他应用使用，关掉它再试一次") : String(localized: "录音失败，请再试一次"))
                }
            }
        }.start()
    }

    private func toggle(_ i: Int) {
        if playingIndex == i { player?.stop(); playingIndex = nil; return }
        try? AVAudioSession.sharedInstance().setCategory(.playback)
        try? AVAudioSession.sharedInstance().setActive(true)
        player = try? AVAudioPlayer(data: clips[i])
        player?.play()
        playingIndex = i
        let d = player?.duration ?? 0
        DispatchQueue.main.asyncAfter(deadline: .now() + d) { if playingIndex == i { playingIndex = nil } }
    }

    private func submit() async {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard let api = Voiceprints(settings: settings) else { return }
        submitting = true; error = nil
        defer { submitting = false }
        do {
            if try await api.list().contains(where: { $0.name == n }) {
                error = String(localized: "声纹库里已经有「\(n)」了。换个名字，或先删掉旧的"); return
            }
            let voice = try await api.register(name: n, clips: clips)
            onRegistered(voice)
            dismiss()
        } catch { self.error = (error as? VoiceError)?.message ?? String(localized: "注册失败，请重试") }
    }
}

struct ClipProgress: View {
    let done: Int
    var body: some View {
        HStack(spacing: 6) {
            ForEach(0..<3, id: \.self) { i in
                Capsule().fill(i < done ? Palette.ok : Palette.border).frame(height: 6)
            }
            Text("\(done)/3").font(.caption.monospacedDigit()).foregroundStyle(Palette.muted)
        }
        .accessibilityElement().accessibilityLabel("已录 \(done) 段，共 3 段")
    }
}
