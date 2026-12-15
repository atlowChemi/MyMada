package atlow.chemi.mymada.integrations

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.google.android.gms.tasks.Task
import atlow.chemi.mymada.helpers.MyFirebaseMessagingService

/** Refresh the SDK token and reassert registration: the server may have removed an invalid token. */
internal class DeviceRegistration(
    private val preferences: SharedPreferences,
    private val installation: () -> String?,
    private val token: () -> Task<String>,
    private val upload: (String) -> Task<*>,
) {
    private val registration = dev.mymada.messaging.DeviceRegistration(token,
        { preferences.getString("fcm", null) },
        { owner, sent -> preferences.edit().putString("accessRegisteredToken", "${owner.installationId}:$sent").apply() })

    @Synchronized fun retry() {
        val id = installation() ?: return
        // MyMada has one anonymous owner per installation and no account-switch UI.
        registration.retry(dev.mymada.messaging.DeviceSession(id, id, upload,
            { com.google.android.gms.tasks.Tasks.forException<Void>(UnsupportedOperationException("No logout")) }))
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
