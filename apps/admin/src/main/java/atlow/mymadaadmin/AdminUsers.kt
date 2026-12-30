package atlow.mymadaadmin

import android.net.Uri
import androidx.compose.runtime.*
import com.google.android.gms.tasks.Task
import org.json.JSONArray
import org.json.JSONObject

internal val adminPermissionLabels = mapOf(
    "alert:view" to R.string.permission_alert_view,
    "chat:view_all" to R.string.permission_chat_all,
    "chat:reply" to R.string.permission_chat_reply,
    "chat:delete" to R.string.permission_chat_delete,
    "codes:view" to R.string.permission_codes_view,
    "codes:approve" to R.string.permission_codes_approve,
    "dictionary:view" to R.string.permission_dictionary_view,
    "dictionary:approve" to R.string.permission_dictionary_approve,
    "vitals:write" to R.string.permission_vitals_write,
    "admin_permissions:view" to R.string.permission_admin_view,
    "admin_permissions:add" to R.string.permission_admin_add,
    "admin_permissions:delete" to R.string.permission_admin_delete,
    "admin_permissions:invite" to R.string.permission_admin_invite,
)

private val prerequisites = mapOf(
    "codes:approve" to "codes:view",
    "dictionary:approve" to "dictionary:view",
    "admin_permissions:add" to "admin_permissions:view",
    "admin_permissions:delete" to "admin_permissions:view",
    "admin_permissions:invite" to "admin_permissions:view",
)

internal fun Set<String>.hasPrerequisites() = prerequisites.all { (grant, required) ->
    grant !in this || required in this
}

internal fun Set<String>.toggling(grant: String) = if (grant in this) this - grant else this + grant

internal data class AdminUser(val uid: String, val name: String?, val permissions: Set<String>, val revision: String,
    val email: String? = null)
internal data class AdminUserDetail(val user: AdminUser, val actor: String, val grants: Set<String>)
internal enum class UserFilter(val wire: String, val label: Int) {
    All("all", R.string.requests_all), Users("users", R.string.users_existing),
    Pending("pending", R.string.users_pending_invitations), Accepted("accepted", R.string.users_accepted_invitations),
    Expired("expired", R.string.users_expired_invitations), Revoked("revoked", R.string.users_revoked_invitations),
}
internal data class AdminDirectoryEntry(val user: AdminUser? = null, val invitation: AdminInvitation? = null,
    val stableKey: String? = null) {
    init { require((user == null) != (invitation == null)) }
    val tag get() = user?.let { "user-${it.uid}" } ?: "invitation-${requireNotNull(invitation).id}"
    val key get() = stableKey ?: tag
}
internal data class AdminUserPage(val rows: List<AdminDirectoryEntry>, val next: String?,
    val actor: String = "", val grants: Set<String> = emptySet(), val nextExpiry: Long? = null,
    val asOf: Long = System.currentTimeMillis())
internal interface AdminUsersBackend {
    fun profileName(): Task<String> = com.google.android.gms.tasks.Tasks.forException(UnsupportedOperationException())
    fun page(filter: UserFilter, after: String?): Task<AdminUserPage>
    fun detail(uid: String): Task<AdminUserDetail>
    fun save(user: AdminUser, grants: Set<String>): Task<Unit>
    fun rename(name: String): Task<Unit> = com.google.android.gms.tasks.Tasks.forException(UnsupportedOperationException())
}

internal class AdminUsersApi(private val api: AdminApi) : AdminUsersBackend {
    override fun profileName() = api.call("GET", "/api/profile").mapAdminResult {
        if (it.isNull("name")) "" else it.getString("name")
    }
    private fun JSONObject.strings(key: String): Set<String> = getJSONArray(key).let { values ->
        (0 until values.length()).map { values.getString(it) }.toSet()
    }
    private fun JSONObject.user() = AdminUser(getString("uid"),
        if (isNull("name")) null else getString("name"), strings("permissions"), getString("revision"),
        if (isNull("email")) null else getString("email"))
    override fun page(filter: UserFilter, after: String?) = api.call("GET", "/api/admin/users?filter=${filter.wire}" +
        (after?.let { "&after=${Uri.encode(it)}" } ?: "")).mapAdminResult { json ->
        val rows = json.getJSONArray("entries")
        AdminUserPage((0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            when (row.getString("kind")) {
                "user" -> AdminDirectoryEntry(user = row.getJSONObject("user").user(), stableKey = row.getString("key"))
                "invitation" -> AdminDirectoryEntry(invitation = row.getJSONObject("invitation").invitation(), stableKey = row.getString("key"))
                else -> error("Unknown directory entry")
            }
        }, if (json.isNull("next")) null else json.getString("next"),
            json.getString("actor_uid"), json.strings("actor_permissions"),
            if (json.isNull("nextExpiry")) null else json.getLong("nextExpiry"), json.getLong("asOf"))
    }
    override fun detail(uid: String) = api.call("GET", "/api/admin/permissions/${Uri.encode(uid)}").mapAdminResult { json ->
        AdminUserDetail(json.user(), json.getString("actor_uid"), json.strings("actor_permissions"))
    }
    override fun save(user: AdminUser, grants: Set<String>) = api.call("PUT",
        "/api/admin/permissions/${Uri.encode(user.uid)}",
        JSONObject().put("revision", user.revision).put("permissions", JSONArray(grants.toList())).apply {
            if ("alert:view" in user.permissions && "alert:view" !in grants) put("revoke_alert_view", true)
        }).mapAdminResult { Unit }
    override fun rename(name: String) =
        api.call("PATCH", "/api/profile", JSONObject().put("name", name)).mapAdminResult { Unit }
}

internal class AdminProfile(private val backend: AdminUsersBackend, initialName: String? = null,
    private val onFailure: (Exception?) -> Unit = {}, private val onSaved: (String) -> Unit = {}) {
    var name by mutableStateOf(initialName); private set
    var draft by mutableStateOf(initialName.orEmpty())
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    val canSave get() = !busy && name != null && draft.trim().let { it.length in 1..200 && it != name }

    fun load() {
        if (busy || name != null) return
        busy = true
        error = null
        backend.profileName().addOnCompleteListener {
            busy = false
            if (it.isSuccessful) { name = it.result; draft = it.result }
            else failed(it.exception)
        }
    }

    fun save() {
        if (!canSave) return
        val next = draft.trim()
        busy = true
        error = null
        backend.rename(next).addOnCompleteListener {
            busy = false
            if (it.isSuccessful) { name = next; draft = next; onSaved(next) }
            else failed(it.exception)
        }
    }

    private fun failed(cause: Exception?) {
        onFailure(cause)
        error = if ((cause as? AdminApiException)?.status in listOf(401, 403)) {
            name = null
            draft = ""
            R.string.requests_denied
        } else R.string.requests_failed
    }
}

internal class AdminUsers(private val backend: AdminUsersBackend,
    private val authorityChanged: (String, Set<String>) -> Unit = { _, _ -> }) {
    var listState = androidx.compose.foundation.lazy.LazyListState(); private set
    val filterScroll = androidx.compose.foundation.ScrollState(0)
    var filter by mutableStateOf(UserFilter.All); private set
    var entries by mutableStateOf(emptyList<AdminDirectoryEntry>()); private set
    val rows get() = entries.mapNotNull { it.user }
    var actor by mutableStateOf(""); private set
    var grants by mutableStateOf(emptySet<String>()); private set
    var expiryDelay by mutableStateOf<Long?>(null); private set
    var selected by mutableStateOf<String?>(null); private set
    var detail by mutableStateOf<AdminUserDetail?>(null); private set
    var draft by mutableStateOf(emptySet<String>()); private set
    var selfProfile by mutableStateOf<AdminProfile?>(null); private set
    var loading by mutableStateOf(false); private set
    var editing by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    private var next: String? = null
    private var started = false
    private var generation = 0
    private var detailGeneration = 0
    val refreshing: Boolean get() = loading && !started

    fun start() { if (!started && !loading && error == null) loadMore() }
    fun selectFilter(value: UserFilter) {
        if (filter == value) return
        filter = value; entries = emptyList(); listState = androidx.compose.foundation.lazy.LazyListState(); refresh()
    }
    fun refresh() {
        generation++; loading = false; next = null; started = false; expiryDelay = null
        grants = emptySet(); authorityChanged(actor, grants)
        loadMore()
    }
    fun loadMore() {
        if (loading || (started && next == null)) return
        val request = generation
        loading = true; error = null
        backend.page(filter, next).addOnCompleteListener {
            if (request != generation) return@addOnCompleteListener
            loading = false
            if (it.isSuccessful) {
                entries = ((if (started) entries else emptyList()) + it.result.rows).distinctBy { row -> row.key }
                actor = it.result.actor; grants = it.result.grants
                authorityChanged(actor, grants)
                if (!started) expiryDelay = it.result.nextExpiry?.let { expiry ->
                    android.os.SystemClock.elapsedRealtime() + (expiry - it.result.asOf).coerceAtLeast(0)
                }
                next = it.result.next; started = true
            } else if ((it.exception as? AdminApiException)?.status == 409) refresh()
            else fail(it.exception)
        }
    }
    fun open(uid: String) {
        val request = ++detailGeneration
        selfProfile = null
        selected = uid; detail = null; editing = true; error = null
        backend.detail(uid).addOnCompleteListener {
            if (request != detailGeneration) return@addOnCompleteListener
            editing = false
            if (it.isSuccessful) {
                detail = it.result; draft = it.result.user.permissions
                val current = it.result
                if (current.actor == uid && current.user.uid == uid) {
                    selfProfile = AdminProfile(backend, current.user.name.orEmpty(),
                        onFailure = { cause -> if (request == detailGeneration) fail(cause) }) { name ->
                        if (request == detailGeneration) {
                            val updated = current.user.copy(name = name)
                            detail = current.copy(user = updated)
                            entries = entries.map { row -> if (row.user?.uid == uid) row.copy(user = updated) else row }
                        }
                    }
                }
            }
            else fail(it.exception)
        }
    }
    fun close() { detailGeneration++; selected = null; detail = null; selfProfile = null; editing = false; error = null }
    fun disabledReason(grant: String): Int? {
        val current = detail ?: return R.string.requests_denied
        if (current.actor == current.user.uid) return R.string.users_self
        if ("admin_permissions:view" !in current.grants) return R.string.users_need_view
        if (grant == "dispatch:read") return R.string.users_volunteer_grant
        if (grant in current.user.permissions) {
            if ("admin_permissions:delete" !in current.grants) return R.string.users_need_delete
        } else {
            if ("admin_permissions:add" !in current.grants) return R.string.users_need_add
            if (grant !in current.grants) return R.string.users_need_possession
        }
        if (!draft.toggling(grant).hasPrerequisites())
            return if (grant in draft) R.string.users_remove_dependents else R.string.users_add_prerequisite
        return if (editing) R.string.users_saving else null
    }
    fun canChange(grant: String) = disabledReason(grant) == null
    fun toggle(grant: String) {
        if (canChange(grant)) draft = draft.toggling(grant)
    }
    val valid: Boolean get() = draft.hasPrerequisites()
    fun save() {
        val current = detail ?: return
        if (editing || !valid || draft == current.user.permissions || current.actor == current.user.uid) return
        val request = detailGeneration
        editing = true; error = null
        backend.save(current.user, draft).addOnCompleteListener {
            if (request != detailGeneration) return@addOnCompleteListener
            editing = false
            if (it.isSuccessful) { refresh(); open(current.user.uid) }
            else {
                fail(it.exception)
                // Require a fresh snapshot after any failed write, including ambiguous transport failures.
                detail = null
            }
        }
    }
    private fun fail(exception: Exception?) {
        error = when ((exception as? AdminApiException)?.status) {
            401, 403 -> R.string.requests_denied
            409 -> R.string.requests_conflict
            else -> R.string.requests_failed
        }
        if ((exception as? AdminApiException)?.status in listOf(401, 403)) {
            entries = emptyList(); grants = emptySet(); detail = null; selfProfile = null
            authorityChanged(actor, grants)
        }
    }
}
