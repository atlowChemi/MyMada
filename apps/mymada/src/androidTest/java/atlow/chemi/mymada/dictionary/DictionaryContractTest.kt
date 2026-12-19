package atlow.chemi.mymada.dictionary

import org.junit.Assert.*
import org.junit.Test

/** Pure Kotlin/JVM; can also run through AndroidJUnitRunner without Firebase. */
class DictionaryContractTest {
    @Test fun schemasSearchAndModeration() {
        val a = DictionaryEntry("actual", "Alpha", "Hebrew עברית meaning")
        val b = DictionaryEntry("b", "beta", "Second")
        assertEquals(listOf(a, b), dictionarySearch(listOf(b, a), ""))
        assertEquals(listOf(a), dictionarySearch(listOf(a, b), "ALPHA"))
        assertEquals(listOf(a), dictionarySearch(listOf(a, b), "meaning"))
        assertEquals(listOf(a), dictionarySearch(listOf(a, b), "עברית"))
        assertTrue(dictionarySearch(listOf(a, b), "absent").isEmpty())
        assertEquals(a, dictionaryEntry("actual", mapOf("key" to "forged", "name" to a.name, "definition" to a.definition, "approved" to true)))
        for (data in listOf(emptyMap(), mapOf("name" to 5),
            mapOf("name" to "bad", "definition" to null),
            mapOf("name" to "", "definition" to a.definition))) assertNull(dictionaryEntry("id", data))
        assertEquals(mapOf("name" to "term", "definition" to "meaning"),
            dictionarySubmission("id", null, " term ", " meaning\n"))
        assertEquals(mapOf("name" to "Changed", "definition" to a.definition), dictionarySubmission(a.key, a, " Changed ", a.definition))
        assertEquals(mapOf("name" to a.name, "definition" to "Changed"), dictionarySubmission(a.key, a, a.name, "Changed"))
        assertEquals(setOf("name", "definition"), dictionarySubmission(a.key, a, "new", "meaning").keys)
        for (operation in listOf<() -> Unit>(
            { dictionarySubmission("id", null, "  ", "definition") },
            { dictionarySubmission("id", null, "name", "\n") },
            { dictionarySubmission(a.key, a, "a".repeat(201), a.definition) },
            { dictionarySubmission(a.key, a, a.name, "d".repeat(4001)) },
            { dictionarySubmission(a.key, a, "bad\nname", a.definition) },
            { dictionarySubmission("wrong", a, "new", a.definition) }
        )) {
            try { operation(); fail("Invalid submission accepted") } catch (_: IllegalArgumentException) { }
        }
    }
}
