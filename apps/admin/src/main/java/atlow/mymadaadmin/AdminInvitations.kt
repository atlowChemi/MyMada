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
internal data class AdminInvitationDetail(val invitation: AdminInvitation, val actor: String, val grants: Set<String>)
internal fun JSONObject.invitation() = AdminInvitation(getString("id"), getString("email"), getString("inviter_uid"),
    getJSONArray("permissions").let { values -> (0 until values.length()).map { values.getString(it) }.toSet() },
    getString("status"), getLong("expires_at"), !isNull("sent_at"), !isNull("last_error"), getInt("resend_count"))
internal interface AdminInvitationsBackend {
    fun detail(id: String): Task<AdminInvitationDetail>
    fun create(id: String, email: String, grants: Set<String>): Task<Unit>
    fun resend(id: String, operation: String): Task<Unit>
    fun revoke(id: String): Task<Unit>
}
internal class AdminInvitationsApi(private val api: AdminApi) : AdminInvitationsBackend {
    private fun JSONArray.strings() = (0 until length()).map { getString(it) }.toSet()
    private fun post(path: String, body: JSONObject) = api.call("POST", "/api/admin/invitations$path", body).continueWith {
        if (!it.isSuccessful) throw requireNotNull(it.exception)
        Unit
    }
    override fun detail(id: String) = api.call("GET", "/api/admin/invitations/${Uri.encode(id)}").continueWith {
        if (!it.isSuccessful) throw requireNotNull(it.exception)
        val json = it.result
        AdminInvitationDetail(json.invitation(), json.getString("actor_uid"), json.getJSONArray("actor_permissions").strings())
    }
    override fun create(id: String, email: String, grants: Set<String>) =
        post("", JSONObject().put("id", id).put("email", email).put("permissions", JSONArray(grants.sorted())))
    override fun resend(id: String, operation: String) =
        post("/${Uri.encode(id)}/resend", JSONObject().put("id", operation))
    override fun revoke(id: String) = post("/${Uri.encode(id)}/revoke", JSONObject())
}

internal class AdminInvitations(private val backend: AdminInvitationsBackend, private val changed: () -> Unit = {}) {
    var actor by mutableStateOf(""); private set
    var grants by mutableStateOf(emptySet<String>()); private set
    var email by mutableStateOf("")
    var draft by mutableStateOf(emptySet<String>()); private set
    var composing by mutableStateOf(false)
    var selected by mutableStateOf<String?>(null); private set
    var detail by mutableStateOf<AdminInvitation?>(null); private set
    var detailLoading by mutableStateOf(false); private set
    private var detailGeneration = 0
    var saving by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var notice by mutableStateOf<Int?>(null); private set
    private var creation: Triple<String, Set<String>, String>? = null
    private val resends = mutableMapOf<String, String>()
    val canInvite get() = "admin_permissions:view" in grants && "admin_permissions:invite" in grants
    val canDelete get() = canInvite && "admin_permissions:delete" in grants
    fun authority(actor: String, grants: Set<String>) { this.actor = actor; this.grants = grants }
    fun compose() { if (canInvite && !saving) { close(); composing = true } }
    fun close() { detailGeneration++; selected = null; detail = null; composing = false; detailLoading = false; error = null }
    fun open(id: String) {
        val request = ++detailGeneration
        selected = id; detail = null; detailLoading = true; error = null
        backend.detail(id).addOnCompleteListener {
            if (request != detailGeneration) return@addOnCompleteListener
            detailLoading = false
            if (it.isSuccessful) {
                detail = it.result.invitation; actor = it.result.actor; grants = it.result.grants
            } else fail(it.exception)
        }
    }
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
        val request = detailGeneration
        saving = true; error = null; notice = null
        task.addOnCompleteListener {
            saving = false
            if (request != detailGeneration) {
                changed()
                return@addOnCompleteListener
            }
            if (it.isSuccessful) {
                success(); changed()
                selected?.let(::open)
            } else {
                fail(it.exception)
                if ((it.exception as? AdminApiException)?.status in listOf(401, 403, 409)) detail = null
            }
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
            detail = null; grants = emptySet()
        }
    }
}
