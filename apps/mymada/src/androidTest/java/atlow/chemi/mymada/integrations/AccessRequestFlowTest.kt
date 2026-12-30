package atlow.chemi.mymada.integrations

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.DebugRequestModel
import atlow.chemi.mymada.R
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Client-only fixtures: no Auth, API, email or FCM service traffic. */
class AccessRequestFlowTest {
    @get:org.junit.Rule val analytics = SubmissionAnalyticsFixture()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val preferences = context.getSharedPreferences("Settings", 0)
    private val id = "12345678-1234-4234-8234-123456789abc"
    private val row = AccessRequest(id, "pending", "שם", "fixture@example.test", "reason", 100)
    private class Backend : OfflineActivationBackend() {
        override var queuesOffline = false
        var result = TaskCompletionSource<String>()
        var rows = TaskCompletionSource<List<AccessRequest>>()
        var redemption = TaskCompletionSource<ActivationContract.Result>()
        val submissions = mutableListOf<Map<String, Any>>()
        val links = mutableListOf<Pair<String, String>>()
        override fun token() = Tasks.forResult("fixture-identity-token")
        override fun request(payload: Map<String, Any>) = result.task.also { submissions += payload }
        override fun history() = rows.task
        override fun activate(key: String, code: String) = redemption.task
        override fun redeemLink(key: String, token: String) = redemption.task.also { links += key to token }
    }
    private val backend = Backend()

    @Test fun debugRequestsRetryOncePerIdAndLeaveNormalActivationAlone() {
        val sender = DebugRequestModel(context.applicationContext as Application)
        val fields = listOf(row.email, row.name, row.reason)
        preferences.edit().putString(ActivationContract.REQUEST_KEY, id).putBoolean("realM", true).commit()
        main {
            sender.send(fields, backend::request)
            sender.send(fields, backend::request)
            backend.result.setException(java.io.IOException())
        }
        assertEquals(1, backend.submissions.size)
        backend.result = TaskCompletionSource()
        main {
            sender.send(fields, backend::request)
            backend.result.setResult(backend.submissions.last()["id"] as String)
        }
        main { sender.send(fields, backend::request) }
        assertEquals(3, backend.submissions.size)
        assertEquals(backend.submissions[0], backend.submissions[1])
        assertNotEquals(backend.submissions[1]["id"], backend.submissions[2]["id"])
        assertEquals(id, preferences.getString(ActivationContract.REQUEST_KEY, null))
        assertTrue(preferences.getBoolean("realM", false))
    }
    private lateinit var model: ActivationModel
    private fun main(block: () -> Unit) {
        instrumentation.runOnMainSync(block)
        instrumentation.waitForIdleSync()
    }
    @Before fun prepare() {
        preferences.edit().remove("accessSubmission").remove("accessSubmissionId")
            .remove(ActivationContract.REQUEST_KEY).putString(ActivationContract.KEY, "obsolete-legacy-key")
            .putBoolean("realM", false).commit()
        main { model = ActivationModel(context.applicationContext as Application).apply { this.backend = this@AccessRequestFlowTest.backend } }
    }

    @Test fun queuedSubmissionNeedsMatchingHistoryAndIgnoresReplay() {
        backend.queuesOffline = true
        for (state in listOf("rejected", "duplicate")) {
            backend.result = TaskCompletionSource()
            backend.rows = TaskCompletionSource()
            main { model.request(row.email, row.name, row.reason) }
            val submitted = row.copy(id = backend.submissions.last()["id"] as String)
            main { backend.result.setResult(submitted.id) }
            main { backend.rows.setResult(listOf(row, submitted.copy(state = "queued"))) }
            assertEquals("activation_request result=queued", analytics.events.last())
            backend.rows = TaskCompletionSource()
            main { model.loadHistory(); backend.rows.setResult(listOf(submitted.copy(state = state))) }
            main { model.loadHistory() }
        }
        assertEquals(listOf("attempted", "queued", "acknowledged", "attempted", "queued", "rejected")
            .map { "activation_request result=$it" }, analytics.events)
    }

    @Test fun uncertainSubmissionSurvivesModelReplacementAndRejectedHistoryAllowsNewRow() {
        main { model.request(row.email, row.name, row.reason) }
        main { backend.result.setException(java.net.SocketTimeoutException("acknowledgement lost")) }
        val submittedId = backend.submissions.single()["id"]
        main {
            backend.result = TaskCompletionSource()
            model = ActivationModel(context.applicationContext as Application).apply { this.backend = this@AccessRequestFlowTest.backend }
            model.request(row.email, row.name, row.reason)
        }
        main { assertEquals(submittedId, backend.submissions.last()["id"]); backend.result.setResult(submittedId as String) }
        main { backend.rows.setResult(listOf(row.copy(id = submittedId as String, state = "rejected"))) }
        main {
            assertEquals("obsolete-legacy-key", preferences.getString(ActivationContract.KEY, null))
            assertFalse(preferences.contains(ActivationContract.REQUEST_KEY))
            backend.result = TaskCompletionSource()
            model.dismiss()
            model.request(row.email, row.name, row.reason)
        }
        main { assertNotEquals(submittedId, backend.submissions.last()["id"]) }
        assertEquals(listOf("activation_request result=attempted", "activation_request failure_category=timeout result=failed",
            "activation_request result=attempted", "activation_request result=acknowledged", "activation_request result=attempted"), analytics.events)
    }

    @Test fun duplicateUsesServerStatusAndNeverRevokesPermanentLocalActivation() {
        preferences.edit().putBoolean("realM", true).commit()
        main { model.request(row.email, row.name, row.reason) }
        main { backend.result.setException(AccessApiException(409, "active_request_exists", row)) }
        main {
            assertEquals(R.string.accessDuplicate, model.state.value!!.message)
            assertEquals(listOf(row), model.requests.value)
            assertEquals(id, preferences.getString(ActivationContract.REQUEST_KEY, null))
            assertTrue(preferences.getBoolean("realM", false))
            model.dismiss()
            model.loadHistory()
        }
        main { backend.rows.setResult(listOf(row.copy(state = "expired"))) }
        main { assertTrue(preferences.getBoolean("realM", false)); assertFalse(model.requests.value!!.single().active) }
        assertEquals(listOf("activation_request result=attempted", "activation_request failure_category=client result=rejected"), analytics.events)
    }

    @Test fun automaticLinksQueueAndGrantOnlyAfterAuthenticatedAcknowledgement() {
        val first = "${BuildConfig.BACKEND_URL}/activate#id=$id&token=${"a".repeat(43)}"
        val second = "${BuildConfig.BACKEND_URL}/activate#id=$id&token=${"b".repeat(43)}"
        main {
            model.enterLink(first)
            model.enterLink(first)
            model.enterLink(second)
            assertEquals(1, backend.links.size)
            assertFalse(preferences.getBoolean("realM", false))
            backend.redemption.setException(IllegalStateException("offline"))
        }
        main {
            assertFalse(preferences.getBoolean("realM", false))
            backend.redemption = TaskCompletionSource()
            model.dismiss()
            assertEquals(2, backend.links.size)
            backend.redemption.setResult(ActivationContract.Result.READY)
        }
        main { assertTrue(preferences.getBoolean("realM", false)) }
        assertEquals(listOf("result=attempted", "failure_category=internal result=failed", "result=attempted", "result=acknowledged")
            .map { "activation_redeem delivery_path=link $it" }, analytics.events)
    }

    @Test fun localBlocksAndHistoryTransitionsDoNotReplayOnReattachment() {
        main {
            model.submit("12")
            model.activate("abcd", id)
            model.activate("1234", null)
            model.dismiss()
            repeat(2) { model.enterLink("invalid") }
            model.dismiss()
            model.request("", "", "")
            model.watchHistory()
            backend.rows.setException(AccessApiException(503, "private"))
        }
        main { model.watchHistory() }
        main { backend.rows = TaskCompletionSource(); model.loadHistory(); backend.rows.setResult(emptyList()) }
        main { backend.rows = TaskCompletionSource(); model.loadHistory(); backend.rows.setException(AccessApiException(503, "private")) }
        assertEquals(listOf("incomplete", "invalid_code", "missing_request", "invalid_link", "form")
            .map { "activation_validation reason=$it result=blocked" } +
            List(2) { "activation_history failure_category=server result=failed" }, analytics.events)
    }

    @Test fun legacyPointerAndNotificationCannotGrantButAuthenticatedStatusRecoversLostAck() {
        main {
            model.activate("0012", null)
            assertEquals(R.string.codeNotExist, model.state.value!!.message)
            assertFalse(preferences.getBoolean("realM", false))
            assertEquals(PushRoute.Kind.ACCESS_STATUS, PushRoute.parse(mapOf("event" to "activation_email_sent"))!!.kind)
            model.dismiss()
            model.loadHistory()
        }
        main { backend.rows.setResult(listOf(row.copy(state = "activated"))) }
        main { assertTrue(preferences.getBoolean("realM", false)) }
    }

    @Test fun installationMarkerPersistsButMissingOrCorruptMarkerResetsRestoredIdentity() {
        val directory = java.io.File(context.cacheDir, "identity-test-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            val marker = java.io.File(directory, "installation")
            var resets = 0
            val first = InstallationIdentity.ensureMarker(marker) { resets++ }
            assertTrue(ActivationContract.validRequestId(first))
            assertEquals(first, InstallationIdentity.ensureMarker(marker) { resets++ })
            assertEquals(1, resets)
            assertTrue(marker.delete())
            val reinstalled = InstallationIdentity.ensureMarker(marker) { resets++ }
            assertNotEquals(first, reinstalled)
            marker.writeText("interrupted")
            assertNotEquals(reinstalled, InstallationIdentity.ensureMarker(marker) { resets++ })
            assertEquals(3, resets)
        } finally { directory.deleteRecursively() }
    }

    @Test fun registrationRetriesTokenFetchAndPutAfterRestartWithoutResubmission() {
        val prefs = context.getSharedPreferences("registration-test", 0)
        prefs.edit().clear().putString("fcm", "delivery-token").commit()
        var fetch = TaskCompletionSource<String>()
        var put = TaskCompletionSource<Void>()
        var calls = 0
        fun registration() = DeviceRegistration(android.content.ContextWrapper(context), prefs, { id }, { fetch.task }, { calls++; put.task })
        var registration = registration()
        main { registration.retry(); fetch.setException(IllegalStateException("FCM offline")) }
        main { registration.retry() }
        main { assertEquals(0, calls); fetch = TaskCompletionSource(); registration.retry(); fetch.setResult("delivery-token") }
        main { assertEquals(1, calls); put.setException(IllegalStateException("PUT failed")) }
        main {
            assertFalse(prefs.contains("accessRegisteredToken"))
            put = TaskCompletionSource()
            registration = registration()
            registration.retry()
            registration.retry()
        }
        main { assertEquals(2, calls); put.setResult(null) }
        main {
            assertEquals("$id:delivery-token", prefs.getString("accessRegisteredToken", null))
            // The backend can remove an invalid token after acknowledging its registration.
            // A later reconnect must fetch and PUT again, even with an unchanged local receipt.
            fetch = TaskCompletionSource()
            put = TaskCompletionSource()
            registration.retry()
            assertEquals(2, calls)
            fetch.setResult("delivery-token")
        }
        main {
            assertEquals(3, calls)
            put.setResult(null)
        }
        assertEquals(listOf("push_registration failure_category=internal reason=token result=failed",
            "push_registration failure_category=internal reason=upload result=failed",
            "push_registration result=success"), analytics.push)
        prefs.edit().clear().commit()
    }

    @Test fun registrationSerializesTokenRotationDuringAnOutstandingPut() {
        val prefs = context.getSharedPreferences("registration-rotation-test", 0)
        prefs.edit().clear().putString("fcm", "old").commit()
        val old = TaskCompletionSource<Void>()
        val fresh = TaskCompletionSource<Void>()
        val sent = mutableListOf<String>()
        val registration = DeviceRegistration(android.content.ContextWrapper(context), prefs, { id }, { Tasks.forResult(prefs.getString("fcm", "")!!) },
            { token -> sent += token; if (token == "old") old.task else fresh.task })
        main { registration.retry() }
        main {
            prefs.edit().putString("fcm", "new").commit()
            registration.retry()
            assertEquals(listOf("old"), sent)
            old.setResult(null)
        }
        main { assertEquals(listOf("old", "new"), sent); fresh.setResult(null) }
        main { assertEquals("$id:new", prefs.getString("accessRegisteredToken", null)) }
        assertEquals(listOf("push_registration result=success"), analytics.push)
        prefs.edit().clear().commit()
    }
}
