package atlow.chemi.mymada.integrations

import android.app.Application
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import com.google.android.gms.tasks.Task

interface ChatBackend {
    fun identity(): Task<String>
    fun listen(identity: String, changed: (String, Any?) -> Unit, failed: (Exception) -> Unit): () -> Unit
    fun send(identity: String, id: String, name: String, text: String): Task<ChatDelivery>
    fun name(identity: String, name: String): Task<Void>
}

class ChatModel(application: Application) : AndroidViewModel(application) {
    internal var backend: ChatBackend = SyncChatBackend(application)
    data class State(val ready: Boolean = false, val busy: Boolean = false, val error: Boolean = false,
        val messages: List<ChatContract.Message> = emptyList(), val seen: Boolean? = null, val sent: Long = 0,
        val loading: Boolean = !ready, val sending: String? = null)
    val state = MutableLiveData(State())
    private val preferences = application.getSharedPreferences("Settings", 0)
    val name: String get() = preferences.getString("UserName", "").orEmpty()
    private var identity: String? = null
    private var connecting = false
    private var closed = false
    private var unsubscribe: (() -> Unit)? = null
    private val messages = sortedMapOf<String, ChatContract.Message>()
    private val outgoing = mutableSetOf<String>()
    // A receipt, a message projection and the direct response can all confirm the same send.
    private val awaitingResult = mutableSetOf<String>()
    private fun finishSend(id: String?, result: SubmissionResult, failure: SubmissionFailure? = null, path: SubmissionPath? = null) {
        if (id != null && awaitingResult.remove(id)) Submission.CHAT_SEND.record(getApplication(), result, failure, path)
    }
    private fun publishMessages() {
        state.value = state.value!!.copy(messages = messages.values.sortedWith(
            compareBy<ChatContract.Message> { it.pending || it.failed }
                .thenBy { if (it.pending || it.failed) it.localOrder else it.time ?: -1 }.thenBy { it.key }))
    }
    fun connect() {
        if (connecting || unsubscribe != null) return
        connecting = true
        state.value = state.value!!.copy(error = false, loading = true)
        backend.identity().addOnCompleteListener { task ->
            connecting = false
            if (closed) return@addOnCompleteListener
            val key = if (task.isSuccessful) ChatContract.identity(task.result) else null
            if (key == null) {
                Submission.CHAT_CONNECT.record(getApplication(), SubmissionResult.FAILED,
                    if (task.isSuccessful) SubmissionFailure.INVALID_RESPONSE else submissionFailure(task.exception))
                state.value = state.value!!.copy(error = true, loading = false)
                return@addOnCompleteListener
            }
            if (identity != null && identity != key) { messages.clear(); outgoing.clear(); awaitingResult.clear() }
            identity = key
            messages.keys.retainAll(outgoing + messages.values.filter { it.failed }.map { it.key })
            state.value = state.value!!.copy(ready = true, seen = null)
            publishMessages()
            var detached = false
            unsubscribe = backend.listen(key, { child, value ->
                if (!closed && !detached) {
                    if (child == "SeenByAdmin") state.value = state.value!!.copy(seen = value as? Boolean)
                    else if (child == "Loading") state.value = state.value!!.copy(loading = value == true)
                    else if (child == "Accepted") {
                        val id = value as? String
                        finishSend(id, SubmissionResult.ACKNOWLEDGED)
                        if (id != null && id in outgoing) messages[id]?.let {
                            messages[id] = it.copy(confirmed = true)
                            publishMessages()
                        }
                    }
                    else if (child == "Rejected") {
                        val id = value as? String
                        finishSend(id, SubmissionResult.REJECTED)
                        if (id != null && outgoing.remove(id)) messages[id]?.let {
                            messages[id] = it.copy(pending = false, failed = true)
                            publishMessages()
                        }
                    }
                    else if (child == "CommandError") state.value = state.value!!.copy(error = true)
                    else if (child == "Name") {
                        if (value is String) preferences.edit { putString("UserName", value) }
                        state.value = state.value!!.copy()
                    }
                    else if (child != "LastSent") {
                        val message = ChatContract.message(child, value)
                        // Receipts and message projections can arrive in separate pulls.
                        if (message == null) {
                            if (child !in outgoing) messages.remove(child)
                        } else {
                            messages[child] = message
                            if (!message.pending) {
                                outgoing.remove(child)
                                if (message.sender == key) finishSend(child, SubmissionResult.ACKNOWLEDGED)
                            }
                        }
                        state.value = state.value!!.copy(loading = false)
                        publishMessages()
                    }
                }
            }, failed@{ error ->
                if (closed || detached) return@failed
                detached = true
                Submission.CHAT_HISTORY.record(getApplication(), SubmissionResult.FAILED, submissionFailure(error))
                unsubscribe?.invoke(); unsubscribe = null
                state.value = state.value!!.copy(ready = false, error = true, loading = false)
            })
        }
    }
    fun dismissError() { state.value = state.value!!.copy(error = false) }
    fun send(text: String) {
        val key = identity ?: return
        if (state.value!!.busy || !state.value!!.ready || name.isBlank() || text.isBlank()) return
        val id = java.util.UUID.randomUUID().toString()
        messages[id] = ChatContract.Message(id, key, text.trim(), null, pending = true,
            localOrder = (messages.values.maxOfOrNull { it.localOrder } ?: 0) + 1)
        outgoing += id
        state.value = state.value!!.copy(busy = true, error = false, sending = id, seen = false)
        publishMessages()
        awaitingResult += id
        Submission.CHAT_SEND.record(getApplication(), SubmissionResult.ATTEMPTED)
        backend.send(key, id, name, text).addOnCompleteListener { task ->
            val error = task.exception
            when {
                error is ChatRejected -> finishSend(id, SubmissionResult.REJECTED, error.failure, SubmissionPath.DIRECT)
                !task.isSuccessful -> finishSend(id, SubmissionResult.FAILED, submissionFailure(error))
                task.result == ChatDelivery.CONFIRMED -> finishSend(id, SubmissionResult.ACKNOWLEDGED, path = SubmissionPath.DIRECT)
                id in awaitingResult -> Submission.CHAT_SEND.record(getApplication(), SubmissionResult.QUEUED)
            }
            if (!closed && identity == key) {
                if (!task.isSuccessful) {
                    outgoing.remove(id)
                    messages[id]?.takeIf { it.pending }?.let { messages[id] = it.copy(pending = false, failed = true) }
                } else if (task.result == ChatDelivery.CONFIRMED) {
                    messages[id]?.let { messages[id] = it.copy(confirmed = true) }
                }
                state.value = state.value!!.copy(busy = false, error = !task.isSuccessful, sending = null,
                    sent = state.value!!.sent + if (task.isSuccessful) 1 else 0)
                publishMessages()
            }
        }
    }
    fun changeName(name: String) {
        val key = identity ?: return
        if (state.value!!.busy || !state.value!!.ready) return
        val trimmed = ChatContract.displayName(name) ?: return
        state.value = state.value!!.copy(busy = true, error = false)
        backend.name(key, trimmed).addOnCompleteListener { task ->
            if (task.isSuccessful) preferences.edit { putString("UserName", trimmed) }
            if (!closed) state.value = state.value!!.copy(busy = false, error = !task.isSuccessful)
        }
    }
    override fun onCleared() { closed = true; unsubscribe?.invoke(); unsubscribe = null }
}
