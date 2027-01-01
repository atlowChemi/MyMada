package atlow.chemi.mymada.helpers

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import atlow.chemi.mymada.R
import atlow.chemi.mymada.codeC
import atlow.chemi.mymada.contactChatActivity
import atlow.chemi.mymada.integrations.PushRoute
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.integrations.PUSH_ENTRY
import atlow.chemi.mymada.integrations.LAUNCHER_ENTRY
import atlow.chemi.mymada.permissions.NotificationChannels
import com.google.android.gms.tasks.Task
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class MyFirebaseMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        PushRoute.parse(message.data)?.let {
            when (it.kind) {
                PushRoute.Kind.CHAT -> atlow.chemi.mymada.sync.AppSync.refresh(application, "chat")
                PushRoute.Kind.ACTIVATION, PushRoute.Kind.ACCESS_STATUS ->
                    atlow.chemi.mymada.sync.AppSync.refresh(application, "access")
                else -> Unit
            }
            publish(this, it)
        } ?: publication(this, "unsupported", "payload")
    }

    override fun onNewToken(token: String) {
        saveToken(this, token)
        atlow.chemi.mymada.integrations.DeviceRegistration.retry(this)
    }

    companion object {
        internal fun preserveLegacyIdentity(context: Context) {
            val preferences = context.getSharedPreferences("Settings", 0)
            if (!preferences.contains("chatIdentity")) {
                check(preferences.commitChanges { putString("chatIdentity", preferences.getString("fcm", "").orEmpty()) })
            }
        }

        @JvmStatic fun getToken(context: Context): Task<String> {
            val app = context.applicationContext
            return FirebaseMessaging.getInstance().token.addOnSuccessListener { saveToken(app, it) }
        }

        internal fun saveToken(context: Context, token: String) {
            val preferences = context.getSharedPreferences("Settings", 0)
            // Preserve the existing chats/{token} identity before updating the delivery token.
            val identity = preferences.getString("chatIdentity", null)
                ?: preferences.getString("fcm", null)?.takeUnless { it.isBlank() || it == "empty" }
            preferences.edit {
                putString("chatIdentity", identity)
                putString("fcm", token)
            }
        }

        @JvmStatic fun chatIdentity(context: Context): String {
            val preferences = context.getSharedPreferences("Settings", 0)
            return preferences.getString("chatIdentity", null) ?: preferences.getString("fcm", "empty").orEmpty()
        }

        fun destination(context: Context, route: PushRoute): Intent? = when (route.kind) {
            PushRoute.Kind.ACTIVATION -> Intent(context, codeC::class.java)
                .putExtra("toCode", true).putExtra("code", route.code).putExtra("fireKey", route.key)
                // Extras do not distinguish PendingIntents. Keep simultaneous approvals independent.
                .setAction("atlow.chemi.mymada.ACTIVATE:${route.key}:${route.code}")
            PushRoute.Kind.CHAT -> Intent(context, contactChatActivity::class.java).putExtra(PUSH_ENTRY, true)
            PushRoute.Kind.ACCESS_STATUS -> Intent(context, atlow.chemi.mymada.codeRequest::class.java)
                .putExtra("refreshAccess", true)
            else -> null
        }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        private fun publication(context: Context, result: String, reason: String? = null) {
            SdkAnalytics.event(context, "push_publication", Bundle().apply {
                putString("result", result)
                reason?.let { putString("reason", it) }
            })
        }

        fun publish(context: Context, route: PushRoute) {
            if (route.messageId.isNotEmpty()) {
                val prefs = context.getSharedPreferences("ChatHints", 0)
                val ids = prefs.getStringSet("messages", emptySet())!!.toSet()
                if (route.messageId in ids) return
                // Bounded hint deduplication; the replica independently deduplicates message UUIDs.
                prefs.edit { putStringSet("messages", (ids.toList().takeLast(99) + route.messageId).toSet()) }
            }
            val manager = context.getSystemService(NotificationManager::class.java)
                ?: return publication(context, "blocked", "manager")
            // FCM can start the process before Home has ever created channels.
            NotificationChannels.push(context)
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                return publication(context, "blocked", "permission")
            val pending = destination(context, route)?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            val strings = LocalHelper.onAttach(context)
            val title = when (route.kind) {
                PushRoute.Kind.CHAT -> strings.getString(R.string.push_chat_title)
                PushRoute.Kind.REQUEST -> strings.getString(R.string.push_request_title)
                PushRoute.Kind.ACTIVATION -> strings.getString(R.string.push_activation_title)
                PushRoute.Kind.GENERIC -> route.title
                PushRoute.Kind.ACCESS_STATUS -> strings.getString(R.string.push_activation_title)
            }
            val message = when (route.kind) {
                PushRoute.Kind.ACTIVATION -> strings.getString(R.string.push_activation_message, route.code)
                PushRoute.Kind.ACCESS_STATUS -> strings.getString(R.string.accessApproved)
                else -> route.message
            }
            val notification = NotificationCompat.Builder(context, "Push")
                .setSmallIcon(R.drawable.ic_siren).setContentTitle(title)
                .setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setDefaults(NotificationCompat.DEFAULT_ALL).setAutoCancel(true).setContentIntent(pending).build()
            val id = if (route.messageId.isNotEmpty()) route.messageId.hashCode()
                else if (route.kind == PushRoute.Kind.ACTIVATION) (route.key + route.code).hashCode()
                else System.currentTimeMillis().toInt()
            manager.notify(id, notification)
            publication(context, "requested")
        }

        /** Notification+data messages use the launcher instead of onMessageReceived when cold. */
        fun routeLauncher(context: Context, intent: Intent): Boolean {
            val data = intent.extras?.keySet()?.mapNotNull { key ->
                (intent.extras?.get(key) as? String)?.let { key to it }
            }?.toMap().orEmpty()
            // RN notification PendingIntents retain route names across install-r.
            val target = when (data["target"]) {
                "Dispatch" -> Intent(context, atlow.chemi.mymada.MokedPage::class.java)
                    .putExtra("msg", data["page"] == "Form")
                "MetronomeActivity" -> Intent(context, atlow.chemi.mymada.UtillitiesAndTools::class.java)
                    .putExtra("running", true)
                else -> PushRoute.parse(data)?.let { destination(context, it) }
            } ?: return false
            target.putExtra(LAUNCHER_ENTRY, true)
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            context.startActivity(target)
            return true
        }
    }
}
