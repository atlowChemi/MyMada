package atlow.mymadaadmin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.tasks.Task
import dev.mymada.common.DeviceRegistration
import dev.mymada.common.DeviceSession

internal class AdminAccount(val uid: String, val email: String? = null, val bearer: (Boolean) -> Task<String>)
internal enum class LoginState { SignedOut, Checking, Rechecking, Ready, Denied, Unavailable, SigningOut, CleanupFailed }

/** Auth and UI belong to this app; registration only sees owner-bound operations. */
internal class AdminSession(
    private val current: () -> AdminAccount?,
    private val authenticate: (String) -> Task<AdminAccount>,
    private val signOut: () -> Unit,
    private val authorize: (AdminAccount) -> Task<Set<String>>,
    private val device: (AdminAccount) -> DeviceSession,
    private val registration: DeviceRegistration,
    private val pendingLogout: () -> String?,
    private val saveLogout: (String?) -> Unit,
    private val redeemInvitation: (AdminAccount, AdminInvitationLink) -> Task<Unit> = { account, link ->
        AdminApi(account).call("POST", "/api/admin/invitations/${link.id}/accept",
            org.json.JSONObject().put("token", link.token)).mapAdminResult { Unit }
    },
) {
    var invitation by mutableStateOf<AdminInvitationLink?>(null); private set
    var invitationError by mutableStateOf<Int?>(null); private set
    var acceptingInvitation by mutableStateOf(false); private set
    private var invitationAttempt = 0
    fun openInvitation(link: AdminInvitationLink) {
        invitationAttempt++; acceptingInvitation = false
        invitation = link; invitationError = null
    }
    fun dismissInvitation() {
        invitationAttempt++; acceptingInvitation = false
        invitation = null; invitationError = null
    }
    fun acceptInvitation() {
        val link = invitation ?: return
        val account = current() ?: return
        if (acceptingInvitation || signingIn || pendingLogout() != null ||
            state in listOf(LoginState.Checking, LoginState.Rechecking, LoginState.SigningOut, LoginState.CleanupFailed)) return
        val attempt = ++invitationAttempt
        acceptingInvitation = true; invitationError = null
        redeemInvitation(account, link).addOnCompleteListener {
            if (attempt != invitationAttempt || current()?.uid != account.uid || pendingLogout() != null) return@addOnCompleteListener
            acceptingInvitation = false
            if (it.isSuccessful) { dismissInvitation(); refresh() }
            else invitationError = when ((it.exception as? AdminApiException)?.status) {
                400, 409 -> R.string.invites_unavailable
                401, 403 -> R.string.invites_identity_error
                else -> R.string.invites_accept_failed
            }
        }
    }
    val navigation = AdminNavigation()
    var grants by mutableStateOf(emptySet<String>()); private set
    private var loginState by mutableStateOf(LoginState.SignedOut)
    var state: LoginState
        get() = loginState
        private set(value) {
            loginState = value
            if (value !in listOf(LoginState.Ready, LoginState.Rechecking)) {
                navigation.clear()
                grants = emptySet()
            }
        }
    var uid by mutableStateOf<String?>(null)
        private set
    private var generation = 0
    private var signingIn = false
    fun account(): AdminAccount? = current()?.takeIf { state == LoginState.Ready && it.uid == uid }
    // Invitees may be signed in but not yet authorized to open the Admin app.
    val invitationEmail get() = current()?.takeIf { invitation != null && it.uid == uid }?.email

    fun signInUnavailable() {
        if (pendingLogout() == null && current() == null) state = LoginState.Unavailable
    }

    fun login(googleToken: String) {
        if (signingIn || state == LoginState.SigningOut) return
        if (current() != null && pendingLogout() == null) return
        signingIn = true
        state = LoginState.Checking
        val request = ++generation
        authenticate(googleToken).addOnCompleteListener { result ->
            signingIn = false
            if (request != generation || pendingLogout() != null) {
                state = LoginState.CleanupFailed
                logout()
            } else if (result.isSuccessful) {
                check(result.result)
            } else state = LoginState.Unavailable
        }
    }

    fun refresh() {
        if (signingIn || state == LoginState.SigningOut) return
        if (pendingLogout() != null) { logout(preserveInvitation = invitation != null); return }
        val account = current()
        if (account == null) {
            invitationAttempt++; acceptingInvitation = false
            generation++
            uid = null
            state = LoginState.SignedOut
        } else check(account)
    }

    private fun check(account: AdminAccount) {
        if (uid != account.uid) { invitationAttempt++; acceptingInvitation = false }
        val request = ++generation
        val retaining = uid == account.uid && state in listOf(LoginState.Ready, LoginState.Rechecking)
        uid = account.uid
        state = if (retaining) LoginState.Rechecking else LoginState.Checking
        authorize(account).addOnCompleteListener { result ->
            if (request != generation || current()?.uid != account.uid) return@addOnCompleteListener
            state = if (result.isSuccessful) LoginState.Ready
                else if ((result.exception as? AdminApiException)?.status == 403) LoginState.Denied
                else LoginState.Unavailable
            if (state == LoginState.Ready) {
                grants = result.result
                if ("chat:view_all" !in grants) navigation.unread = null
                else if (navigation.unread == null) navigation.unread = AdminUnread()
                if ("vitals:write" !in grants) navigation.vitals = null
                if ("dictionary:view" !in grants) navigation.dictionary = null
                else if (retaining) navigation.dictionary?.refresh()
                registration.retry(device(account))
                if (retaining) navigation.users?.let { store -> store.refresh(); store.selected?.let(store::open) }
                if (retaining) navigation.invitations?.let { store -> store.selected?.let(store::open) }
                if (retaining) navigation.chats?.refresh()
            }
        }
    }

    fun tokenChanged() {
        if (pendingLogout() != null) { if (state != LoginState.SigningOut) logout(preserveInvitation = invitation != null); return }
        val account = current() ?: return
        if (state == LoginState.Ready && account.uid == uid) registration.retry(device(account))
    }

    fun logout(preserveInvitation: Boolean = false) {
        if (state == LoginState.SigningOut) return
        invitationAttempt++; acceptingInvitation = false
        if (!preserveInvitation) dismissInvitation()
        generation++
        uid = null
        state = LoginState.SigningOut
        val account = current()
        // Persist before waiting for any outstanding sign-in or device upload.
        val pending = pendingLogout() ?: account?.uid.orEmpty().also(saveLogout)
        if (signingIn) return
        if (account == null && pending.isEmpty()) {
            signOut()
            saveLogout(null)
            state = LoginState.SignedOut
            return
        }
        if (account == null || (pending.isNotEmpty() && pending != account.uid)) {
            state = LoginState.CleanupFailed
            return
        }
        registration.revoke(device(account)).addOnCompleteListener { result ->
            if (result.isSuccessful) {
                signOut()
                saveLogout(null)
                state = LoginState.SignedOut
            } else state = LoginState.CleanupFailed
        }
    }
}
