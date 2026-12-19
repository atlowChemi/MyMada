package atlow.chemi.mymada.dictionary

internal data class DictionaryEntry(val key: String, val name: String, val definition: String)

/** Identity comes from the published row, not a client proposal. */
internal fun dictionaryEntry(key: String, data: Map<String, Any?>): DictionaryEntry? {
    val name = data["name"] as? String ?: return null
    val definition = data["definition"] as? String ?: return null
    if (!dictionaryTextValid(name, definition)) return null
    return DictionaryEntry(key, name, definition)
}

internal fun dictionarySearch(entries: List<DictionaryEntry>, query: String): List<DictionaryEntry> =
    entries.filter { it.name.contains(query, ignoreCase = true) || it.definition.contains(query, ignoreCase = true) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

internal fun dictionaryTextValid(name: String, definition: String): Boolean =
    name.trim().isNotEmpty() && name.length <= 200 &&
        definition.trim().isNotEmpty() && definition.length <= 4000 &&
        name.none { it.code < 32 || it.code == 127 } &&
        definition.none { (it.code < 32 && it != '\n' && it != '\r' && it != '\t') || it.code == 127 }

internal data class DictionaryProposal(val name: String, val definition: String,
    val suggestionId: String? = null, val commandId: String? = null, val editorId: String? = null)

internal class DictionaryRejected(val reason: String) : Exception("Dictionary submission: $reason")

/** Always submit a whole proposed term, never modify the published row. */
internal fun dictionarySubmission(key: String, original: DictionaryEntry?, name: String, definition: String): Map<String, Any> {
    val term = name.trim()
    val meaning = definition.trim()
    require(dictionaryTextValid(term, meaning))
    if (original != null) require(key == original.key)
    return mapOf("name" to term, "definition" to meaning)
}
