import Foundation
import Observation
import UIKit

/// 某场会议正在生成或刚失败的总结。
struct SummaryJob: Equatable {
    let templateName: String
    let modelName: String
    var step: String?
    var error: String?
    var running = true
}

/// App 级别的对象：设置、会议存储、会议进行中的控制器、后台生成的总结。
@Observable final class AppModel {
    let settings: Settings
    let store: MeetingStore
    let controller: MeetingController
    /// 会议 id → 正在生成或失败的总结。
    private(set) var jobs: [String: SummaryJob] = [:]
    /// 会议列表要刷新时加一。
    var revision = 0
    /// 上次意外退出时找回的会议数。
    var recovered = 0

    init(settings: Settings = Settings(), store: MeetingStore = MeetingStore()) {
        self.settings = settings
        self.store = store
        self.controller = MeetingController(settings: settings, store: store)
        #if DEBUG
        DebugSeed.run(store)
        #endif
        recovered = store.recoverInterrupted().count
        controller.onSaved = { [weak self] id, plan in
            guard let self else { return }
            self.revision += 1
            if plan != nil { self.startAutoSummary(id) }
        }
    }

    // MARK: 会议总结

    func runningSummary(_ id: String) -> Bool { jobs[id]?.running == true }
    func dismissJob(_ id: String) { jobs[id] = nil }

    /// 会后自动总结用的模板和模型（设置里打开了、也配好了模型才有）。
    var autoPlan: (SummaryTemplate, LlmModel)? {
        guard let model = settings.models.first(where: { $0.id == settings.summaryModelId }) ?? settings.models.first else { return nil }
        let template = settings.templates.first { $0.id == settings.summaryTemplateId } ?? Templates.builtIn[0]
        return (template, model)
    }

    private func startAutoSummary(_ id: String) {
        guard let (template, model) = autoPlan, let m = store.load(id), !m.lines.isEmpty else { return }
        summarize(id, template: template, model: model, auto: true)
    }

    func summarize(_ id: String, template: SummaryTemplate, model: LlmModel, auto: Bool = false) {
        if runningSummary(id) { return }
        jobs[id] = SummaryJob(templateName: template.name, modelName: model.name)
        let glossary = settings.hotwords
        // 总结用界面语言写：提示词和整理出的文字整次请求保持同一种语言
        let lang = AppLanguage.current
        let store = self.store
        // 切到后台时多要一点时间把这次请求做完
        let bg = UIApplication.shared.beginBackgroundTask(withName: "summary")
        Task { @MainActor in
            defer { UIApplication.shared.endBackgroundTask(bg) }
            do {
                guard let meeting = store.load(id) else { throw LlmError(message: String(localized: "这场会议已经删除")) }
                let transcript = SummaryPrompt.transcript(meeting, lang: lang)
                if transcript.isEmpty { throw LlmError(message: String(localized: "这场会议没有文字，没法总结")) }
                let parts = SummaryPrompt.chunks(transcript)
                var body = parts[0]
                if parts.count > 1 {
                    var out: [String] = []
                    for (i, part) in parts.enumerated() {
                        jobs[id]?.step = String(localized: "长会议分段整理 \(i + 1)/\(parts.count)")
                        let text = try await LlmClient.chat(model, system: SummaryPrompt.system(lang),
                                                            user: SummaryPrompt.condense(meeting, i, parts.count, part, glossary: glossary, lang: lang))
                        out.append(lang.pick("### 第 \(i + 1) 段\n", "### Part \(i + 1)\n") + text)
                    }
                    body = out.joined(separator: "\n\n")
                    jobs[id]?.step = String(localized: "合并成总结")
                }
                let text = try await LlmClient.chat(model, system: SummaryPrompt.system(lang),
                                                    user: SummaryPrompt.final(meeting, template, body, condensed: parts.count > 1, glossary: glossary, lang: lang))
                guard store.load(id) != nil else { throw LlmError(message: String(localized: "这场会议已经删除")) }
                try store.addSummary(id, MeetingSummary(id: UUID().uuidString, templateName: template.name, modelName: model.name,
                                                        text: text, createdAt: Date(), auto: auto))
                jobs[id] = nil
                revision += 1
            } catch let e as LlmError {
                jobs[id] = SummaryJob(templateName: template.name, modelName: model.name, error: e.message, running: false)
            } catch {
                jobs[id] = SummaryJob(templateName: template.name, modelName: model.name, error: String(localized: "生成总结失败，请再试一次"), running: false)
            }
        }
    }

    /// 清空本机数据：会议、声纹识别名单、设置和钥匙串里的密钥。
    func clearAll() {
        store.clearAll()
        settings.reset()
        jobs = [:]
        revision += 1
    }
}
