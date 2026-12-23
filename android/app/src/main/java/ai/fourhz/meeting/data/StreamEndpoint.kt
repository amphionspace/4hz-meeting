package ai.fourhz.meeting.data

import java.net.URI

object StreamEndpoint {
    private const val PATH = "/v1/multi-speaker-separation/realtime"
    private val voiceRoots = mapOf(
        "wss://solution.preview.fourhz.cn$PATH" to "https://api.preview.fourhz.cn/v1/",
        "wss://solution.test.fourhz.cn$PATH" to "https://api.test.fourhz.cn/v1/",
        "wss://solution.fourhz.cn$PATH" to "https://api.fourhz.cn/v1/",
        "wss://solution.fourhz.ai$PATH" to "https://api.fourhz.ai/v1/",
    )

    fun voiceRoot(streamUrl: String) = voiceRoots[streamUrl]

    /** 自定义地址只收 wss://，不带用户信息和片段。 */
    fun allowed(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "wss" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null
    }.getOrDefault(false)

    fun realtime(url: String) = runCatching { URI(url).path.trimEnd('/').endsWith(PATH) }.getOrDefault(false)
}
