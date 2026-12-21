package ai.fourhz.meeting

import ai.fourhz.meeting.data.MeetingStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 老版本存下的会议带「人物识别」字段（people），下线后读取时忽略，不能读崩。 */
class LegacyMeetingTest {
    @Test fun ignoresPeopleField() {
        val json = JSONObject("""{"id":"m1","title":"周会","created_at":1,"duration":12.5,"status":"COMPLETE","reason":null,"imported":false,
            "speakers":[{"id":"a","label":1,"name":"张三"}],"lines":[{"speaker":"a","start":0,"end":1,"text":"你好"}],
            "people":{"a":"p-123"}}""")
        val m = MeetingStore.parse(json)
        assertEquals("张三", m.speakers.single().name)
        assertEquals("你好", m.lines.single().text)
        assertFalse(MeetingStore.toJson(m).has("people"))
    }
}
