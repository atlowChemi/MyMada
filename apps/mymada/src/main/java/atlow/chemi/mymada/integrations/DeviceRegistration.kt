package atlow.chemi.mymada.integrations

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.google.android.gms.tasks.Task
import atlow.chemi.mymada.helpers.MyFirebaseMessagingService

/** Persist acknowledgement, not failure: foreground/API/reconnect work retries an unacknowledged token. */
internal class DeviceRegistration(
    private val preferences: SharedPreferences,
    private val installation: () -> String?,
    private val token: () -> Task<String>,
    private val upload: (String) -> Task<*>,
) {
    private var running = false

    @Synchronized fun retry() {
        val id = installation() ?: return
        val cached = preferences.getString("fcm", null)
        if (running || (cached != null && preferences.getString("accessRegisteredToken", null) == "$id:$cached")) return
        running = true
        val fetch = try { token() } catch (error: Exception) { com.google.android.gms.tasks.Tasks.forException(error) }
        fetch.addOnCompleteListener { fetched ->
            if (!fetched.isSuccessful) {
                synchronized(this) { running = false }
            } else {
                val sent = fetched.result
                val send = try { upload(sent) } catch (error: Exception) { com.google.android.gms.tasks.Tasks.forException<Any>(error) }
                send.addOnCompleteListener { result ->
                    synchronized(this) {
                        if (result.isSuccessful) preferences.edit().putString("accessRegisteredToken", "$id:$sent").apply()
                        running = false
                    }
                    // A rotation during the PUT must be sent after, never concurrently with, the old token.
                    if (preferences.getString("fcm", null)?.let { it != sent } == true) retry()
                }
            }
        }
    }

    companion object {
        private var instance: DeviceRegistration? = null

        @Synchronized fun retry(context: Context) {
            val app = context.applicationContext as Application
            val registration = instance ?: DeviceRegistration(app.getSharedPreferences("Settings", 0),
                { InstallationIdentity.id(app) }, { MyFirebaseMessagingService.getToken(app) },
                { FirebaseActivationBackend(app).registerDevice(it) }).also { instance = it }
            registration.retry()
        }
    }
}
