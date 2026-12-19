package atlow.chemi.mymada.integrations

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import com.google.android.gms.tasks.Task

interface ChatBackend {
    fun identity(): Task<String>
    fun listen(identity: String, changed: (String, Any?) -> Unit, failed: () -> Unit): () -> Unit
    fun send(identity: String, name: String, text: String): Task<Void>
    fun name(identity: String, name: String): Task<Void>
}

class ChatModel(application: Application) : AndroidViewModel(application) {
    internal var backend: ChatBackend = SyncChatBackend(application)
    data class State(val ready: Boolean = false, val busy: Boolean = false, val error: Boolean = false,
        val messages: List<ChatContract.Message> = emptyList(), val seen: Boolean? = null, val sent: Long = 0,
        val loading: Boolean = !ready)
    val state = MutableLiveData(State())
    private val preferences = application.getSharedPreferences("Settings", 0)
    val name: String get() = preferences.getString("UserName", "").orEmpty()
    private var identity: String? = null
    private var connecting = false
    private var closed = false
    private var unsubscribe: (() -> Unit)? = null
    private val messages = sortedMapOf<String, ChatContract.Message>()
    fun connect() {
        if (connecting || unsubscribe != null) return
        connecting = true
        state.value = state.value!!.copy(error = false, loading = true)
        backend.identity().addOnCompleteListener { task ->
            connecting = false
            if (closed) return@addOnCompleteListener
            val key = if (task.isSuccessful) ChatContract.identity(task.result) else null
            if (key == null) { state.value = state.value!!.copy(error = true, loading = false); return@addOnCompleteListener }
            identity = key
            messages.clear()
            state.value = state.value!!.copy(ready = true, messages = emptyList(), seen = null)
            unsubscribe = backend.listen(key, { child, value ->
                if (!closed) {
                    if (child == "SeenByAdmin") state.value = state.value!!.copy(seen = value as? Boolean)
                    else if (child == "Loading") state.value = state.value!!.copy(loading = value == true)
                    else if (child == "CommandError") state.value = state.value!!.copy(error = true)
                    else if (child == "Name") {
                        if (value is String) preferences.edit().putString("UserName", value).apply()
                        state.value = state.value!!.copy()
                    }
                    else if (child != "LastSent") {
                        val message = ChatContract.message(child, value)
                        if (message == null) messages.remove(child) else messages[child] = message
                        state.value = state.value!!.copy(loading = false, messages = messages.values.sortedWith(
                            compareBy<ChatContract.Message> { it.pending }
                                .thenBy { if (it.pending) it.localOrder else it.time ?: -1 }.thenBy { it.key }))
                    }
                }
            }, {
                unsubscribe?.invoke(); unsubscribe = null
                if (!closed) state.value = state.value!!.copy(ready = false, error = true, loading = false)
            })
        }
    }
    fun dismissError() { state.value = state.value!!.copy(error = false) }
    fun send(text: String) {
        val key = identity ?: return
        if (state.value!!.busy || !state.value!!.ready || name.isBlank() || text.isBlank()) return
        state.value = state.value!!.copy(busy = true, error = false)
        backend.send(key, name, text).addOnCompleteListener { task ->
            if (!closed) state.value = state.value!!.copy(busy = false, error = !task.isSuccessful,
                sent = state.value!!.sent + if (task.isSuccessful) 1 else 0)
        }
    }
    fun changeName(name: String) {
        val key = identity ?: return
        val trimmed = name.trim()
        if (state.value!!.busy || !state.value!!.ready || trimmed.isEmpty() || trimmed.all(Char::isDigit)) return
        state.value = state.value!!.copy(busy = true, error = false)
        backend.name(key, trimmed).addOnCompleteListener { task ->
            if (task.isSuccessful) preferences.edit().putString("UserName", trimmed).apply()
            if (!closed) state.value = state.value!!.copy(busy = false, error = !task.isSuccessful)
        }
    }
    override fun onCleared() { closed = true; unsubscribe?.invoke(); unsubscribe = null }
}
