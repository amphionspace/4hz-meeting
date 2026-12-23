package ai.fourhz.meeting

import ai.fourhz.meeting.data.Region
import ai.fourhz.meeting.data.StreamEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionTest {
    private val cn = "wss://solution.fourhz.cn/v1/multi-speaker-separation/realtime"
    private val global = "wss://solution.fourhz.ai/v1/multi-speaker-separation/realtime"
    private val preview = "wss://solution.preview.fourhz.cn/v1/multi-speaker-separation/realtime"

    @Test fun upgradeKeepsDefaultConnectionInMainlandChina() {
        assertEquals(Region.CN, Region.legacy(null, false, cn, global))
        assertEquals(Region.CN, Region.legacy(cn, false, cn, global))
        // 老版本没明确改过地址、只是随旧环境存下的官方地址，跟随构建默认
        assertEquals(Region.CN, Region.legacy(preview, false, cn, global))
    }

    @Test fun upgradeKeepsExplicitOrSelfHostedAddressAsCustom() {
        assertEquals(Region.CUSTOM, Region.legacy(preview, true, cn, global))
        assertEquals(Region.CUSTOM, Region.legacy("wss://asr.example.com/v1/multi-speaker-separation/realtime", true, cn, global))
        assertEquals(Region.GLOBAL, Region.legacy(global, true, cn, global))
    }

    @Test fun firstInstallPicksRegionFromSystemLanguage() {
        assertEquals(Region.CN, Region.initial("zh", "CN", hasGlobal = true))
        assertEquals(Region.CN, Region.initial("zh", "TW", hasGlobal = true))
        assertEquals(Region.CN, Region.initial("en", "CN", hasGlobal = true))
        assertEquals(Region.GLOBAL, Region.initial("en", "US", hasGlobal = true))
        assertEquals(Region.CN, Region.initial("en", "US", hasGlobal = false))
    }

    @Test fun voiceprintsFollowTheRegionService() {
        assertEquals("https://api.fourhz.cn/v1/", StreamEndpoint.voiceRoot(cn))
        assertEquals("https://api.fourhz.ai/v1/", StreamEndpoint.voiceRoot(global))
    }

    @Test fun customAddressMustBeWss() {
        assertTrue(StreamEndpoint.allowed("wss://asr.example.com/v1/multi-speaker-separation/realtime"))
        assertFalse(StreamEndpoint.allowed("ws://asr.example.com/x"))
        assertFalse(StreamEndpoint.allowed("wss://user:pw@asr.example.com/x"))
    }
}
