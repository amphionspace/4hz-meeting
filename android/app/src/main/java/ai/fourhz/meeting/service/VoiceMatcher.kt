package ai.fourhz.meeting.service

import ai.fourhz.meeting.audio.VoiceSample
import ai.fourhz.meeting.data.SavedLine
import ai.fourhz.meeting.data.Voiceprints
import ai.fourhz.meeting.stream.MeetingSnapshot
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** 同一人的参考音频逐步变长。只提交足够长的片段，未命中时允许更长的样本再试。 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class VoiceMatcher(
    private val api: Voiceprints,
    private val selected: Map<String, String>,
    private val report: (String, String?, Boolean) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(3))
    private val jobs = mutableMapOf<String, Job>()
    private val lengths = mutableMapOf<String, Int>()
    private val matched = ConcurrentHashMap.newKeySet<String>()
    private var finishing = false

    @Synchronized fun offer(id: String, encoded: String) {
        if (finishing || id in matched || encoded.isBlank()) return
        val previous = jobs[id]
        val sample = VoiceSample.reference(encoded, 3) ?: return
        val length = lengths[id] ?: 0
        if (length > 0 && sample.size < length + 32000) return
        lengths[id] = sample.size
        jobs[id] = scope.launch {
            previous?.join()
            if (id !in matched) identify(id, sample)
        }
    }

    private suspend fun identify(id: String, sample: ByteArray) {
        val result = runCatching { api.identify(sample, selected) }
        currentCoroutineContext().ensureActive()
        if (result.getOrNull() != null) matched.add(id)
        report(id, result.getOrNull(), result.isFailure)
    }

    /** [offset]：录音文件比服务时间多出的开头秒数（见 MeetingController.audioOffset）。 */
    fun finish(audio: File, snapshot: MeetingSnapshot, skip: Boolean, offset: Double = 0.0) {
        try {
            if (skip) return
            val pending = synchronized(this) {
                finishing = true
                val lines = snapshot.lines.filter { !it.failed && !it.partial && !it.preliminary }
                    .map { SavedLine(it.speakerId.orEmpty(), it.start + offset, it.end + offset, it.text) }
                for (sp in snapshot.speakers) {
                    if (sp.id in jobs) continue
                    jobs[sp.id] = scope.launch {
                        val sample = runCatching { VoiceSample.meeting(audio, lines, sp.id, 3) }.getOrNull()
                        if (sample != null) identify(sp.id, sample)
                    }
                }
                jobs.values.toList()
            }
            runBlocking { withTimeoutOrNull(8000) { pending.joinAll() } }
        } finally {
            scope.cancel()
        }
    }
}
