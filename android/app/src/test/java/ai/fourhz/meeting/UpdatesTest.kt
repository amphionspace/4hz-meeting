package ai.fourhz.meeting

import ai.fourhz.meeting.data.Updates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test fun comparesVersionsNumerically() {
        assertTrue(Updates.isNewer("v0.3.2", "0.3.1"))
        assertTrue(Updates.isNewer("0.10.0", "0.9.9"))
        assertTrue(Updates.isNewer("1.0", "0.9.9"))
        assertFalse(Updates.isNewer("v0.3.1", "0.3.1"))
        assertFalse(Updates.isNewer("0.3.0", "0.3.1"))
        assertFalse(Updates.isNewer("0.3.1.0", "0.3.1"))
        // 看不懂的版本号不提示
        assertFalse(Updates.isNewer("nightly", "0.3.1"))
    }

    @Test fun parsesLatestRelease() {
        val r = Updates.parse("""{"tag_name":"v0.3.2","html_url":"https://github.com/x/y/releases/tag/v0.3.2",
            "assets":[{"name":"notes.txt","browser_download_url":"a"},{"name":"4Hz-meeting-0.3.2.apk","browser_download_url":"https://e/x.apk"}]}""")
        assertEquals("0.3.2", r.version)
        assertEquals("https://github.com/x/y/releases/tag/v0.3.2", r.pageUrl)
        assertEquals("https://e/x.apk", r.apkUrl)
        assertNull(Updates.parse("""{"tag_name":"v1","assets":[]}""").apkUrl)
    }
}
