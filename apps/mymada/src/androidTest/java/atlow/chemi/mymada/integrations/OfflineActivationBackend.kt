package atlow.chemi.mymada.integrations

import com.google.android.gms.tasks.TaskCompletionSource

/** Explicitly held history response for tests that only exercise submission/redemption. */
abstract class OfflineActivationBackend : ActivationBackend {
    override fun history() = TaskCompletionSource<List<AccessRequest>>().task
    override fun redeemLink(key: String, token: String) = activate(key, token)
}
