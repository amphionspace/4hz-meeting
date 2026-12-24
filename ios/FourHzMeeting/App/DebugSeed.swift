#if DEBUG
import Foundation

/// 仅调试包：启动参数 `-seedDemo YES` 写入两场示例会议（带静音录音、按人分开的文字和一份总结），便于模拟器验收页面。
/// 每次启动按当前语言重写这两场；正式包不包含这段代码。
enum DebugSeed {
    static func run(_ store: MeetingStore) {
        guard UserDefaults.standard.bool(forKey: "seedDemo") else { return }
        let en = AppLanguage.current == .en
        let a = SavedSpeaker(id: "s1", label: 1, name: en ? "Alex" : "王敏")
        let b = SavedSpeaker(id: "s2", label: 2, name: "")
        let lines: [(String, Double, Double, String, String)] = [
            ("s1", 0, 6, "今天的会议主要讨论下周的工作安排和分工。", "Today we'll go over next week's schedule and who does what."),
            ("s2", 6, 13, "我负责的部分已经完成了一大半，周五前可以提交。", "My part is more than half done, and I can hand it in by Friday."),
            ("s1", 13, 19, "好的，测试环境的部署也请周四之前准备好。", "Great. Please also have the test environment ready before Thursday."),
            ("s2", 19, 26, "没问题，如果有问题我们会后再单独沟通一下细节。", "No problem. If anything comes up, we'll sort out the details after the meeting."),
        ]
        let m = Meeting(id: "demo-1", title: en ? "Weekly sync" : "产品周例会", createdAt: Date().addingTimeInterval(-3600),
                        durationSeconds: 26, status: .complete, reason: nil, imported: false, speakers: [a, b],
                        lines: lines.map { SavedLine(speakerId: $0.0, start: $0.1, end: $0.2, text: en ? $0.4 : $0.3) })
        let m2 = Meeting(id: "demo-2", title: en ? "Customer call" : "客户电话回访", createdAt: Date().addingTimeInterval(-86400 * 2),
                         durationSeconds: 1830, status: .incomplete, reason: .network, imported: true, speakers: [b],
                         lines: [SavedLine(speakerId: "s2", start: 0, end: 5, text: en ? "Let's confirm the delivery date first." : "我们先确认一下交付时间。")])
        for meeting in [m, m2] {
            try? store.save(meeting)
            writeSilence(store.audio(meeting.id), seconds: min(meeting.durationSeconds, 30))
        }
        let summary = en
            ? "## Key points\n- Next week's schedule and owners were agreed.\n\n## Action items\n- Speaker 2: hand in their part by Friday.\n- Prepare the test environment before Thursday."
            : "## 要点\n- 确定了下周的工作安排和分工。\n\n## 待办\n- 说话人 2：周五前提交负责的部分。\n- 周四前准备好测试环境。"
        for s in store.summaries("demo-1") { try? store.deleteSummary("demo-1", s.id) }
        try? store.addSummary("demo-1", MeetingSummary(id: "demo-sum", templateName: Templates.builtIn[0].name, modelName: "DeepSeek",
                                                        text: summary, createdAt: Date(), auto: true))
    }

    /// 16 kHz 单声道 16 位静音 WAV。
    private static func writeSilence(_ url: URL, seconds: Double) {
        let n = Int(seconds * 16000) * 2
        var d = Data()
        func u32(_ v: Int) { var x = UInt32(v).littleEndian; d.append(Data(bytes: &x, count: 4)) }
        func u16(_ v: Int) { var x = UInt16(v).littleEndian; d.append(Data(bytes: &x, count: 2)) }
        d.append(Data("RIFF".utf8)); u32(36 + n); d.append(Data("WAVEfmt ".utf8)); u32(16); u16(1); u16(1); u32(16000); u32(32000); u16(2); u16(16)
        d.append(Data("data".utf8)); u32(n); d.append(Data(count: n))
        try? d.write(to: url)
    }
}
#endif
