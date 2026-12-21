package atlow.mymadaadmin

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import java.util.UUID

internal data class ThreadMessage(val id: String, val text: String, val sender: String, val time: Long?,
    val senderName: String? = null)
internal data class ThreadPage(val name: String?, val messages: List<ThreadMessage>, val next: String?,
    val revision: Long, val canReply: Boolean, val seen: Boolean, val canDelete: Boolean = false,
    val viewerName: String? = null)

internal class AdminConversation(private val room: String, private val backend: AdminChatsBackend,
    private val unread: AdminUnread?) {
    val list = LazyListState()
    var page by mutableStateOf<ThreadPage?>(null); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var draft by mutableStateOf(""); private set
    var sending by mutableStateOf(false); private set
    var outgoing by mutableStateOf<ThreadMessage?>(null); private set
    var deleting by mutableStateOf(false); private set
    private var deletionId: String? = null
    var deleteFailed by mutableStateOf(false); private set
    fun deleteHistory() {
        val current = page ?: return
        if (sending || deleting || !current.canDelete || current.messages.isEmpty()) return
        val id = deletionId ?: UUID.randomUUID().toString()
        deletionId = id
        deleting = true
        deleteFailed = false
        backend.delete(room, id).addOnCompleteListener { task ->
            deleting = false
            if (task.isSuccessful) deletionId = null
            if (task.isSuccessful && task.result == "accepted") {
                unread?.changed()
                generation++
                loading = false
                reload = false
                page = null
                refresh()
            } else {
                deleteFailed = true
                if ((task.exception as? AdminApiException)?.status in listOf(401, 403)) failed(task.exception)
                else refresh()
            }
        }
    }
    var sendError by mutableStateOf<Int?>(null); private set
    private var pendingId: String? = null
    private var reading: Long? = null
    private var reload = false
    private var generation = 0

    fun changed(revision: Long?) {
        if (revision == null || revision > (page?.revision ?: -1)) refresh()
    }

    fun refresh() {
        if (loading) { reload = true; return }
        fetch(null, emptyList(), page?.messages?.size ?: 0)
    }

    fun older() {
        val current = page ?: return
        if (!loading && error == null && current.next != null) fetch(current.next, current.messages, 0, current.revision)
    }

    private fun fetch(before: String?, prefix: List<ThreadMessage>, target: Int, snapshot: Long? = null) {
        loading = true
        error = null
        val request = ++generation
        backend.messages(room, before).addOnCompleteListener { result ->
            if (request != generation) return@addOnCompleteListener
            if (result.isSuccessful) {
                val data = result.result
                unread?.changed(data.revision)
                // Never acknowledge a newer revision using a stale first page.
                if (snapshot != null && data.revision != snapshot) {
                    loading = false
                    reload = false
                    fetch(null, emptyList(), 0)
                    return@addOnCompleteListener
                }
                val rows = (prefix + data.messages).distinctBy { it.id }
                val next = data.next.takeUnless { it == before || rows.size == prefix.size }
                if (rows.size < target && next != null) {
                    fetch(next, rows, target, data.revision)
                    return@addOnCompleteListener
                }
                if (!list.canScrollBackward || rows.any { it.id == pendingId }) list.requestScrollToItem(0)
                page = data.copy(messages = rows, next = next)
                if (pendingId != null && rows.any { it.id == pendingId }) confirmed()
            } else failed(result.exception)
            loading = false
            if (reload) { reload = false; refresh() }
        }
    }

    private fun failed(cause: Exception?) {
        if ((cause as? AdminApiException)?.status in listOf(401, 403)) {
            unread?.denied()
            generation++
            loading = false
            reload = false
            page = null
            outgoing = null
            draft = ""
            pendingId = null
            sending = false
            error = R.string.requests_denied
        } else error = R.string.chats_failed
    }

    fun markVisible(revision: Long) {
        val current = page ?: return
        if (current.seen || current.revision != revision || reading == revision) return
        reading = revision
        backend.seen(room, revision).addOnCompleteListener { result ->
            if (result.isSuccessful && result.result) unread?.changed()
            if (reading != revision) return@addOnCompleteListener
            reading = null
            if (page?.revision != revision) return@addOnCompleteListener
            when {
                !result.isSuccessful -> failed(result.exception)
                result.result -> page = page?.copy(seen = true)
                else -> refresh()
            }
        }
    }

    fun edit(value: String) {
        if (sending || value.length > 4000) return
        if (draft.trim() != value.trim()) pendingId = null
        draft = value
        sendError = null
    }

    fun send() {
        if (sending || deleting || draft.isBlank() || page?.canReply != true) return
        val id = pendingId ?: UUID.randomUUID().toString()
        pendingId = id
        sending = true
        val reply = ThreadMessage(id, draft.trim(), "admin", null, page?.viewerName)
        outgoing = reply
        draft = ""
        sendError = null
        val started = android.os.SystemClock.elapsedRealtime()
        backend.reply(room, id, reply.text).addOnCompleteListener { result ->
            if (BuildConfig.DEBUG) android.util.Log.d("ChatTiming",
                "admin_reply_ms=${android.os.SystemClock.elapsedRealtime() - started} " +
                    "accepted=${result.isSuccessful && result.result == "accepted"}")
            if (pendingId != id) return@addOnCompleteListener
            sending = false
            outgoing = null
            if (!result.isSuccessful) {
                draft = reply.text
                // A lost response may already have committed. Retry unchanged text with the same ID.
                if ((result.exception as? AdminApiException)?.status in listOf(401, 403)) failed(result.exception)
                else sendError = R.string.chat_reply_failed
            } else if (result.result == "accepted") {
                unread?.changed()
                // Show the receipt immediately. A fresh head fetch supersedes any older page request.
                page = page?.let { it.copy(messages = listOf(reply) + it.messages, seen = true) }
                reload = false
                confirmed()
                list.requestScrollToItem(0)
                fetch(null, emptyList(), 0)
            } else {
                draft = reply.text
                pendingId = null
                sendError = if (result.result == "forbidden") R.string.requests_denied else R.string.chat_reply_failed
                refresh()
            }
        }
    }

    private fun confirmed() {
        outgoing = null
        pendingId = null
        sending = false
        draft = ""
        sendError = null
    }
}
