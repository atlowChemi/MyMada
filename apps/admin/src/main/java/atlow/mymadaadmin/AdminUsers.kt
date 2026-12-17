package atlow.mymadaadmin

import android.net.Uri
import androidx.compose.runtime.*
import com.google.android.gms.tasks.Task
import org.json.JSONArray
import org.json.JSONObject

internal data class AdminUser(val uid: String, val name: String?, val permissions: Set<String>, val revision: String,
    val email: String? = null)
internal data class AdminUserDetail(val user: AdminUser, val actor: String, val grants: Set<String>)
internal data class AdminUserPage(val rows: List<AdminUser>, val next: String?)
internal interface AdminUsersBackend {
    fun page(after: String?): Task<AdminUserPage>
    fun detail(uid: String): Task<AdminUserDetail>
    fun save(user: AdminUser, grants: Set<String>): Task<Unit>
    fun rename(name: String): Task<Unit> = com.google.android.gms.tasks.Tasks.forException(UnsupportedOperationException())
}

internal class AdminUsersApi(private val api: AdminApi) : AdminUsersBackend {
    private fun JSONObject.strings(key: String): Set<String> = getJSONArray(key).let { values ->
        (0 until values.length()).map { values.getString(it) }.toSet()
    }
    private fun JSONObject.user() = AdminUser(getString("uid"),
        if (isNull("name")) null else getString("name"), strings("permissions"), getString("revision"),
        if (isNull("email")) null else getString("email"))
    override fun page(after: String?) = api.call("GET", "/api/admin/permissions" +
        (after?.let { "?after=${Uri.encode(it)}" } ?: "")).continueWith {
        if (!it.isSuccessful) throw requireNotNull(it.exception)
        val json = it.result
        val rows = json.getJSONArray("users")
        AdminUserPage((0 until rows.length()).map { i -> rows.getJSONObject(i).user() },
            if (json.isNull("next")) null else json.getString("next"))
    }
    override fun detail(uid: String) = api.call("GET", "/api/admin/permissions/${Uri.encode(uid)}").continueWith {
        if (!it.isSuccessful) throw requireNotNull(it.exception)
        AdminUserDetail(it.result.user(), it.result.getString("actor_uid"), it.result.strings("actor_permissions"))
    }
    override fun save(user: AdminUser, grants: Set<String>) = api.call("PUT",
        "/api/admin/permissions/${Uri.encode(user.uid)}",
        JSONObject().put("revision", user.revision).put("permissions", JSONArray(grants.toList()))).continueWith {
        if (!it.isSuccessful) throw requireNotNull(it.exception)
        Unit
    }
    override fun rename(name: String) = api.call("PATCH", "/api/profile", JSONObject().put("name", name)).continueWith {
        if (!it.isSuccessful) throw requireNotNull(it.exception)
        Unit
    }
}

internal class AdminUsers(private val backend: AdminUsersBackend) {
    val listState = androidx.compose.foundation.lazy.LazyListState()
    var rows by mutableStateOf(emptyList<AdminUser>()); private set
    var selected by mutableStateOf<String?>(null); private set
    var detail by mutableStateOf<AdminUserDetail?>(null); private set
    var draft by mutableStateOf(emptySet<String>()); private set
    var nameDraft by mutableStateOf("")
    var loading by mutableStateOf(false); private set
    var editing by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    private var next: String? = null
    private var started = false
    private var generation = 0
    private var detailGeneration = 0
    val refreshing: Boolean get() = loading && !started

    fun start() { if (!started && !loading && error == null) loadMore() }
    fun refresh() {
        generation++; loading = false; rows = emptyList(); next = null; started = false
        loadMore()
    }
    fun loadMore() {
        if (loading || (started && next == null)) return
        val request = generation
        loading = true; error = null
        backend.page(next).addOnCompleteListener {
            if (request != generation) return@addOnCompleteListener
            loading = false
            if (it.isSuccessful) {
                rows = (rows + it.result.rows).distinctBy { row -> row.uid }
                next = it.result.next; started = true
            } else fail(it.exception)
        }
    }
    fun open(uid: String) {
        val request = ++detailGeneration
        selected = uid; detail = null; editing = true; error = null
        backend.detail(uid).addOnCompleteListener {
            if (request != detailGeneration) return@addOnCompleteListener
            editing = false
            if (it.isSuccessful) {
                detail = it.result; draft = it.result.user.permissions
                nameDraft = it.result.user.name.orEmpty()
            }
            else fail(it.exception)
        }
    }
    fun close() { detailGeneration++; selected = null; detail = null; editing = false; error = null }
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
        if (grant in draft && ((grant == "codes:view" && "codes:approve" in draft) ||
            (grant == "admin_permissions:view" && draft.any { it in setOf("admin_permissions:add", "admin_permissions:delete", "admin_permissions:invite") })))
            return R.string.users_remove_dependents
        if (grant !in draft && ((grant == "codes:approve" && "codes:view" !in draft) ||
            (grant in setOf("admin_permissions:add", "admin_permissions:delete", "admin_permissions:invite") && "admin_permissions:view" !in draft)))
            return R.string.users_add_prerequisite
        return if (editing) R.string.users_saving else null
    }
    fun canChange(grant: String) = disabledReason(grant) == null
    fun toggle(grant: String) {
        if (canChange(grant)) draft = if (grant in draft) draft - grant else draft + grant
    }
    val valid: Boolean get() = ("codes:approve" !in draft || "codes:view" in draft) &&
        (draft.none { it in setOf("admin_permissions:add", "admin_permissions:delete", "admin_permissions:invite") } ||
            "admin_permissions:view" in draft)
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
    fun rename() {
        val current = detail ?: return
        val name = nameDraft.trim()
        if (editing || current.actor != current.user.uid || name.isEmpty() || name.length > 200) return
        val request = detailGeneration
        editing = true; error = null
        backend.rename(name).addOnCompleteListener {
            if (request != detailGeneration) return@addOnCompleteListener
            editing = false
            if (it.isSuccessful) {
                val updated = current.user.copy(name = name)
                detail = current.copy(user = updated)
                rows = rows.map { row -> if (row.uid == updated.uid) updated else row }
                nameDraft = name
            } else fail(it.exception)
        }
    }
    private fun fail(exception: Exception?) {
        error = when ((exception as? AdminApiException)?.status) {
            401, 403 -> R.string.requests_denied
            409 -> R.string.requests_conflict
            else -> R.string.requests_failed
        }
        if ((exception as? AdminApiException)?.status in listOf(401, 403)) {
            rows = emptyList(); detail = null
        }
    }
}
