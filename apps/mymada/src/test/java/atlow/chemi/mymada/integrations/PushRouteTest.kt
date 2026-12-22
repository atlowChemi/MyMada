package atlow.chemi.mymada.integrations

import org.junit.Assert.*
import org.junit.Test

class PushRouteTest {
    @Test fun legacyApprovalAllowsMissingKeysAndDoesNotApplyChatIdentityRules() {
        val data = mapOf("type" to "codeApproval", "code" to "1234")
        assertEquals("", PushRoute.parse(data)?.key)
        for (key in listOf("empty", "א".repeat(385))) {
            assertEquals(key, PushRoute.parse(data + ("firebaseKey" to key))?.key)
            assertNull(ChatContract.identity(key))
        }
        for (key in listOf(" ", "bad/key", "bad.key", "a\u007fb")) {
            assertNull(PushRoute.parse(data + ("key" to key)))
            assertNull(ChatContract.identity(key))
        }
    }

    @Test fun privateChatHintOpensChatAndRetainsItsDeduplicationKey() {
        val id = "b5199698-fc44-45b9-a0c1-79e0449ea8ef"
        val data = mapOf("event" to "chat_message", "message_id" to id,
            "room_id" to "installation:owner", "title" to "MyMada", "msg" to "New message")
        val route = PushRoute.parse(data)!!
        assertEquals(PushRoute.Kind.CHAT, route.kind)
        assertEquals(id, route.messageId)
        assertNull(PushRoute.parse(data - "message_id"))
        assertNull(PushRoute.parse(data - "room_id"))
        assertEquals(PushRoute.Kind.CHAT, PushRoute.parse(mapOf("target" to "ContactUs"))!!.kind)
        assertEquals(PushRoute.Kind.CHAT, PushRoute.parse(mapOf("type" to "newChat"))!!.kind)
    }
}
