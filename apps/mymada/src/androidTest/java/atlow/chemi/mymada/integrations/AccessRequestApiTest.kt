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
    @get:org.junit.Rule val analytics = SubmissionAnalyticsFixture()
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
        override fun getHeaderField(name: String?) = if (name == "ETag") "\"fixture\"" else null
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
    }

    @Test fun recoveryNeedsADifferentInstallationAndOnlyExplicitDenialAllowsFreshSignIn() {
        val backup = app.getSharedPreferences("test-recovery", 0)
        val secret = "b".repeat(43)
        backup.edit().clear().putString("secret", secret).putString("installation", id).commit()
        try {
            assertNull(InstallationIdentity.restoreSecret(backup, id))
            assertEquals(secret, InstallationIdentity.restoreSecret(backup, java.util.UUID.randomUUID().toString()))
            val responses = ArrayDeque(listOf(503 to "{}", 403 to "{}",
                403 to """{"error":"recovery_unavailable"}""",
                200 to """{"uid":"other","token":"invalid"}""",
                200 to """{"uid":"owner","token":"custom","activated":true}"""))
            val connections = mutableListOf<Connection>()
            val backend = FirebaseActivationBackend(app, { Tasks.forResult(secret) }, { url ->
                val (status, body) = responses.removeFirst()
                Connection(url, status, body).also { connections += it }
            })
            var anonymous = 0
            fun recover() = Tasks.await(InstallationIdentity.recover(app, backup, backend.recover("owner"),
                anonymous = { anonymous++; Tasks.forResult("fresh") },
                restore = { Tasks.forResult(it.getString("token")) }), 5, TimeUnit.SECONDS)
            repeat(2) { assertThrows(ExecutionException::class.java) { recover() } }
            assertEquals(secret, backup.getString("secret", null))
            assertEquals(0, anonymous)
            assertEquals("fresh", recover())
            assertFalse(backup.contains("secret"))
            assertThrows(ExecutionException::class.java) { recover() }
            assertEquals("custom", recover())
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals(1, anonymous)
            assertEquals(listOf("identity_recovery failure_category=server result=failed",
                "identity_recovery failure_category=auth result=failed",
                "identity_reset reason=denied result=reset",
                "identity_recovery failure_category=invalid_response result=failed",
                "identity_recovery result=recovered"), analytics.events)
            for (connection in connections) {
                assertEquals("/api/recovery", connection.url.file)
                assertEquals("POST", connection.requestMethod)
                assertEquals("Bearer $secret", connection.getRequestProperty("Authorization"))
                assertFalse(connection.instanceFollowRedirects)
            }
        } finally { backup.edit().clear().commit() }
    }

    @Test fun detectedVolunteerDownloadsWithoutPriorActivationAndPreservesAtomicCacheAcrossFailures() {
        val file = java.io.File(app.noBackupFilesDir, "dispatch-test-${java.util.UUID.randomUUID()}.json")
        val cache = DispatchConfigStore(file)
        val config = JSONObject().put("version", 1).put("phones", JSONObject(DispatchConfigFixture.phones))
        val connections = mutableListOf<Connection>()
        val responses = ArrayDeque(listOf(403 to "{}", 204 to "", 200 to config.toString(),
            401 to "{}", 304 to "", 503 to "{}", 200 to config.toString().replace("+12025550100", "invalid")))
        val refreshes = mutableListOf<Boolean>()
        val backend = FirebaseActivationBackend(app, { refresh -> refreshes += refresh; Tasks.forResult("fixture") }, { url ->
            val (status, body) = responses.removeFirst()
            Connection(url, status, body).also { connections += it }
        })
        try {
            assertNull(cache.read())
            DispatchConfiguration.update(cache, backend)
            assertEquals("/api/dispatch/access", connections[1].url.path)
            assertEquals(true, JSONObject(connections[1].sent.toString()).getBoolean("volunteer"))
            assertEquals(DispatchConfigFixture.phones, cache.read()!!.phones)
            val original = file.readBytes()
            DispatchConfiguration.update(cache, backend)
            assertEquals(listOf(false, false, false, false, true), refreshes)
            assertEquals("\"fixture\"", connections.last().getRequestProperty("If-None-Match"))
            assertArrayEquals(original, file.readBytes())
            repeat(2) { assertThrows(Exception::class.java) {
                DispatchConfiguration.update(cache, backend)
            } }
            assertArrayEquals(original, file.readBytes())
            assertEquals(DispatchConfigFixture.phones, DispatchConfigStore(file).read()!!.phones)
            val interrupted = android.util.AtomicFile(file).startWrite()
            interrupted.write("partial".toByteArray())
            interrupted.close()
            assertEquals(DispatchConfigFixture.phones, DispatchConfigStore(file).read()!!.phones)
            val deniedConnections = mutableListOf<Connection>()
            val denied = FirebaseActivationBackend(app, { Tasks.forResult("fixture") }, { url ->
                Connection(url, 403, "{}").also { deniedConnections += it }
            })
            assertThrows(ExecutionException::class.java) { DispatchConfiguration.update(cache, denied) }
            assertEquals(2, deniedConnections.size)
            assertArrayEquals(original, file.readBytes())
            assertTrue(connections.all { it.closed })
        } finally { android.util.AtomicFile(file).delete() }
    }

    @Test fun invalidNamedConfigurationIsRejectedRegardlessOfPropertyOrder() {
        val reordered = JSONObject().put("version", 1).put("phones",
            JSONObject(DispatchConfigFixture.phones.entries.reversed().associate { it.toPair() }))
        assertEquals(DispatchConfigFixture.phones, DispatchConfigStore.parse(reordered))
        for (phones in listOf(JSONObject(DispatchConfigFixture.phones).apply { remove("dan") },
            JSONObject(DispatchConfigFixture.phones).put("unexpected", "+12025550100"),
            JSONObject(DispatchConfigFixture.phones).put("dan", 123),
            org.json.JSONArray(DispatchConfigFixture.phones.values.toList()))) {
            assertThrows(Exception::class.java) {
                DispatchConfigStore.parse(JSONObject().put("version", 1).put("phones", phones))
            }
        }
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
