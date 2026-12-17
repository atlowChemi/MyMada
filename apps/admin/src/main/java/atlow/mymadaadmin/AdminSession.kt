package atlow.mymadaadmin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.tasks.Task
import dev.mymada.common.DeviceRegistration
import dev.mymada.common.DeviceSession

internal class AdminAccount(val uid: String, val bearer: (Boolean) -> Task<String>)
internal enum class LoginState { SignedOut, Checking, Rechecking, Ready, Denied, Unavailable, SigningOut, CleanupFailed }

/** Auth and UI belong to this app; registration only sees owner-bound operations. */
internal class AdminSession(
    private val current: () -> AdminAccount?,
    private val authenticate: (String) -> Task<AdminAccount>,
    private val signOut: () -> Unit,
    private val authorize: (AdminAccount) -> Task<Unit>,
    private val device: (AdminAccount) -> DeviceSession,
    private val registration: DeviceRegistration,
    private val pendingLogout: () -> String?,
    private val saveLogout: (String?) -> Unit,
) {
    val navigation = AdminNavigation()
    private var loginState by mutableStateOf(LoginState.SignedOut)
    var state: LoginState
        get() = loginState
        private set(value) {
            loginState = value
            if (value !in listOf(LoginState.Ready, LoginState.Rechecking)) navigation.clear()
        }
    var uid by mutableStateOf<String?>(null)
        private set
    private var generation = 0
    private var signingIn = false
    fun account(): AdminAccount? = current()?.takeIf { state == LoginState.Ready && it.uid == uid }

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
        if (pendingLogout() != null) { logout(); return }
        val account = current()
        if (account == null) {
            generation++
            uid = null
            state = LoginState.SignedOut
        } else check(account)
    }

    private fun check(account: AdminAccount) {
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
                registration.retry(device(account))
                if (retaining) navigation.users?.let { store -> store.selected?.let(store::open) }
            }
        }
    }

    fun tokenChanged() {
        if (pendingLogout() != null) { if (state != LoginState.SigningOut) logout(); return }
        val account = current() ?: return
        if (state == LoginState.Ready && account.uid == uid) registration.retry(device(account))
    }

    fun logout() {
        if (state == LoginState.SigningOut) return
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
