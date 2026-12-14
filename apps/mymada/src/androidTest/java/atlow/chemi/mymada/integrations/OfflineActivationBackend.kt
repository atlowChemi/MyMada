package atlow.chemi.mymada.integrations

import com.google.android.gms.tasks.TaskCompletionSource

/** Explicitly held history response for tests that only exercise submission/redemption. */
abstract class OfflineActivationBackend : ActivationBackend {
    override fun history() = TaskCompletionSource<List<AccessRequest>>().task
    override fun redeemLink(key: String, token: String) = activate(key, token)
}

/** Install before Activity.onCreate can start identity/sync work; restore after each fixture. */
class OfflineActivationRule : org.junit.rules.ExternalResource() {
    private lateinit var previous: (android.app.Application) -> ActivationBackend
    override fun before() {
        previous = ActivationModel.backendFactory
        ActivationModel.backendFactory = {
            object : OfflineActivationBackend() {
                override fun token() = com.google.android.gms.tasks.Tasks.forResult("fixture")
                override fun history() = com.google.android.gms.tasks.Tasks.forResult(emptyList<AccessRequest>())
                override fun request(payload: Map<String, Any>) = TaskCompletionSource<String>().task
                override fun activate(key: String, code: String) = TaskCompletionSource<ActivationContract.Result>().task
            }
        }
    }
    override fun after() { ActivationModel.backendFactory = previous }
}
