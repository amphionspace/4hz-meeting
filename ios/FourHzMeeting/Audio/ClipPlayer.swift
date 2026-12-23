import AVFoundation
import Observation

/// 会议录音的播放：整段播放、拖动，以及「只播放这一句」（播到句尾自动停）。
@Observable final class ClipPlayer {
    private(set) var playing = false
    private(set) var position = 0.0
    private(set) var duration = 0.0
    /// 正在单句播放的那一句（行号），播完清空。
    private(set) var clipLine: Int?
    private(set) var failed = false

    @ObservationIgnored private var player: AVAudioPlayer?
    @ObservationIgnored private var stopAt: Double?
    @ObservationIgnored private var timer: Timer?

    func load(_ url: URL) {
        guard player == nil else { return }
        do {
            player = try AVAudioPlayer(contentsOf: url)
            player?.prepareToPlay()
            duration = player?.duration ?? 0
        } catch { failed = true }
    }

    private func activate() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    func toggle() {
        guard let player else { return }
        if playing { pause() } else { stopAt = nil; clipLine = nil; activate(); player.play(); playing = true; tick() }
    }

    func pause() {
        player?.pause(); playing = false; timer?.invalidate(); timer = nil
        if let p = player?.currentTime { position = p }
    }

    func seek(_ seconds: Double) {
        guard let player else { return }
        player.currentTime = max(0, min(seconds, duration))
        position = player.currentTime
    }

    /// 只播放这一句：从 [segment.start] 播到 [segment.end]。
    func playClip(_ segment: TranscriptSearch.Segment, line: Int) {
        guard let player else { return }
        activate()
        player.currentTime = segment.start
        stopAt = segment.end
        clipLine = line
        player.play(); playing = true
        tick()
    }

    private func tick() {
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { [weak self] _ in
            guard let self, let player = self.player else { return }
            self.position = player.currentTime
            if let stopAt = self.stopAt, player.currentTime >= stopAt { self.pause(); self.stopAt = nil; self.clipLine = nil }
            if !player.isPlaying && self.playing { self.playing = false; self.clipLine = nil; self.timer?.invalidate() }
        }
    }

    func stop() {
        pause(); player = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}
