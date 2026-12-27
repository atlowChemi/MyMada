package atlow.mymadaadmin

import com.google.android.gms.tasks.Tasks
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class AdminApiTest {
    @Test fun adminResultDecodesSuccessAndRejectsMissingRequiredFields() {
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        fun authorize(body: String) = AdminApi(account) { Response(it, 200, body) }.authorize()
        val valid = authorize("""{"uid":"a","grants":["codes:view"]}""")
        assertEquals(setOf("codes:view"), Tasks.await(valid, 5, TimeUnit.SECONDS))
        val malformed = authorize("""{"uid":"a"}""")
        runCatching { Tasks.await(malformed, 5, TimeUnit.SECONDS) }
        assertTrue(malformed.exception is JSONException)
    }

    @Test fun failedAndCanceledAdminResultsSkipDecodingAndKeepTheirOutcome() {
        var calls = 0
        for (status in listOf(401, 403, 409)) {
            val failure = AdminApiException(status)
            val mapped = Tasks.forException<JSONObject>(failure).mapAdminResult { calls++ }
            runCatching { Tasks.await(mapped, 5, TimeUnit.SECONDS) }
            assertSame(failure, mapped.exception)
        }
        val canceled = Tasks.forCanceled<JSONObject>().mapAdminResult("Request failed") { calls++ }
        runCatching { Tasks.await(canceled, 5, TimeUnit.SECONDS) }
        assertTrue(canceled.isCanceled)
        assertEquals(0, calls)
    }

    @Test fun chatReplyBypassesSaturatedReadWorkers() {
        val blocked = java.util.concurrent.CountDownLatch(2)
        val release = java.util.concurrent.CountDownLatch(1)
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        val app = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as android.app.Application
        val api = AdminApi(account) { url ->
            if (url.path == "/api/chat/commands")
                Response(url, 200, """{"id":"op","room_id":"room","result":"accepted"}""")
            else {
                blocked.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                Response(url, 200, "{}")
            }
        }
        val reads = List(2) { api.call("GET", "/api/admin/chats/messages") }
        try {
            assertTrue(blocked.await(5, TimeUnit.SECONDS))
            val reply = AdminChatsApi(app, account, api).reply("room", "op", "test")
            assertEquals("accepted", Tasks.await(reply, 3, TimeUnit.SECONDS))
            assertTrue(reads.none { it.isComplete })
        } finally { release.countDown() }
    }

    @Test fun conversationUsesScopedHistoryAndChecksReplyReceipt() {
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        val app = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as android.app.Application
        val requests = mutableListOf<Response>()
        val api = AdminChatsApi(app, account, AdminApi(account) { url ->
            Response(url, 200, when (url.path) {
                "/api/admin/chats/messages" -> """{"name":null,"revision":7,"can_reply":1,"seen_by_admin":0,
                    "viewer_name":"Alex","messages":[{"id":"m","text":"שלום","sender_kind":"admin",
                    "sender_name":"Dana","sent_at":null}],"next":null}"""
                "/api/admin/chats/seen" -> """{"updated":false}"""
                "/api/chat/commands" -> """{"result":"accepted","id":"same","room_id":"a+b"}"""
                else -> error("Unexpected route")
            }).also { requests += it }
        })
        val page = Tasks.await(api.messages("a+b", "x&y"), 5, TimeUnit.SECONDS)
        assertEquals("room=a%2Bb&before=x%26y", requests.first().url.query)
        assertTrue(page.canReply)
        assertFalse(page.seen)
        assertNull(page.messages.single().time)
        assertEquals("Alex", page.viewerName)
        assertEquals("Dana", page.messages.single().senderName)
        assertFalse(Tasks.await(api.seen("a+b", page.revision), 5, TimeUnit.SECONDS))
        assertEquals(7L, org.json.JSONObject(requests.last().written.toString()).getLong("revision"))
        assertEquals("accepted", Tasks.await(api.reply("a+b", "same", "hello"), 5, TimeUnit.SECONDS))
        val body = org.json.JSONObject(requests.last().written.toString())
        assertEquals("reply", body.getString("kind"))
        assertEquals("same", body.getString("id"))
        assertEquals("a+b", body.getString("room_id"))
        val wrong = api.reply("a+b", "different", "hello")
        runCatching { Tasks.await(wrong, 5, TimeUnit.SECONDS) }
        assertFalse(wrong.isSuccessful)
    }

    @Test fun chatListDecodesNullableReadStateAndKeepsPaginationAndDenial() {
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        val app = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as android.app.Application
        var requested: URL? = null
        val api = AdminChatsApi(app, account, AdminApi(account) { url ->
            requested = url
            Response(url, 200, """{"rooms":[
                {"id":"empty","name":null,"preview":null,"last_sent_at":null,"last_sender":null,"seen_by_admin":null},
                {"id":"unread","name":"Name","preview":"Hello","last_sent_at":123,"last_sender":"installation","seen_by_admin":0},
                {"id":"read","name":"Name","preview":"Reply","last_sent_at":124,"last_sender":"admin","seen_by_admin":1}
                ],"next":"next-cursor","revision":7}""")
        })
        val page = Tasks.await(api.page(ChatFilter.Waiting, """{"id":"tie"}"""), 5, TimeUnit.SECONDS)
        assertEquals(listOf(null, false, true), page.rows.map { it.seen })
        assertNull(page.rows.first().lastSentAt)
        assertNull(page.rows.first().preview)
        assertEquals("next-cursor", page.next)
        assertEquals(7L, page.revision)
        assertEquals("/api/admin/chats", requested!!.path)
        assertEquals("filter=waiting&after=%7B%22id%22%3A%22tie%22%7D", requested!!.query)
        val denied = AdminChatsApi(app, account, AdminApi(account) { Response(it, 403, "") })
            .page(ChatFilter.All, null)
        runCatching { Tasks.await(denied, 5, TimeUnit.SECONDS) }
        assertEquals(403, (denied.exception as AdminApiException).status)
    }
    @Test fun alertRevocationIsExplicitAndBoundToTheReviewedPermissionRevision() {
        val requests = mutableListOf<Response>()
        val account = AdminAccount("manager") { Tasks.forResult("bearer") }
        val api = AdminUsersApi(AdminApi(account) { Response(it, 200, "{}").also(requests::add) })
        val target = AdminUser("recipient", null, setOf("alert:view"), "reviewed")
        Tasks.await(api.save(target, setOf("alert:view", "codes:view")), 5, TimeUnit.SECONDS)
        assertFalse(JSONObject(requests.single().written.toString()).has("revoke_alert_view"))
        Tasks.await(api.save(target, emptySet()), 5, TimeUnit.SECONDS)
        val body = JSONObject(requests.last().written.toString())
        assertTrue(body.getBoolean("revoke_alert_view"))
        assertEquals("reviewed", body.getString("revision"))
    }

    @Test fun userDirectoryAndDetailDecodeEmailWithoutInventingMissingContactData() {
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        val row = org.json.JSONObject("""{"uid":"target","name":"Name","email":"contact@example.test","permissions":["codes:view"],"revision":"r"}""")
        val backend = AdminUsersApi(AdminApi(account) { url ->
            val json = if (url.path.endsWith("/target")) org.json.JSONObject(row.toString())
                .put("actor_uid", "a").put("actor_permissions", org.json.JSONArray().put("admin_permissions:view"))
            else org.json.JSONObject().put("entries", org.json.JSONArray().put(
                org.json.JSONObject().put("kind", "user").put("key", "stable-user-id:").put("user", row))).put("next", org.json.JSONObject.NULL)
                .put("actor_uid", "a").put("actor_permissions", org.json.JSONArray().put("admin_permissions:view"))
                .put("asOf", 0)
            Response(url, 200, json.toString())
        })
        assertEquals("contact@example.test", Tasks.await(backend.page(UserFilter.All, null), 5, TimeUnit.SECONDS).rows.single().user!!.email)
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
    private open class Response(url: URL, val status: Int, val body: String) : HttpURLConnection(url) {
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
        assertEquals("""{"token":"fcm-token","app":"admin"}""", requests.first().written.toString("UTF-8"))
        assertEquals(0, requests.last().written.size())
    }

    @Test fun searchKeepsPrivateTextOutOfUrlAndDeleteUsesExistingCommand() {
        val requests = mutableListOf<Response>()
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        val app = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as android.app.Application
        val backend = AdminChatsApi(app, account, AdminApi(account) { url ->
            object : Response(url, 200, when (url.path) {
                "/api/admin/chats" -> """{"rooms":[],"next":null,"revision":12}"""
                "/api/chat/commands" -> """{"id":"op","room_id":"room","result":"accepted"}"""
                else -> error("Unexpected endpoint")
            }) {
                override fun setRequestMethod(value: String) {
                    if (value == "QUERY" && requests.size == 2) throw java.net.ProtocolException()
                    method = value
                }
            }.also(requests::add)
        })
        Tasks.await(backend.page(ChatFilter.Unread, null, "private"), 5, TimeUnit.SECONDS)
        assertEquals("filter=unread", requests.first().url.query)
        assertEquals("QUERY", requests.first().requestMethod)
        assertEquals("""{"search":"private"}""", requests.first().written.toString("UTF-8"))
        Tasks.await(backend.page(ChatFilter.Unread, null, "private"), 5, TimeUnit.SECONDS)
        assertEquals("POST", requests.last().requestMethod)
        assertEquals(requests.first().written.toString("UTF-8"), requests.last().written.toString("UTF-8"))
        assertEquals("accepted", Tasks.await(backend.delete("room", "op"), 5, TimeUnit.SECONDS))
        val body = org.json.JSONObject(requests.last().written.toString("UTF-8"))
        assertEquals("delete", body.getString("kind"))
        assertFalse(body.has("text"))
    }

    @Test fun invitationDtoAndWritesPreserveOperationIdsAndNewAdminGrantsUnlockOnlyOwnSession() {
        val account = AdminAccount("a") { Tasks.forResult("bearer") }
        val requests = mutableListOf<Response>()
        val json = """{"id":"i","email":"new@example.test","inviter_uid":"a",
            "permissions":["codes:view"],"status":"pending","expires_at":123,"sent_at":null,
            "last_error":null,"resend_count":0,"actor_uid":"a",
            "actor_permissions":["admin_permissions:view","admin_permissions:invite"]}"""
        val backend = AdminInvitationsApi(AdminApi(account) { Response(it, 200, json).also(requests::add) })
        val page = Tasks.await(backend.detail("i"), 5, TimeUnit.SECONDS)
        assertEquals("new@example.test", page.invitation.email)
        assertFalse(page.invitation.sent)
        assertTrue("admin_permissions:invite" in page.grants)
        Tasks.await(backend.create("operation", "new@example.test", setOf("codes:view")), 5, TimeUnit.SECONDS)
        Tasks.await(backend.resend("i", "resend-operation"), 5, TimeUnit.SECONDS)
        assertEquals("operation", org.json.JSONObject(requests[1].written.toString("UTF-8")).getString("id"))
        assertEquals("resend-operation", org.json.JSONObject(requests[2].written.toString("UTF-8")).getString("id"))
        for (grant in listOf("admin_permissions:invite", "chat:reply", "dictionary:view", "vitals:write", "alert:view")) {
            Tasks.await(AdminApi(account) { Response(it, 200, """{"uid":"a","grants":["$grant"]}""") }.authorize(), 5, TimeUnit.SECONDS)
        }
        val wrongUid = AdminApi(account) { Response(it, 200, """{"uid":"other","grants":["admin_permissions:invite"]}""") }.authorize()
        runCatching { Tasks.await(wrongUid, 5, TimeUnit.SECONDS) }
        assertFalse(wrongUid.isSuccessful)
    }
}
