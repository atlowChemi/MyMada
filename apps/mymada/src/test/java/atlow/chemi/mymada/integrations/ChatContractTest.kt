package atlow.chemi.mymada.integrations

import org.junit.Assert.*
import org.junit.Test

class ChatContractTest {
    @Test fun validatesServerTextBoundsBeforeClearingTheDraft() {
        assertEquals("שלום\nhello", ChatContract.text(" שלום\nhello ", multiline = true))
        assertEquals("Name", ChatContract.text(" Name "))
        listOf("", "x".repeat(201), "name\nother", "name\u007f").forEach {
            assertThrows(IllegalArgumentException::class.java) { ChatContract.text(it) }
        }
        listOf("", "x".repeat(4001), "message\u0000").forEach {
            assertThrows(IllegalArgumentException::class.java) { ChatContract.text(it, multiline = true) }
        }
    }
    @Test fun pendingMessagesHaveNoInventedServerTimestampAndLegacyKeysHaveByteLimit() {
        val pending = ChatContract.message("uuid", mapOf("sender" to "installation", "msg" to "queued", "pending" to true))!!
        assertTrue(pending.pending)
        assertNull(pending.time)
        assertNotNull(ChatContract.identity("א".repeat(384)))
        assertNull(ChatContract.identity("א".repeat(385)))
    }
    @Test fun preservesExactBackendPayloadAndRejectsInvalidIdentity() {
        assertEquals(mapOf("Name" to "שם", "LastSent" to 1234L, "SeenByAdmin" to false,
            "-key" to mapOf("sender" to "historical:token", "msg" to "hello\n& #", "time" to 1234L)),
            ChatContract.payload("-key", "historical:token", "שם", " hello\n& # ", 1234L))
        listOf(null, "", "empty", "bad/path", "bad.key", "bad\nkey").forEach { assertNull(ChatContract.identity(it)) }
        assertEquals("historical:token", ChatContract.identity("historical:token"))
    }
    @Test fun ignoresMetadataAndMalformedMessagesWithoutInventingDates() {
        assertNull(ChatContract.message("Name", "name"))
        assertNull(ChatContract.message("bad", mapOf("sender" to 42)))
        val message = ChatContract.message("-key", mapOf("sender" to "admin", "msg" to "שלום", "WhatsApp" to true))!!
        assertEquals("שלום", message.text)
        assertNull(message.time)
        assertEquals(123L, ChatContract.message("-key", mapOf("sender" to "admin", "msg" to "x", "time" to 123L))!!.time)
    }
    @Test fun retiredWhatsAppFlagDoesNotAlterOrdinaryMessages() {
        val payload = mapOf("sender" to "admin", "msg" to "WhatsApp שלום\n& #", "time" to 123L)
        val expected = ChatContract.Message("-key", "admin", "WhatsApp שלום\n& #", 123L)
        assertEquals(expected, ChatContract.message("-key", payload))
        listOf(true, false, "true", null).forEach { flag ->
            assertEquals(expected, ChatContract.message("-key", payload + ("WhatsApp" to flag)))
        }
    }
}
