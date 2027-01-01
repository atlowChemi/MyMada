package atlow.mymadaadmin

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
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
                val manager = app.getSystemService(NotificationManager::class.java)
                AdminAlert.entries.forEach { manager.cancel(it.id) }
                auth.signOut()
            },
            authorize = { AdminApi(it).authorize() },
            device = { owner ->
                val api = AdminApi(owner)
                DeviceSession(owner.uid, id, { api.register(id, it) }, { api.revoke(id) })
            },
            registration = registration,
            pendingLogout = { prefs.getString("pendingLogout", null) },
            saveLogout = { owner ->
                // KTX edit discards the commit result. Logout must detect storage failures.
                @Suppress("UseKtx")
                check(prefs.edit().putString("pendingLogout", owner).commit())
            },
        )
        instance = session
        auth.addAuthStateListener { session.refresh() }
        return session
    }

    private fun account(user: FirebaseUser) = AdminAccount(user.uid, email = user.email) { refresh ->
        user.getIdToken(refresh).continueWith { result ->
            if (!result.isSuccessful) throw result.exception ?: IllegalStateException("Authentication expired")
            requireNotNull(result.result.token)
        }
    }
}

internal enum class AdminAlert(val event: String, val id: Int, val channel: String, val title: Int,
    val text: Int, val action: String, val destination: AdminDestination) {
    Chat("admin_chat", 100, "admin-chat", R.string.chat_admin, R.string.chat_notification,
        "atlow.mymadaadmin.OPEN_CHATS", AdminDestination.ChatAdmin),
    Activation("admin_activation", 101, "admin-activation", R.string.admin_codes, R.string.activation_notification,
        "atlow.mymadaadmin.OPEN_REQUESTS", AdminDestination.AdminCodes),
    Dictionary("admin_dictionary", 102, "admin-dictionary", R.string.dictionary_admin, R.string.dictionary_notification,
        "atlow.mymadaadmin.OPEN_DICTIONARY", AdminDestination.dicAdmin);

    companion object {
        fun resolve(data: Map<String, String>, uid: String?, pendingLogout: String?) =
            if (uid == null || pendingLogout != null) null else entries.find { it.event == data["event"] }
    }
}

class AdminMessagingService : FirebaseMessagingService() {
    companion object {
        val incoming = MutableStateFlow(0L)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // FCM can start the process before MainActivity initializes Firebase and checks the installation marker.
        AdminFirebase.session(application)
        val pending = getSharedPreferences("admin-session", 0).getString("pendingLogout", null)
        val alert = AdminAlert.resolve(message.data, FirebaseAuth.getInstance().currentUser?.uid, pending) ?: return
        if (alert == AdminAlert.Chat) incoming.value++
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(alert.channel, getString(alert.title),
            NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, alert.id, Intent(this, MainActivity::class.java)
            .setAction(alert.action).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(alert.id, Notification.Builder(this, alert.channel)
            .setSmallIcon(alert.destination.image)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(alert.text))
            .setContentIntent(open).setAutoCancel(true).build())
    }

    override fun onNewToken(token: String) {
        getSharedPreferences("admin-session", 0).edit { putString("fcm", token) }
        AdminFirebase.session(application).tokenChanged()
    }
}
