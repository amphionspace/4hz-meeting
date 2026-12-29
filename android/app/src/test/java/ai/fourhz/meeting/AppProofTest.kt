package ai.fourhz.meeting

import ai.fourhz.meeting.data.AppProof
import org.junit.Assert.assertEquals
import org.junit.Test

class AppProofTest {
    /** 与服务端、iOS 使用同一个期望值，三端格式不一致时注册来源会验证失败。 */
    @Test fun bindingMatchesServer() =
        assertEquals("ICEf2ao9hdL8YSd_7EFwqg2lFevLBGuLcUlRM68C3OA", AppProof.binding("A".repeat(64), " User@example.com "))
}
