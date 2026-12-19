package atlow.chemi.mymada.dictionary

import org.junit.Assert.*
import org.junit.Test

class DictionaryValuesTest {
    @Test fun wholeProposalNeverPublishesAndAcceptsRevertingAPendingEdit() {
        val original = DictionaryEntry("term", "Published", "Original")
        assertEquals(mapOf("name" to "Proposed", "definition" to "Original"),
            dictionarySubmission("term", original, " Proposed ", "Original"))
        assertEquals(mapOf("name" to "Published", "definition" to "Original"),
            dictionarySubmission("term", original, original.name, original.definition))
        assertEquals(listOf(original), dictionarySearch(listOf(original), "original"))
        assertTrue(dictionarySearch(listOf(original), "Proposed").isEmpty())
    }

    @Test fun boundsUseUtf16AndMultilineOnlyForDefinition() {
        assertTrue(dictionaryTextValid("🚑".repeat(100), "Line 1\nשורה 2\t\r"))
        assertFalse(dictionaryTextValid("🚑".repeat(101), "valid"))
        assertTrue(dictionaryTextValid("term", "x".repeat(4000)))
        assertFalse(dictionaryTextValid("term", "x".repeat(4001)))
        for (bad in listOf("", " ", "bad\nname", "bad\tname", "bad\u0000name", "bad\u007fname"))
            assertFalse(dictionaryTextValid(bad, "definition"))
        assertFalse(dictionaryTextValid("term", "bad\u0000definition"))
        assertNull(dictionaryEntry("term", mapOf("name" to 1, "definition" to "valid")))
    }
}
