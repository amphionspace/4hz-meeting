package ai.fourhz.meeting.summary

import ai.fourhz.meeting.MeetingApp
import ai.fourhz.meeting.R
import ai.fourhz.meeting.i18n.Lang
import ai.fourhz.meeting.i18n.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/** 某场会议正在生成或刚失败的总结。 */
data class SummaryJob(val templateName: String, val modelName: String, val step: String? = null, val error: String? = null, val running: Boolean = true)

/**
 * 生成总结：会后自动触发或在详情页手动触发，在后台跑，结果写进会议目录的 summaries.json。
 * 同一场会同一时间只跑一份；界面读 [jobs] 显示进度和失败原因。
 */
object SummaryJobs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _jobs = MutableStateFlow<Map<String, SummaryJob>>(emptyMap())
    val jobs: StateFlow<Map<String, SummaryJob>> = _jobs

    private fun update(id: String, job: SummaryJob?) = synchronized(this) { _jobs.value = if (job == null) _jobs.value - id else _jobs.value + (id to job) }
    fun dismiss(id: String) = update(id, null)
    fun running(id: String) = _jobs.value[id]?.running == true

    fun start(app: MeetingApp, meetingId: String, template: SummaryTemplate, model: LlmModel, auto: Boolean = false) {
        if (running(meetingId)) return
        update(meetingId, SummaryJob(template.name, model.name))
        scope.launch {
            try {
                val meeting = app.store.load(meetingId) ?: throw LlmException(tr(R.string.summary_job_deleted))
                val transcript = SummaryPrompt.transcript(meeting)
                if (transcript.isBlank()) throw LlmException(tr(R.string.summary_job_empty))
                val parts = SummaryPrompt.chunks(transcript)
                val glossary = app.settings.hotwords
                val body = if (parts.size == 1) parts[0] else parts.mapIndexed { i, part ->
                    update(meetingId, SummaryJob(template.name, model.name, step = tr(R.string.summary_job_step_part, i + 1, parts.size)))
                    Lang.pick("### 第 ${i + 1} 段\n", "### Part ${i + 1}\n") + LlmClient.chat(model, SummaryPrompt.SYSTEM, SummaryPrompt.condense(meeting, i, parts.size, part, glossary))
                }.joinToString("\n\n")
                if (parts.size > 1) update(meetingId, SummaryJob(template.name, model.name, step = tr(R.string.summary_job_step_merge)))
                val text = LlmClient.chat(model, SummaryPrompt.SYSTEM, SummaryPrompt.final(meeting, template, body, condensed = parts.size > 1, glossary = glossary))
                if (app.store.load(meetingId) == null) throw LlmException(tr(R.string.summary_job_deleted))
                app.store.addSummary(meetingId, MeetingSummary(UUID.randomUUID().toString(), template.name, model.name, text, System.currentTimeMillis(), auto))
                update(meetingId, null)
            } catch (e: LlmException) {
                update(meetingId, SummaryJob(template.name, model.name, error = e.userMessage, running = false))
            } catch (e: Exception) {
                update(meetingId, SummaryJob(template.name, model.name, error = tr(R.string.summary_job_failed), running = false))
            }
        }
    }
}
