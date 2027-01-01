package atlow.chemi.mymada.integrations

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import androidx.core.content.edit
import com.google.android.gms.tasks.Task
import atlow.chemi.mymada.helpers.MyFirebaseMessagingService

/** Refresh the SDK token and reassert registration: the server may have removed an invalid token. */
internal class DeviceRegistration(
    private val context: Context,
    private val preferences: SharedPreferences,
    private val installation: () -> String?,
    private val token: () -> Task<String>,
    private val upload: (String) -> Task<*>,
) {
    private var lastOutcome: Pair<String, SubmissionFailure?>? = null

    // Observe the serialized operations before common can start a rotated-token retry.
    private fun <T> observe(stage: String, operation: () -> Task<T>): Task<T> {
        val task = try { operation() } catch (error: Exception) {
            outcome(stage, submissionFailure(error))
            throw error
        }
        return task.addOnCompleteListener({ it.run() }) {
            if (!it.isSuccessful) outcome(stage, submissionFailure(it.exception))
        }
    }

    private fun outcome(stage: String, failure: SubmissionFailure? = null) {
        val next = stage to failure
        if (lastOutcome == next) return
        lastOutcome = next
        SdkAnalytics.event(context, "push_registration", Bundle().apply {
            putString("result", if (failure == null) "success" else "failed")
            if (failure != null) {
                putString("reason", stage)
                putString("failure_category", failure.name.lowercase())
            }
        })
    }

    private val registration = dev.mymada.common.DeviceRegistration({ observe("token", token) },
        { preferences.getString("fcm", null) },
        { owner, sent ->
            preferences.edit { putString("accessRegisteredToken", "${owner.installationId}:$sent") }
            outcome("registered")
        })

    @Synchronized fun retry() {
        val id = installation() ?: return
        // MyMada has one anonymous owner per installation and no account-switch UI.
        registration.retry(dev.mymada.common.DeviceSession(id, id, { sent -> observe("upload") { upload(sent) } },
            { com.google.android.gms.tasks.Tasks.forException<Void>(UnsupportedOperationException("No logout")) }))
    }

    companion object {
        private var instance: DeviceRegistration? = null

        @Synchronized fun retry(context: Context) {
            val app = context.applicationContext as Application
            val registration = instance ?: DeviceRegistration(app, app.getSharedPreferences("Settings", 0),
                { InstallationIdentity.id(app) }, { MyFirebaseMessagingService.getToken(app) },
                { FirebaseActivationBackend(app).registerDevice(it) }).also { instance = it }
            registration.retry()
        }
    }
}
