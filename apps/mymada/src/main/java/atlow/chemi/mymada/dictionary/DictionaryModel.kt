package atlow.chemi.mymada.dictionary

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/** A fixture source exercises the same lifecycle and submission callbacks without live writes. */
internal interface DictionarySource {
    fun newKey(): String
    fun listen(result: (List<DictionaryEntry>?, Boolean, Exception?) -> Unit): () -> Unit
    fun pending(key: String, result: (DictionaryProposal?, Exception?) -> Unit) = result(null, null)
    fun submit(key: String, edit: Boolean, fields: Map<String, Any>, proposal: DictionaryProposal?,
               result: (Exception?) -> Unit): () -> Unit
    fun errors(changed: () -> Unit): () -> Unit = {}
}

internal class DictionaryModel(private val source: DictionarySource) : ViewModel() {
    var entries by mutableStateOf(emptyList<DictionaryEntry>()); private set
    var loading by mutableStateOf(true); private set
    var cached by mutableStateOf(false); private set
    var readError by mutableStateOf(false); private set
    var sending by mutableStateOf(false); private set
    var writeError by mutableStateOf(false); private set
    var writeConflict by mutableStateOf(false); private set
    var success by mutableStateOf<String?>(null); private set
    var submittedEdit = false; private set
    private var removeListener: (() -> Unit)? = null
    private var removeErrors: (() -> Unit)? = null
    private var cancelSubmission: (() -> Unit)? = null
    private var submission = 0
    private var generation = 0

    fun newKey(): String = source.newKey()

    fun start() {
        if (removeListener != null) return
        val current = ++generation
        loading = true
        readError = false
        removeErrors = source.errors { writeError = true }
        removeListener = source.listen { words, fromCache, error ->
            if (current == generation) {
                loading = false
                readError = error != null
                if (words != null) {
                    // Full snapshots correctly clear empty results and removed/unapproved entries.
                    entries = words
                    cached = fromCache
                }
            }
        }
    }
    fun stop() { generation++; removeListener?.invoke(); removeListener = null; removeErrors?.invoke(); removeErrors = null }
    fun retry() { stop(); start() }
    fun pending(key: String, result: (DictionaryProposal?, Exception?) -> Unit) = source.pending(key, result)
    fun submit(key: String, original: DictionaryEntry?, name: String, definition: String, proposal: DictionaryProposal? = null) {
        if (sending) return
        val fields = dictionarySubmission(key, original, name, definition)
        sending = true
        submittedEdit = original != null
        writeError = false
        writeConflict = false
        success = null
        val current = ++submission
        cancelSubmission = source.submit(key, original != null, fields, proposal) { error ->
            if (current == submission) {
                sending = false
                writeError = error != null
                writeConflict = error is DictionaryRejected && error.reason == "suggestion_conflict"
                if (error == null) success = key
            }
        }
    }
    fun cancelEditor() { submission++; cancelSubmission?.invoke(); cancelSubmission = null; sending = false }
    fun consumeSuccess() { success = null }
    fun clearWriteError() { writeError = false; writeConflict = false }
    override fun onCleared() { cancelEditor(); stop() }
}
