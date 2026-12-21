package atlow.mymadaadmin

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import com.google.android.gms.tasks.Task
import org.json.JSONObject
import java.io.Closeable
import java.net.URLEncoder

internal enum class ChatFilter(val wire: String, val label: Int) {
    All("all", R.string.requests_all), Waiting("waiting", R.string.chats_waiting),
    Unread("unread", R.string.chats_unread), Read("read", R.string.chats_read),
}
internal data class AdminChat(val id: String, val name: String?, val preview: String?,
    val lastSentAt: Long?, val lastSender: String?, val seen: Boolean?)
internal data class ChatPage(val rows: List<AdminChat>, val next: String?, val revision: Long)
internal data class UnreadCount(val count: Int, val revision: Long)

/** Session-only. Chat pages and Syncular use the same revision as the count. */
internal class AdminUnread {
    var snapshot by mutableStateOf<UnreadCount?>(null); private set
    var loading by mutableStateOf(false); private set
    var refreshAt by mutableLongStateOf(0L); private set
    private var lastHint = -1L

    fun changed(revision: Long? = null) {
        if (revision == null || revision > (snapshot?.revision ?: -1L)) refreshAt = 0L
    }

    fun denied() {
        snapshot = null
        changed()
    }

    fun delayUntilRefresh(hint: Long) = if (hint != lastHint) 0L
        else refreshAt - android.os.SystemClock.elapsedRealtime()

    fun refresh(backend: AdminChatsBackend, hint: Long) {
        if (loading) return
        loading = true
        lastHint = hint
        refreshAt = android.os.SystemClock.elapsedRealtime() + 300_000
        backend.unread().addOnCompleteListener {
            loading = false
            // A write or newer revision arrived while the request was in flight.
            if (refreshAt == 0L) return@addOnCompleteListener
            if (it.isSuccessful) snapshot = it.result
            else {
                if ((it.exception as? AdminApiException)?.status in listOf(401, 403)) snapshot = null
                refreshAt = android.os.SystemClock.elapsedRealtime() + 30_000
            }
        }
    }
}

internal interface AdminChatsBackend {
    fun messages(room: String, before: String?): Task<ThreadPage>
    fun seen(room: String, revision: Long): Task<Boolean>
    fun reply(room: String, id: String, text: String): Task<String>
    fun page(filter: ChatFilter, after: String?, search: String = ""): Task<ChatPage>
    fun unread(): Task<UnreadCount>
    fun delete(room: String, id: String): Task<String>
    fun observe(changed: (Long?, Boolean) -> Unit): Closeable
}
internal class AdminChatsApi(private val app: Application, private val account: AdminAccount,
    private val api: AdminApi = AdminApi(account)) : AdminChatsBackend {
    override fun messages(room: String, before: String?) =
        api.call("GET", "/api/admin/chats/messages?room=${URLEncoder.encode(room, "UTF-8")}" +
            (before?.let { "&before=${URLEncoder.encode(it, "UTF-8")}" } ?: "")).continueWith {
            it.exception?.let { error -> throw error }
            val json = it.result
            val rows = json.getJSONArray("messages")
            ThreadPage(json.stringOrNull("name"), (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                ThreadMessage(row.getString("id"), row.getString("text"), row.getString("sender_kind"),
                    if (row.isNull("sent_at")) null else row.getLong("sent_at"), row.stringOrNull("sender_name"))
            }, json.stringOrNull("next"), json.getLong("revision"),
                canReply = json.getInt("can_reply") == 1, seen = json.optInt("seen_by_admin") == 1,
                canDelete = json.optInt("can_delete") == 1, viewerName = json.stringOrNull("viewer_name"))
        }

    override fun unread() = api.call("GET", "/api/admin/chats/unread").continueWith {
        it.exception?.let { error -> throw error }
        UnreadCount(it.result.getInt("unread"), it.result.getLong("revision"))
    }

    override fun seen(room: String, revision: Long) =
        api.call("POST", "/api/admin/chats/seen", JSONObject().put("room", room).put("revision", revision))
            .continueWith {
                it.exception?.let { error -> throw error }
                it.result.getBoolean("updated")
            }

    override fun reply(room: String, id: String, text: String) = command(room, id, "reply", text)
    override fun delete(room: String, id: String) = command(room, id, "delete", null)
    private fun command(room: String, id: String, kind: String, text: String?) =
        api.call("POST", "/api/chat/commands", JSONObject().put("id", id).put("kind", kind)
            .put("room_id", room).put("text", text)).continueWith {
            it.exception?.let { error -> throw error }
            require(it.result.getString("id") == id && it.result.getString("room_id") == room)
            it.result.getString("result")
        }
    override fun page(filter: ChatFilter, after: String?, search: String) =
        api.call(if (search.isEmpty()) "GET" else "QUERY", "/api/admin/chats?filter=${filter.wire}" +
            (after?.let { "&after=${URLEncoder.encode(it, "UTF-8")}" } ?: ""),
            search.takeIf { it.isNotEmpty() }?.let { JSONObject().put("search", it) }).continueWith {
            if (!it.isSuccessful) throw it.exception ?: IllegalStateException("Chat list failed")
            val json = it.result
            val rows = json.getJSONArray("rooms")
            ChatPage((0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                AdminChat(row.getString("id"), row.stringOrNull("name"), row.stringOrNull("preview"),
                    if (row.isNull("last_sent_at")) null else row.getLong("last_sent_at"),
                    row.stringOrNull("last_sender"),
                    if (row.isNull("seen_by_admin")) null else row.getInt("seen_by_admin") == 1)
            }, json.stringOrNull("next"), json.getLong("revision"))
        }
    override fun observe(changed: (Long?, Boolean) -> Unit) =
        observeAdminRevision(app, account, resource = "chats", table = "admin_chat_revision", changed = changed)
    private fun JSONObject.stringOrNull(key: String) = if (isNull(key)) null else getString(key)
}

/** Session-owned pages; refresh replaces the loaded window atomically without dropping scroll. */
internal class AdminChats(private val backend: AdminChatsBackend, private val unread: AdminUnread? = null) {
    var conversation by mutableStateOf<AdminConversation?>(null); private set
    fun open(row: AdminChat) {
        generation++
        loading = false
        refreshing = false
        conversation = AdminConversation(row.id, backend, unread).also { it.refresh() }
    }
    fun closeConversation() {
        if (conversation?.error == R.string.requests_denied) {
            rows = emptyList()
            next = null
        }
        conversation = null
        refresh()
    }
    var listState = LazyListState(); private set
    var filter by mutableStateOf(ChatFilter.All); private set
    var search by mutableStateOf(""); private set
    var searchOpen by mutableStateOf(false)
    fun closeSearch() {
        searchOpen = false
        search("")
    }
    fun search(value: String) {
        if (value.trim() == search) return
        search = value.trim()
        resetWindow()
    }
    var rows by mutableStateOf(emptyList<AdminChat>()); private set
    var loading by mutableStateOf(false); private set
    var refreshing by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var liveUnavailable by mutableStateOf(false); private set
    private var generation = 0
    private var next: String? = null
    private var started = false
    private var revision: Long? = null
    private var pendingRevision: Long? = null
    private var recheck = false
    private var refreshFailed = false

    fun start() { if (!started && !loading && error == null) refresh() }
    fun selectFilter(value: ChatFilter) {
        if (filter == value) return
        filter = value
        resetWindow()
    }
    private fun resetWindow() {
        rows = emptyList()
        listState = LazyListState()
        refresh()
    }
    fun refresh() {
        conversation?.let { it.refresh(); return }
        val request = ++generation
        loading = true
        refreshing = true
        error = null
        refreshFailed = false
        fetch(request, after = null, replacement = emptyList(), target = rows.size.coerceAtLeast(50))
    }
    fun loadMore() {
        if (loading || error != null || !started || next == null) return
        loading = true
        fetch(generation, after = next, replacement = null, target = 0)
    }
    fun retry() {
        if (refreshFailed || !started) refresh()
        else { error = null; loadMore() }
    }
    private fun fetch(request: Int, after: String?, replacement: List<AdminChat>?, target: Int) {
        backend.page(filter, after, search).addOnCompleteListener { result ->
            if (request != generation) return@addOnCompleteListener
            if (result.isSuccessful) {
                val page = result.result
                unread?.changed(page.revision)
                val updated = ((replacement ?: rows) + page.rows).distinctBy { it.id }
                if (replacement != null && updated.size < target && page.next != null) {
                    fetch(request, page.next, updated, target)
                    return@addOnCompleteListener
                }
                rows = updated
                next = page.next
                revision = page.revision
                started = true
                loading = false
                refreshing = false
                if (recheck || pendingRevision?.let { it > page.revision } == true) {
                    recheck = false
                    pendingRevision = null
                    refresh()
                }
            } else {
                loading = false
                refreshing = false
                if ((result.exception as? AdminApiException)?.status == 409) refresh()
                else {
                    refreshFailed = replacement != null
                    error = when ((result.exception as? AdminApiException)?.status) {
                        401, 403 -> {
                            unread?.denied()
                            rows = emptyList()
                            next = null
                            R.string.requests_denied
                        }
                        else -> R.string.chats_failed
                    }
                }
            }
        }
    }
    fun observe() = backend.observe { changed, available ->
        liveUnavailable = !available
        if (available && changed != null) unread?.changed(changed)
        if (conversation != null) {
            if (available) conversation?.changed(changed)
            return@observe
        }
        if (available && (changed == null || revision == null || changed > revision!!)) {
            if (loading) {
                if (changed == null) recheck = true
                else pendingRevision = maxOf(pendingRevision ?: 0, changed)
            } else refresh()
        }
    }
}
