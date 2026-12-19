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
internal interface AdminChatsBackend {
    fun page(filter: ChatFilter, after: String?): Task<ChatPage>
    fun observe(changed: (Long?, Boolean) -> Unit): Closeable
}
internal class AdminChatsApi(private val app: Application, private val account: AdminAccount,
    private val api: AdminApi = AdminApi(account)) : AdminChatsBackend {
    override fun page(filter: ChatFilter, after: String?) =
        api.call("GET", "/api/admin/chats?filter=${filter.wire}" +
            (after?.let { "&after=${URLEncoder.encode(it, "UTF-8")}" } ?: "")).continueWith {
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
internal class AdminChats(private val backend: AdminChatsBackend) {
    var listState = LazyListState(); private set
    var filter by mutableStateOf(ChatFilter.All); private set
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
        rows = emptyList()
        listState = LazyListState()
        refresh()
    }
    fun refresh() {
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
        backend.page(filter, after).addOnCompleteListener { result ->
            if (request != generation) return@addOnCompleteListener
            if (result.isSuccessful) {
                val page = result.result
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
        if (available && (changed == null || revision == null || changed > revision!!)) {
            if (loading) {
                if (changed == null) recheck = true
                else pendingRevision = maxOf(pendingRevision ?: 0, changed)
            } else refresh()
        }
    }
}
