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
