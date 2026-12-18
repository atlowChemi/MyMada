package atlow.mymadaadmin

import android.net.Uri
import androidx.compose.runtime.*
import com.google.android.gms.tasks.Task
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal class AdminInvitationLink(val id: String, val token: String) {
    companion object {
        fun parse(uri: Uri?): AdminInvitationLink? = runCatching {
            requireNotNull(uri)
            val origin = Uri.parse(BuildConfig.BACKEND_URL)
            require(uri.scheme == "https" && uri.host == origin.host && uri.port == origin.port &&
                uri.userInfo == null && uri.path == "/admin-invite" && uri.query == null)
            val fragment = requireNotNull(uri.encodedFragment)
            require(fragment.length <= 150)
            val fields = Uri.parse("https://invite.invalid/?$fragment")
            require(fields.queryParameterNames == setOf("id", "token"))
            require(fields.getQueryParameters("id").size == 1 && fields.getQueryParameters("token").size == 1)
            val id = requireNotNull(fields.getQueryParameter("id"))
            val token = requireNotNull(fields.getQueryParameter("token"))
            require(UUID.fromString(id).toString() == id && UUID.fromString(id).version() == 4)
            require(token.matches(Regex("[A-Za-z0-9_-]{43}")))
            AdminInvitationLink(id, token)
        }.getOrNull()
    }
}

internal data class AdminInvitation(val id: String, val email: String, val inviter: String,
    val grants: Set<String>, val status: String, val expires: Long, val sent: Boolean,
    val deliveryError: Boolean, val resends: Int)
internal data class AdminInvitationPage(val rows: List<AdminInvitation>, val next: String?,
    val actor: String, val grants: Set<String>)
internal interface AdminInvitationsBackend {
    fun page(after: String?): Task<AdminInvitationPage>
    fun create(id: String, email: String, grants: Set<String>): Task<Unit>
    fun resend(id: String, operation: String): Task<Unit>
    fun revoke(id: String): Task<Unit>
}
internal class AdminInvitationsApi(private val api: AdminApi) : AdminInvitationsBackend {
    private fun JSONArray.strings() = (0 until length()).map { getString(it) }.toSet()
    override fun page(after: String?) = api.call("GET", "/api/admin/invitations" +
        (after?.let { "?after=${Uri.encode(it)}" } ?: "")).continueWith { result ->
        if (!result.isSuccessful) throw requireNotNull(result.exception)
        val json = result.result
        val rows = json.getJSONArray("invitations")
        AdminInvitationPage((0 until rows.length()).map { i ->
            rows.getJSONObject(i).let { row ->
                AdminInvitation(row.getString("id"), row.getString("email"), row.getString("inviter_uid"),
                    row.getJSONArray("permissions").strings(), row.getString("status"), row.getLong("expires_at"),
                    !row.isNull("sent_at"), !row.isNull("last_error"), row.getInt("resend_count"))
            }
        }, if (json.isNull("next")) null else json.getString("next"), json.getString("actor_uid"),
            json.getJSONArray("actor_permissions").strings())
    }
    private fun post(path: String, body: JSONObject) = api.call("POST", "/api/admin/invitations$path", body).continueWith {
        if (!it.isSuccessful) throw requireNotNull(it.exception)
        Unit
    }
    override fun create(id: String, email: String, grants: Set<String>) =
        post("", JSONObject().put("id", id).put("email", email).put("permissions", JSONArray(grants.sorted())))
    override fun resend(id: String, operation: String) =
        post("/${Uri.encode(id)}/resend", JSONObject().put("id", operation))
    override fun revoke(id: String) = post("/${Uri.encode(id)}/revoke", JSONObject())
}

internal class AdminInvitations(private val backend: AdminInvitationsBackend) {
    var rows by mutableStateOf(emptyList<AdminInvitation>()); private set
    var actor by mutableStateOf(""); private set
    var grants by mutableStateOf(emptySet<String>()); private set
    var email by mutableStateOf("")
    var draft by mutableStateOf(emptySet<String>()); private set
    var composing by mutableStateOf(false)
    var loading by mutableStateOf(false); private set
    var saving by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var notice by mutableStateOf<Int?>(null); private set
    private var next: String? = null
    private var started = false
    private var generation = 0
    private var creation: Triple<String, Set<String>, String>? = null
    private val resends = mutableMapOf<String, String>()
    val canInvite get() = "admin_permissions:view" in grants && "admin_permissions:invite" in grants
    val canDelete get() = canInvite && "admin_permissions:delete" in grants
    val valid get() = email.trim().matches(Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) && email.trim().length <= 254 &&
        draft.isNotEmpty() && draft.all { it in grants } &&
        ("codes:approve" !in draft || "codes:view" in draft) &&
        (draft.none { it in setOf("admin_permissions:add", "admin_permissions:delete", "admin_permissions:invite") } || "admin_permissions:view" in draft)

    fun canToggle(grant: String): Boolean {
        if (!canInvite || saving || grant !in grants || grant == "chat:view") return false
        return when (grant) {
            "codes:approve" -> "codes:view" in draft
            "codes:view" -> "codes:approve" !in draft
            "admin_permissions:add", "admin_permissions:delete", "admin_permissions:invite" -> "admin_permissions:view" in draft
            "admin_permissions:view" -> draft.none { it in setOf("admin_permissions:add", "admin_permissions:delete", "admin_permissions:invite") }
            else -> true
        }
    }
    fun toggle(grant: String) { if (canToggle(grant)) draft = if (grant in draft) draft - grant else draft + grant }
    fun start() { if (!started && !loading && error == null) loadMore() }
    fun refresh() {
        generation++; loading = false; started = false; next = null
        rows = emptyList(); grants = emptySet()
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
                rows = (rows + it.result.rows).distinctBy { row -> row.id }
                actor = it.result.actor; grants = it.result.grants
                next = it.result.next; started = true
            } else fail(it.exception)
        }
    }
    fun send() {
        if (saving || !canInvite || !valid) return
        val address = email.trim()
        val operation = creation?.takeIf { it.first == address && it.second == draft }
            ?: Triple(address, draft, UUID.randomUUID().toString()).also { creation = it }
        write(backend.create(operation.third, address, draft)) {
            creation = null; email = ""; draft = emptySet(); composing = false
            notice = R.string.invites_queued
        }
    }
    fun resend(row: AdminInvitation) {
        if (saving || !canInvite || row.inviter != actor || row.grants.any { it !in grants } ||
            row.status !in setOf("pending", "expired") || row.resends >= 3) return
        val op = resends.getOrPut(row.id) { UUID.randomUUID().toString() }
        write(backend.resend(row.id, op)) { resends.remove(row.id); notice = R.string.invites_queued }
    }
    fun revoke(row: AdminInvitation) {
        if (saving || !canDelete || row.status !in setOf("pending", "expired")) return
        write(backend.revoke(row.id)) { notice = R.string.invites_revoked }
    }
    private fun write(task: Task<Unit>, success: () -> Unit) {
        saving = true; error = null; notice = null
        task.addOnCompleteListener {
            saving = false
            if (it.isSuccessful) { success(); refresh() } else fail(it.exception)
        }
    }
    private fun fail(exception: Exception?) {
        error = when ((exception as? AdminApiException)?.status) {
            400 -> R.string.invites_invalid
            401, 403 -> R.string.invites_forbidden
            409 -> R.string.invites_conflict
            503 -> R.string.invites_unconfigured
            else -> R.string.invites_failed
        }
        if ((exception as? AdminApiException)?.status in listOf(401, 403)) {
            rows = emptyList(); grants = emptySet()
        }
    }
}
