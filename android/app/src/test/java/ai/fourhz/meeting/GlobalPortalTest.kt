package ai.fourhz.meeting

import ai.fourhz.meeting.data.GlobalPortal
import ai.fourhz.meeting.data.PortalFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GlobalPortalTest {
    @Test fun createsOnceAndReusesAfterLostResponse() = runBlocking {
        val list = JSONObject("""{"limit":2,"keys":[{"key_name":"personal"}]}""")
        var creates = 0
        suspend fun resolve() = GlobalPortal.resolveKey { path, body ->
            when {
                body != null -> {
                    assertEquals("4Hz Meeting", body.getString("key_name"))
                    creates++
                    list.getJSONArray("keys").put(JSONObject("""{"id":9,"key_name":"4Hz Meeting","has_secret":true}"""))
                    throw java.io.IOException()
                }
                path == "user/api-keys" -> list
                else -> {
                    assertEquals("user/api-keys/9/secret", path)
                    JSONObject().put("raw_key", "fixture")
                }
            }
        }
        assertTrue(runCatching { resolve() }.exceptionOrNull() is java.io.IOException)
        assertEquals("fixture", resolve())
        assertEquals(1, creates)
    }

    @Test fun neverCreatesForFullOrAmbiguousAccounts() = runBlocking {
        val item = """{"id":1,"key_name":"4Hz Meeting","has_secret":false}"""
        for (keys in listOf("[]", "[$item]", "[$item,$item]")) {
            val failure = runCatching {
                GlobalPortal.resolveKey { path, body ->
                    assertNull(body)
                    assertEquals("user/api-keys", path)
                    JSONObject("""{"keys":$keys,"limit":${if (keys == "[]") 0 else 5}}""")
                }
            }.exceptionOrNull()
            assertTrue(failure is PortalFailure)
        }
    }
}
