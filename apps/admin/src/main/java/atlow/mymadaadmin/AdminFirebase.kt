package atlow.mymadaadmin

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.firebase.messaging.RemoteMessage
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import dev.mymada.common.DeviceRegistration
import dev.mymada.common.DeviceSession
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow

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
            signOut = {
                app.getSystemService(NotificationManager::class.java).cancel(AdminMessagingService.ALERT)
                auth.signOut()
            },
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
    companion object {
        const val ALERT = 100
        const val OPEN_CHATS = "atlow.mymadaadmin.OPEN_CHATS"
        val incoming = MutableStateFlow(0L)
        internal fun accepts(data: Map<String, String>, uid: String?, pendingLogout: String?) =
            data["event"] == "admin_chat" && uid != null && pendingLogout == null
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // FCM can start the process before MainActivity initializes Firebase and checks the installation marker.
        AdminFirebase.session(application)
        val pending = getSharedPreferences("admin-session", 0).getString("pendingLogout", null)
        if (!accepts(message.data, FirebaseAuth.getInstance().currentUser?.uid, pending)) return
        incoming.value++
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = "admin-chat"
        manager.createNotificationChannel(NotificationChannel(channel, getString(R.string.chat_admin),
            NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, ALERT, Intent(this, MainActivity::class.java)
            .setAction(OPEN_CHATS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(ALERT, Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.chat_admin)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.chat_notification))
            .setContentIntent(open).setAutoCancel(true).build())
    }

    override fun onNewToken(token: String) {
        getSharedPreferences("admin-session", 0).edit().putString("fcm", token).apply()
        AdminFirebase.session(application).tokenChanged()
    }
}
