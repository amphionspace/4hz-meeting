package ai.fourhz.meeting

import ai.fourhz.meeting.data.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GlobalPortalTest {
    @Test fun verifiesAccountBeforeUsingKeyAndOffer() {
        val session = PortalSession("me@example.com", "fixture")
        val data = JSONObject("""{"email":"me@example.com","key_id":7,"raw_key":"fixture","currency":"USD","balance":0,"offer":{"state":"claimed","name":"Welcome"}}""")
        val result = GlobalPortal.parseSetup(session, data)
        assertEquals("claimed", result.state)
        assertEquals(7L, result.id)
        assertEquals("USD 0", result.balance)
        for (bad in listOf(data.put("raw_key", "").toString(), data.put("raw_key", "fixture").put("email", "other@example.com").toString())) {
            assertTrue(runCatching { GlobalPortal.parseSetup(session, JSONObject(bad)) }.exceptionOrNull() is PortalFailure)
        }
    }
}
