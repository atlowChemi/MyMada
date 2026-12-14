package atlow.chemi.mymada.integrations

import org.junit.Assert.*
import org.junit.Test

class ActivationContractTest {
    private val id = "12345678-1234-4234-8234-123456789abc"

    @Test fun submissionContainsOnlyUserFieldsAndStableId() {
        assertEquals(mapOf("id" to id, "email" to "a@example.org", "name" to "שם", "reason" to "A&B#\nעזרה"),
            ActivationContract.request(id, " a@example.org ", " שם ", "A&B#\nעזרה"))
        for (email in listOf("", "a", "a@@b.c", "a @b.c", "a".repeat(250) + "@b.com"))
            assertThrows(IllegalArgumentException::class.java) { ActivationContract.request(id, email, "name", "reason") }
        assertThrows(IllegalArgumentException::class.java) { ActivationContract.request("legacy-key", "a@b.c", "name", "reason") }
        assertThrows(IllegalArgumentException::class.java) { ActivationContract.request(id, "a@b.c", "x".repeat(201), "reason") }
        assertThrows(IllegalArgumentException::class.java) { ActivationContract.request(id, "a@b.c", "name", "x".repeat(2001)) }
        assertTrue(ActivationContract.validCode("0012"))
        for (code in listOf(null, "", "123", "12345", "١٢٣٤", "abcd")) assertFalse(ActivationContract.validCode(code))
        val multiline = "First line\nSecond line\r\nשלום\tA&B#"
        assertEquals(multiline, ActivationContract.request(id, "a@b.c", "name", multiline)["reason"])
        for (reason in listOf("a\u0000b", "a\u000bb", "a\u007fb")) {
            assertThrows(IllegalArgumentException::class.java) { ActivationContract.request(id, "a@b.c", "name", reason) }
        }
        assertThrows(IllegalArgumentException::class.java) { ActivationContract.request(id, "a@b.c", "First\nLast", multiline) }
    }

    @Test fun appLinksRequireExactHttpsOriginPathAndUnambiguousFragment() {
        val origin = "https://activation.example.test"
        val fragment = "id=$id&token=${"a".repeat(43)}"
        assertEquals(id to "a".repeat(43), ActivationLink.parse("$origin/activate#$fragment", origin))
        for (link in listOf(
            "http://activation.example.test/activate#$fragment",
            "$origin.evil.test/activate#$fragment",
            "https://user@activation.example.test/activate#$fragment",
            "$origin:8443/activate#$fragment",
            "$origin/other#$fragment",
            "$origin/activate?$fragment",
            "$origin/activate?x=y#$fragment",
            "$origin/activate#$fragment&id=$id",
            "$origin/activate#id=legacy&token=${"a".repeat(43)}",
            "$origin/activate#id=$id&token=short",
            "$origin/activate#id=$id&token=${"%".repeat(43)}",
        )) assertNull(link, ActivationLink.parse(link, origin))
    }
}
