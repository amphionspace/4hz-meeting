package ai.fourhz.meeting.data

import java.net.URI

object StreamEndpoint {
    private const val PATH = "/v1/multi-speaker-separation/realtime"
    private val voiceRoots = mapOf(
        "wss://solution.preview.fourhz.cn$PATH" to "https://api.preview.fourhz.cn/v1/",
        "wss://solution.test.fourhz.cn$PATH" to "https://api.test.fourhz.cn/v1/",
        "wss://solution.fourhz.cn$PATH" to "https://api.fourhz.cn/v1/",
    )
    private val official = voiceRoots.keys + "wss://playground.amphion.top/speaker-enroll/v1/stream"

    fun voiceRoot(streamUrl: String) = voiceRoots[streamUrl]

    fun resolve(saved: String?, default: String, explicit: Boolean = false): String = when {
        saved.isNullOrBlank() -> default
        explicit && saved in voiceRoots -> saved
        saved in official -> default
        else -> saved
    }

    fun allowed(url: String, default: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "wss" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.fragment == null && resolve(url, default, explicit = true) == url
    }.getOrDefault(false)

    fun realtime(url: String) = runCatching { URI(url).path.trimEnd('/').endsWith(PATH) }.getOrDefault(false)
}
