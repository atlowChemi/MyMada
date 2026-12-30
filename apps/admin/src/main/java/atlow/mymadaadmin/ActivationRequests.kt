package atlow.mymadaadmin

import androidx.compose.runtime.*
import com.google.android.gms.tasks.Task
import java.io.Closeable

internal enum class RequestFilter(val wire: String, val label: Int) {
    All("all", R.string.requests_all), Pending("pending", R.string.requests_pending),
    Approved("approved", R.string.requests_approved), Rejected("rejected", R.string.requests_rejected),
    Expired("expired", R.string.requests_expired), Activated("activated", R.string.requests_activated),
}

internal data class ActivationRequest(
    val id: String, val name: String, val email: String, val reason: String,
    val state: String, val createdAt: Long?, val reviewedAt: Long? = null,
    val expiresAt: Long? = null, val activatedAt: Long? = null, val decisionReason: String? = null,
    val reviewerName: String? = null, val legacyKey: String? = null, val canApprove: Boolean = false,
)
internal data class RequestPage(val rows: List<ActivationRequest>, val next: String?, val revision: Long,
    val nextExpiry: Long? = null, val asOf: Long = System.currentTimeMillis())

internal interface ActivationRequestsBackend {
    fun page(filter: RequestFilter, after: String?): Task<RequestPage>
    fun detail(id: String): Task<ActivationRequest>
    fun review(id: String, decision: String, reason: String): Task<ActivationRequest>
    fun observe(changed: (Long?, Boolean) -> Unit): Closeable
}

/** In-memory pages only; generations discard callbacks from old filters/details/accounts. */
internal class ActivationRequests(private val backend: ActivationRequestsBackend) {
    var listState = androidx.compose.foundation.lazy.LazyListState(); private set
    var filter by mutableStateOf(RequestFilter.Pending); private set
    var rows by mutableStateOf(emptyList<ActivationRequest>()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var liveUnavailable by mutableStateOf(false); private set
    var detail by mutableStateOf<ActivationRequest?>(null); private set
    var selected by mutableStateOf<String?>(null); private set
    var detailLoading by mutableStateOf(false); private set
    var detailError by mutableStateOf<Int?>(null); private set
    var reviewing by mutableStateOf(false); private set
    private var generation = 0
    private var detailGeneration = 0
    private var next: String? = null
    private var started = false
    private var revision: Long? = null
    private var pendingRevision: Long? = null
    private var recheck = false
    private var nextExpiry: Long? = null
    val refreshing: Boolean get() = loading && !started

    fun start() { if (!started && !loading && error == null) loadMore() }
    fun selectFilter(value: RequestFilter) {
        if (value == filter) return
        filter = value
        rows = emptyList()
        listState = androidx.compose.foundation.lazy.LazyListState()
        refresh()
    }
    fun refresh() {
        generation++
        pendingRevision = null
        recheck = false
        next = null
        started = false
        loading = false
        error = null
        loadMore()
    }
    fun loadMore() {
        if (loading || (started && next == null)) return
        val request = generation
        loading = true
        error = null
        backend.page(filter, next).addOnCompleteListener { result ->
            if (request != generation) return@addOnCompleteListener
            loading = false
            if (result.isSuccessful) {
                val page = result.result
                rows = ((if (started) rows else emptyList()) + page.rows).distinctBy { it.id }
                next = page.next
                revision = page.revision
                if (!started) nextExpiry = page.nextExpiry?.let {
                    android.os.SystemClock.elapsedRealtime() + (it - page.asOf).coerceAtLeast(0)
                }
                started = true
                if (recheck || (pendingRevision ?: page.revision) > page.revision) refresh()
            } else if ((result.exception as? AdminApiException)?.status == 409) refresh()
            else {
                error = failure(result.exception)
                if ((result.exception as? AdminApiException)?.status in listOf(401, 403)) {
                    rows = emptyList()
                    closeDetail()
                }
            }
        }
    }
    fun observe() = backend.observe { changed, available ->
        liveUnavailable = !available
        val expired = nextExpiry?.let { it <= android.os.SystemClock.elapsedRealtime() } == true
        if (expired || (available && (changed == null || revision == null || changed > revision!!))) {
            if (!loading) refresh()
            else if (changed == null || expired) recheck = true
            else pendingRevision = maxOf(pendingRevision ?: changed, changed)
            if (!reviewing) selected?.let(::openDetail)
        }
    }
    fun openDetail(id: String) {
        val request = ++detailGeneration
        selected = id
        detail = null
        detailLoading = true
        detailError = null
        backend.detail(id).addOnCompleteListener {
            if (request != detailGeneration) return@addOnCompleteListener
            detailLoading = false
            if (it.isSuccessful) detail = it.result else detailError = failure(it.exception)
        }
    }
    fun closeDetail() { detailGeneration++; selected = null; detail = null; detailError = null; reviewing = false }
    fun review(decision: String, reason: String) {
        val row = detail ?: return
        if (reviewing || !row.canApprove || row.state != "pending") return
        val request = detailGeneration
        reviewing = true
        detailError = null
        backend.review(row.id, decision, reason.trim()).addOnCompleteListener {
            if (request != detailGeneration) return@addOnCompleteListener
            reviewing = false
            if (it.isSuccessful) {
                detail = it.result
                rows = rows.map { old -> if (old.id == row.id) it.result else old }
                    .filter { updated -> filter == RequestFilter.All || updated.state == filter.wire }
                refresh()
            } else {
                detailError = failure(it.exception)
                // Never leave stale action buttons enabled after a conflict/revoked grant.
                if ((it.exception as? AdminApiException)?.status in listOf(401, 403, 409)) {
                    detail = row.copy(canApprove = false)
                    rows = emptyList()
                    refresh()
                }
            }
        }
    }
    private fun failure(error: Exception?) = when ((error as? AdminApiException)?.status) {
        401, 403 -> R.string.requests_denied
        409 -> R.string.requests_conflict
        else -> R.string.requests_failed
    }
}
