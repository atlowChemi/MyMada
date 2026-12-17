package atlow.mymadaadmin

import com.google.android.gms.tasks.Tasks
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class AdminApiTest {
    @Test fun userDirectoryAndDetailDecodeEmailWithoutInventingMissingContactData() {
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        val row = org.json.JSONObject("""{"uid":"target","name":"Name","email":"contact@example.test","permissions":["codes:view"],"revision":"r"}""")
        val backend = AdminUsersApi(AdminApi(account) { url ->
            val json = if (url.path.endsWith("/target")) org.json.JSONObject(row.toString())
                .put("actor_uid", "a").put("actor_permissions", org.json.JSONArray().put("admin_permissions:view"))
            else org.json.JSONObject().put("users", org.json.JSONArray().put(row)).put("next", org.json.JSONObject.NULL)
            Response(url, 200, json.toString())
        })
        assertEquals("contact@example.test", Tasks.await(backend.page(null), 5, TimeUnit.SECONDS).rows.single().email)
        assertEquals("contact@example.test", Tasks.await(backend.detail("target"), 5, TimeUnit.SECONDS).user.email)
        row.remove("email")
        assertNull(Tasks.await(backend.detail("target"), 5, TimeUnit.SECONDS).user.email)
        row.put("email", org.json.JSONObject.NULL)
        assertNull(Tasks.await(backend.detail("target"), 5, TimeUnit.SECONDS).user.email)
    }

    @Test fun requestPagesDecodeBeyondTheOldAuthResponseLimitAndPreserveCursorAndErrors() {
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        val rows = org.json.JSONArray()
        repeat(50) { index -> rows.put(org.json.JSONObject().put("id", "$index")
            .put("name", "Name $index").put("email", "test@example.test").put("reason", "x".repeat(2000))
            .put("reviewed_by", "raw-reviewer-uid").put("reviewer_name", "Reviewer Name")
            .put("state", "pending").put("created_at", org.json.JSONObject.NULL)) }
        val json = org.json.JSONObject().put("requests", rows).put("next", "{\"id\":\"tie\"}")
            .put("revision", 7).put("nextExpiry", 123456789L).put("asOf", 123450000L)
        var path = ""
        val api = AdminApi(account) {
            path = it.toString()
            Response(it, 200, json.toString())
        }
        val app = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as android.app.Application
        val backend = AdminRequestsBackend(app, account, api)
        val page = Tasks.await(backend.page(RequestFilter.Pending, "{\"id\":\"tie\"}"), 5, TimeUnit.SECONDS)
        assertEquals(50, page.rows.size)
        assertNull(page.rows.first().createdAt)
        assertEquals("Reviewer Name", page.rows.first().reviewerName)
        assertEquals(2000, page.rows.last().reason.length)
        assertEquals(123456789L, page.nextExpiry)
        assertTrue(path.contains("filter=pending&after=%7B%22id%22%3A%22tie%22%7D"))
        val denied = AdminRequestsBackend(app, account, AdminApi(account) { Response(it, 403, "") })
            .detail("private")
        runCatching { Tasks.await(denied, 5, TimeUnit.SECONDS) }
        assertEquals(403, (denied.exception as AdminApiException).status)
    }
    private class Response(url: URL, val status: Int, val body: String) : HttpURLConnection(url) {
        val written = ByteArrayOutputStream()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
        override fun getOutputStream() = written
    }

    @Test fun bearerRefreshStaysOwnerBoundAndDeniedAuthorizationRemainsDenied() {
        val refreshes = mutableListOf<Boolean>()
        val account = AdminAccount("a") { refresh -> refreshes += refresh; Tasks.forResult("a:$refresh") }
        val connections = mutableListOf<Response>()
        val api = AdminApi(account) { url ->
            Response(url, if (connections.isEmpty()) 401 else 200,
                """{"uid":"a","grants":["codes:view"]}""").also(connections::add)
        }
        Tasks.await(api.authorize(), 5, TimeUnit.SECONDS)
        assertEquals(listOf(false, true), refreshes)
        assertEquals(listOf("Bearer a:false", "Bearer a:true"),
            connections.map { it.getRequestProperty("Authorization") })
        assertTrue(connections.all { !it.instanceFollowRedirects && it.url.path == "/api/admin/session" })
        val denied = AdminApi(account) { Response(it, 403, "") }.authorize()
        runCatching { Tasks.await(denied, 5, TimeUnit.SECONDS) }
        assertEquals(403, (denied.exception as AdminApiException).status)
        val volunteer = AdminApi(account) { Response(it, 200, """{"uid":"a","grants":["dispatch:read"]}""") }.authorize()
        runCatching { Tasks.await(volunteer, 5, TimeUnit.SECONDS) }
        assertFalse(volunteer.isSuccessful)
    }

    @Test fun registerAndRevokeUseOnlyTheCurrentInstallation() {
        val requests = mutableListOf<Response>()
        val api = AdminApi(AdminAccount("a") { Tasks.forResult("bearer") }) {
            Response(it, 204, "").also(requests::add)
        }
        val id = "00000000-0000-4000-8000-000000000001"
        Tasks.await(api.register(id, "fcm-token"), 5, TimeUnit.SECONDS)
        Tasks.await(api.revoke(id), 5, TimeUnit.SECONDS)
        assertEquals(listOf("PUT", "DELETE"), requests.map { it.requestMethod })
        assertTrue(requests.all { it.url.path == "/api/devices/$id" })
        assertEquals("""{"token":"fcm-token"}""", requests.first().written.toString("UTF-8"))
        assertEquals(0, requests.last().written.size())
    }
}
