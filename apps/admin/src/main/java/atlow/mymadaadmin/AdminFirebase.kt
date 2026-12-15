package atlow.mymadaadmin

import android.app.Application
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import dev.mymada.messaging.DeviceRegistration
import dev.mymada.messaging.DeviceSession
import java.io.File
import java.util.UUID

internal object AdminFirebase {
    private var instance: AdminSession? = null

    @Synchronized fun session(app: Application): AdminSession {
        instance?.let { return it }
        FirebaseApp.initializeApp(app)
        val auth = FirebaseAuth.getInstance()
        val marker = File(app.noBackupFilesDir, "admin-installation")
        val id = marker.takeIf { it.exists() }?.readText()?.takeIf {
            runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
        } ?: run {
            auth.signOut()
            val fresh = UUID.randomUUID().toString()
            val temporary = File(marker.parentFile, "${marker.name}.new")
            temporary.writeText(fresh)
            check(temporary.renameTo(marker))
            fresh
        }
        val prefs = app.getSharedPreferences("admin-session", 0)
        val registration = DeviceRegistration({ FirebaseMessaging.getInstance().token },
            { prefs.getString("fcm", null) }, { _, _ -> })
        val session = AdminSession(
            current = { auth.currentUser?.let(::account) },
            authenticate = { token ->
                auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).continueWith { result ->
                    if (!result.isSuccessful) throw result.exception ?: IllegalStateException("Sign-in failed")
                    account(requireNotNull(result.result.user))
                }
            },
            signOut = auth::signOut,
            authorize = { AdminApi(it).authorize() },
            device = { owner ->
                val api = AdminApi(owner)
                DeviceSession(owner.uid, id, { api.register(id, it) }, { api.revoke(id) })
            },
            registration = registration,
            pendingLogout = { prefs.getString("pendingLogout", null) },
            saveLogout = { owner -> check(prefs.edit().putString("pendingLogout", owner).commit()) },
        )
        instance = session
        auth.addAuthStateListener { session.refresh() }
        return session
    }

    private fun account(user: FirebaseUser) = AdminAccount(user.uid) { refresh ->
        user.getIdToken(refresh).continueWith { result ->
            if (!result.isSuccessful) throw result.exception ?: IllegalStateException("Authentication expired")
            requireNotNull(result.result.token)
        }
    }
}

/** App-specific receipt: notification channels and message navigation remain app-owned. */
class AdminMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        getSharedPreferences("admin-session", 0).edit().putString("fcm", token).apply()
        AdminFirebase.session(application).tokenChanged()
    }
}
