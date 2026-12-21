package atlow.chemi.mymada.integrations

import android.app.Application
import atlow.chemi.mymada.sync.AppSync

/** Syncular owns submissions/history; credential redemption remains an online server command. */
internal class SyncActivationBackend(private val app: Application) :
    ActivationBackend by FirebaseActivationBackend(app) {
    override val queuesOffline = true
    override fun token() = InstallationIdentity.user(app).continueWith { task ->
        if (!task.isSuccessful) throw task.exception ?: IllegalStateException("Identity unavailable")
        DeviceRegistration.retry(app)
        task.result.uid
    }
    override fun request(payload: Map<String, Any>) = AccessSync.enqueue(app, payload)
    override fun history() = AccessSync.history(app)
    override fun refresh() { AppSync.refresh(app, AccessSync.spec.name) }
    override fun observe(changed: () -> Unit) = AppSync.observe(AccessSync.spec.name, changed)
}
