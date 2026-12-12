package atlow.chemi.mymada.integrations

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Actual HTTP adapter with in-memory connections; no sockets or Firebase credentials. */
class AccessRequestApiTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val id = "12345678-1234-4234-8234-123456789abc"
    private fun row(state: String) = JSONObject().put("id", id).put("state", state)
        .put("email", "a@example.test").put("name", "שם").put("reason", "reason")
        .put("created_at", 100).put("decision_reason", JSONObject.NULL).put("expires_at", JSONObject.NULL)

    private class Connection(url: URL, private val status: Int, private val response: String) : HttpURLConnection(url) {
        val sent = ByteArrayOutputStream()
        var closed = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(response.toByteArray())
        override fun getErrorStream() = inputStream
        override fun getOutputStream() = sent
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
    }

    @Test fun authRefreshPreservesSubmissionAndRejectsRedirectsAndPrivateConflict() {
        val refreshes = mutableListOf<Boolean>()
        val connections = mutableListOf<Connection>()
        val responses = ArrayDeque(listOf(
            401 to """{"error":"auth_required"}""",
            201 to row("pending").toString(),
            409 to JSONObject().put("error", "active_request_exists").put("request", row("pending")).toString(),
            302 to "{}",
        ))
        val backend = FirebaseActivationBackend(app, { refresh ->
            refreshes += refresh
            Tasks.forResult(if (refresh) "fresh" else "cached")
        }, { url ->
            val (status, body) = responses.removeFirst()
            Connection(url, status, body).also { connections += it }
        })
        val payload = ActivationContract.request(id, "a@example.test", "שם", "reason")
        assertEquals(id, Tasks.await(backend.request(payload), 5, TimeUnit.SECONDS))
        assertEquals(listOf(false, true), refreshes)
        assertEquals(connections[0].sent.toString(), connections[1].sent.toString())
        assertEquals("Bearer fresh", connections[1].getRequestProperty("Authorization"))
        assertEquals("/api/requests", connections[1].url.path)
        assertEquals("POST", connections[1].requestMethod)
        assertFalse(connections[1].instanceFollowRedirects)
        val duplicate = assertThrows(ExecutionException::class.java) { Tasks.await(backend.request(payload), 5, TimeUnit.SECONDS) }
        assertEquals(id, (duplicate.cause as AccessApiException).request!!.id)
        assertThrows(ExecutionException::class.java) { Tasks.await(backend.request(payload), 5, TimeUnit.SECONDS) }
        assertTrue(connections.all { it.closed })
    }

    @Test fun lostRedemptionReadsOwnerStatusAndNeverTrustsAnUnactivatedResponse() {
        val responses = ArrayDeque(listOf(
            503 to """{"error":"unavailable"}""",
            200 to row("activated").toString(),
            200 to row("approved").toString(),
        ))
        val connections = mutableListOf<Connection>()
        val backend = FirebaseActivationBackend(app, { Tasks.forResult("owner") }, { url ->
            val (status, body) = responses.removeFirst()
            Connection(url, status, body).also { connections += it }
        })
        assertEquals(ActivationContract.Result.READY, Tasks.await(backend.redeemLink(id, "a".repeat(43)), 5, TimeUnit.SECONDS))
        assertEquals("/api/requests/$id/redeem", connections[0].url.path)
        assertEquals(setOf("token"), JSONObject(connections[0].sent.toString()).keys().asSequence().toSet())
        assertEquals("/api/requests/$id", connections[1].url.path)
        assertEquals("GET", connections[1].requestMethod)
        assertEquals(ActivationContract.Result.INVALID, Tasks.await(backend.activate(id, "0012"), 5, TimeUnit.SECONDS))
        assertEquals("0012", JSONObject(connections[2].sent.toString()).getString("code"))
    }
}
