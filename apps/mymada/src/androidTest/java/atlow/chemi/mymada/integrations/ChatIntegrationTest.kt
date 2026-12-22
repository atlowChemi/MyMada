package atlow.chemi.mymada.integrations

import android.app.Application
import android.graphics.Bitmap
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import atlow.chemi.mymada.R
import atlow.chemi.mymada.sync.rowValues
import atlow.chemi.mymada.contactChatActivity
import atlow.chemi.mymada.waitForShellCondition
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.helpers.MyFirebaseMessagingService
import com.google.android.gms.tasks.TaskCompletionSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import java.io.File

class ChatIntegrationTest {
    @get:Rule val analytics = SubmissionAnalyticsFixture()
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun main(block: () -> Unit) { instrumentation.runOnMainSync(block); instrumentation.waitForIdleSync() }
    @Test fun onlineSendConfirmsWithoutTheSyncQueueAndAmbiguousFailureWaitsForDurableRetry() {
        val id = java.util.UUID.randomUUID().toString()
        val held = TaskCompletionSource<Void>()
        val api = FirebaseActivationBackend(context.applicationContext as Application,
            credentials = { com.google.android.gms.tasks.Tasks.forResult("offline-fixture") },
            openConnection = { url ->
                assertEquals("/api/chat/commands", url.path)
                object : java.net.HttpURLConnection(url) {
                    val body = java.io.ByteArrayOutputStream()
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                    override fun getOutputStream() = body
                    override fun getResponseCode(): Int {
                        assertEquals("POST", requestMethod)
                        val command = org.json.JSONObject(body.toString("UTF-8"))
                        assertEquals(id, command.getString("id"))
                        assertEquals("send", command.getString("kind"))
                        assertEquals("Online message", command.getString("text"))
                        return 200
                    }
                    override fun getInputStream() = java.io.ByteArrayInputStream(
                        """{"id":"$id","result":"accepted"}""".toByteArray())
                }
            })
        val confirmed = deliverChat(context, id, online = { api.sendChat(id, "Online message") },
            queue = { error("Successful online delivery must not touch the blocked sync queue") })
        assertEquals(ChatDelivery.CONFIRMED, com.google.android.gms.tasks.Tasks.await(
            confirmed, 5, java.util.concurrent.TimeUnit.SECONDS))
        var queued = false
        val fallback = deliverChat(context, id, online = {
            com.google.android.gms.tasks.Tasks.forException(java.io.IOException("Lost response"))
        }, queue = {
            assertEquals(id, ChatSync.command("fixture", "send", "Online message", id).getString("id"))
            queued = true
            held.task
        })
        main { }
        assertTrue(queued)
        assertFalse("Do not report queued until the durable write completes", fallback.isComplete)
        held.setResult(null)
        assertEquals(ChatDelivery.QUEUED, com.google.android.gms.tasks.Tasks.await(
            fallback, 5, java.util.concurrent.TimeUnit.SECONDS))
        val denied = deliverChat(context, id, online = {
            com.google.android.gms.tasks.Tasks.forException(AccessApiException(403, "forbidden"))
        }, queue = { error("A terminal denial must not become a silent queued retry") })
        try {
            com.google.android.gms.tasks.Tasks.await(denied, 5, java.util.concurrent.TimeUnit.SECONDS)
            fail("Expected permission denial")
        } catch (error: java.util.concurrent.ExecutionException) {
            assertEquals(SubmissionFailure.AUTH, (error.cause as ChatRejected).failure)
        }
        assertEquals(listOf("chat_fallback delivery_path=fallback failure_category=network result=attempted"), analytics.events)
    }

    @Test fun onlyMatchingTerminalReceiptsAreRejections() {
        val backend = Backend()
        val model = ChatModel(context.applicationContext as Application).apply { this.backend = backend }
        context.getSharedPreferences("Settings", 0).edit().putString("UserName", "fixture").commit()
        main { model.connect(); backend.token.setResult("fixture-owner") }
        for (matching in listOf(false, true)) {
            main { backend.write = TaskCompletionSource(); model.send("private") }
            val id = backend.lastSendId!!
            val delivery = deliverChat(context, id, online = {
                com.google.android.gms.tasks.Tasks.forResult(org.json.JSONObject()
                    .put("id", if (matching) id else "other").put("result", "forbidden"))
            }, queue = { error("Unexpected queue write") })
            val failure = assertThrows(java.util.concurrent.ExecutionException::class.java) {
                com.google.android.gms.tasks.Tasks.await(delivery, 5, java.util.concurrent.TimeUnit.SECONDS)
            }
            main { backend.write.setException(failure.cause as Exception) }
        }
        assertEquals(listOf("chat_send result=attempted", "chat_send failure_category=invalid_response result=failed",
            "chat_send result=attempted", "chat_send delivery_path=direct failure_category=auth result=rejected"), analytics.events)
    }

    @Test fun cachedHistoryDoesNotWaitForTheReplicaWorkerAndNeverCrossesIdentities() {
        val file = File.createTempFile("chat-cache-", ".db", context.cacheDir).apply { delete() }
        val schema = org.json.JSONObject(context.assets.open("sync-schema.json").bufferedReader().use { it.readText() })
        val prior = ChatSync.cached
        val uid = "cached-fixture"
        val held = TaskCompletionSource<ChatSync.Snapshot>()
        try {
            dev.mymada.syncular.SyncReplica(file, schema, "cached-chat",
                org.json.JSONObject().put("baseUrl", "http://127.0.0.1:9"), { null }, {}).use { replica ->
                ChatSync.enqueue(replica, listOf(ChatSync.command(uid, "send", "Cached history")))
                val captured = ChatSync.capture(uid, replica)
                val initial = ChatSync.initial(uid) { error("A busy replica must not block cached history") }
                assertTrue(initial.isSuccessful)
                assertSame(captured, initial.result)
                assertEquals("Cached history", initial.result.messages.single().text)
                assertSame(held.task, ChatSync.initial("another-installation") { held.task })
                assertFalse(held.task.isComplete)
                ChatSync.cached = null // A fresh process reads SQLite instead of inventing empty history.
                assertSame(held.task, ChatSync.initial(uid) { held.task })
            }
        } finally {
            ChatSync.cached = prior
            file.delete(); File(file.path + "-wal").delete(); File(file.path + "-shm").delete()
        }
    }

    @Test fun startupPreparationQueuesClaimBeforeChatAndRetainsItAcrossReopen() {
        val app = context.applicationContext as Application
        val uid = "startup-fixture-${java.util.UUID.randomUUID()}"
        val settings = context.getSharedPreferences("Settings", 0)
        val oldIdentity = settings.getString("chatIdentity", null)
        val oldName = settings.getString("UserName", null)
        val initialization = context.getSharedPreferences("ChatInitialization", 0)
        val sync = context.getSharedPreferences("Sync", 0)
        val startupName = "chat-startup-fixture"
        val priorReplicas = sync.getStringSet("replicas", emptySet())!!.toSet()
        val file = File.createTempFile("chat-startup-", ".db", context.cacheDir).apply { delete() }
        val schema = org.json.JSONObject(context.assets.open("sync-schema.json").bufferedReader().use { it.readText() })
        fun open() = dev.mymada.syncular.SyncReplica(file, schema, "startup-chat",
            org.json.JSONObject().put("baseUrl", "http://127.0.0.1:9"), { null }, {}).also {
                // Exercise production subscription setup before prepare, not only the mutation helper.
                ChatSync.spec.subscribe(it, uid)
                assertEquals(2, it.command("units").getJSONArray("units").length())
            }
        try {
            settings.edit().putString("chatIdentity", "saved-legacy").putString("UserName", "Saved Name").commit()
            var initialId = ""
            // Exercise startup dispatch with an injected local worker, never Firebase authentication.
            open().use { replica ->
                val held = TaskCompletionSource<String>()
                repeat(2) {
                    val started = atlow.chemi.mymada.sync.AppSync.start(app, startupName) {
                        assertTrue(startupName in sync.getStringSet("replicas", emptySet())!!)
                        assertEquals(it == 0, ChatSync.spec.prepare(app, uid, replica))
                        held.task
                    }
                    assertFalse("Startup must return while authentication/sync is outstanding", started.isComplete)
                }
                val command = replica.rowValues("chat_commands").single()
                initialId = command.getString("id")
                assertEquals("claim", command.getString("kind"))
                assertEquals("saved-legacy", command.getString("legacy_id"))
                assertEquals(uid, command.getString("owner_id"))
                assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
                ChatSync.spec.subscribe(replica, uid)
                assertEquals(2, replica.command("units").getJSONArray("units").length())
            }
            open().use { replica ->
                ChatSync.spec.prepare(app, uid, replica)
                assertEquals(initialId, replica.rowValues("chat_commands").single().getString("id"))
                assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
            }
            assertEquals("Saved Name", settings.getString("UserName", null))
        } finally {
            settings.edit().putString("chatIdentity", oldIdentity).putString("UserName", oldName).commit()
            initialization.edit().remove(uid).remove("$uid:open").commit()
            sync.edit().putStringSet("replicas", priorReplicas).commit()
            file.delete(); File(file.path + "-wal").delete(); File(file.path + "-shm").delete()
        }
    }

    @Test fun unavailableClaimAndRejectedNamesNeverInventAnEmptyDisplayName() {
        val uid = "fixture"
        val claim = ChatSync.command(uid, "claim", "omitted-legacy").put("result", "claim_unavailable")
        val rejectedName = ChatSync.command(uid, "name", "Saved Name").put("result", "forbidden")
        val snapshot = ChatSync.snapshot(uid, emptyList(), emptyList(), listOf(claim, rejectedName), emptySet())
        assertNull(snapshot.name)
        assertEquals(setOf(rejectedName.getString("id")), snapshot.errors)
        val nativeFailure = ChatSync.snapshot(uid, emptyList(), emptyList(),
            listOf(ChatSync.command(uid, "name", "Saved Name", "native-failure")), setOf("native-failure"))
        assertNull(nativeFailure.name)
        assertEquals(setOf("native-failure"), nativeFailure.errors)
        val room = org.json.JSONObject().put("id", "installation:$uid").put("name", "")
        assertNull(ChatSync.snapshot(uid, listOf(room), emptyList(), emptyList(), emptySet()).name)
        val open = ChatSync.command(uid, "open")
        assertTrue(open.isNull("legacy_id"))
        assertTrue(open.isNull("room_id"))
        assertEquals(uid, open.getString("owner_id"))
    }

    @Test fun offlineChatCommandsSurviveReplicaReopenAndReceiptsReconcile() {
        val file = File.createTempFile("chat-offline-", ".db", context.cacheDir).apply { delete() }
        val schema = org.json.JSONObject(context.assets.open("sync-schema.json").bufferedReader().use { it.readText() })
        assertEquals(4, schema.getInt("version"))
        fun open() = dev.mymada.syncular.SyncReplica(file, schema, "offline-chat",
            org.json.JSONObject().put("baseUrl", "http://127.0.0.1:9"), { null }, {})
        val uid = "fixture-installation"
        val send = ChatSync.command(uid, "send", "שלום\nOffline")
        try {
            open().use { replica ->
                ChatSync.enqueue(replica, listOf(ChatSync.command(uid, "claim", "retained-legacy"),
                    ChatSync.command(uid, "name", "Fixture"), send))
                assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
            }
            open().use { replica ->
                val commands = replica.rowValues("chat_commands")
                assertEquals(3, commands.size)
                assertEquals("retained-legacy", commands.single { it.getString("kind") == "claim" }.getString("legacy_id"))
                val pending = ChatSync.snapshot(uid, emptyList(), emptyList(), commands, emptySet())
                assertEquals("שלום\nOffline", pending.messages.single().text)
                assertTrue(pending.messages.single().pending)
                assertNull(pending.messages.single().time)
                assertEquals(false, pending.seen)
                assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
            }
            val message = org.json.JSONObject().put("id", send.getString("id")).put("room_id", "installation:$uid")
                .put("text", "שלום\nOffline").put("sender_kind", "installation").put("sent_at", 123L)
            val room = org.json.JSONObject().put("id", "installation:$uid").put("name", "Server name").put("seen_by_admin", 1)
            // Projection may precede receipt: never render a second copy.
            assertEquals(1, ChatSync.snapshot(uid, listOf(room), listOf(message), listOf(send), emptySet()).messages.size)
            send.put("result", "accepted").put("text", org.json.JSONObject.NULL)
            val accepted = ChatSync.snapshot(uid, listOf(room), listOf(message), listOf(send), emptySet())
            assertFalse(accepted.messages.single().pending)
            assertEquals(123L, accepted.messages.single().time)
            assertEquals(true, accepted.seen)
            assertEquals("Server name", accepted.name)
            val replay = ChatSync.snapshot(uid, listOf(room), listOf(message), listOf(send), setOf(send.getString("id")))
            assertTrue(replay.errors.isEmpty())
            assertEquals(accepted, replay)
            // Receipt preceding the projection is not a pending message.
            assertTrue(ChatSync.snapshot(uid, listOf(room), emptyList(), listOf(send), emptySet()).messages.isEmpty())
            val rejected = ChatSync.command(uid, "send", "Rejected").put("result", "forbidden")
            val nativeRejected = ChatSync.command(uid, "send", "Invalid")
            val failed = ChatSync.snapshot(uid, emptyList(), emptyList(), listOf(rejected, nativeRejected),
                setOf(nativeRejected.getString("id")))
            assertTrue(failed.messages.isEmpty())
            assertEquals(setOf(rejected.getString("id"), nativeRejected.getString("id")), failed.errors)
            message.put("sender_kind", "admin").put("sender_uid", org.json.JSONObject.NULL)
                .put("legacy_sender", "admin").put("sent_at", org.json.JSONObject.NULL)
            val historicalAdmin = ChatSync.snapshot(uid, listOf(room), listOf(message), emptyList(), emptySet()).messages.single()
            assertEquals("admin", historicalAdmin.sender)
            assertNull(historicalAdmin.time)
            message.put("sender_uid", "authenticated-admin").put("sent_at", 456L)
            val newAdmin = ChatSync.snapshot(uid, listOf(room), listOf(message), emptyList(), emptySet()).messages.single()
            assertEquals("admin", newAdmin.sender)
            assertEquals(456L, newAdmin.time)
            assertTrue(ChatSync.snapshot("other-owner", listOf(room), listOf(message), emptyList(), emptySet()).messages.isEmpty())
            message.put("sender_kind", "unsupported")
            assertThrows(IllegalStateException::class.java) {
                ChatSync.snapshot(uid, listOf(room), listOf(message), emptyList(), emptySet())
            }
        } finally { file.delete(); File(file.path + "-wal").delete(); File(file.path + "-shm").delete() }
    }

    @Test fun newInstallationNeverClaimsItsRotatingDeliveryToken() {
        val preferences = context.getSharedPreferences("Settings", 0)
        val oldIdentity = preferences.getString("chatIdentity", null)
        val oldToken = preferences.getString("fcm", null)
        try {
            preferences.edit().remove("chatIdentity").remove("fcm").commit()
            MyFirebaseMessagingService.preserveLegacyIdentity(context)
            MyFirebaseMessagingService.saveToken(context, "first-delivery")
            MyFirebaseMessagingService.saveToken(context, "rotated-delivery")
            assertEquals("rotated-delivery", preferences.getString("fcm", null))
            assertNull(ChatContract.identity(MyFirebaseMessagingService.chatIdentity(context)))
            preferences.edit().remove("chatIdentity").putString("fcm", "historical").commit()
            MyFirebaseMessagingService.preserveLegacyIdentity(context)
            MyFirebaseMessagingService.saveToken(context, "new-delivery")
            assertEquals("new-delivery", preferences.getString("fcm", null))
            assertEquals("historical", MyFirebaseMessagingService.chatIdentity(context))
        } finally {
            preferences.edit().putString("chatIdentity", oldIdentity).putString("fcm", oldToken).commit()
        }
    }
    private class Backend : ChatBackend {
        var delivery = ChatDelivery.QUEUED
        var snapshotReady = true
        var token = TaskCompletionSource<String>()
        var write = TaskCompletionSource<Void>()
        var rename = TaskCompletionSource<Void>()
        var listens = 0
        var removals = 0
        var sends = 0
        var renames = 0
        var identity: String? = null
        var lastSendId: String? = null
        lateinit var changed: (String, Any?) -> Unit
        lateinit var failed: (Exception) -> Unit
        override fun identity() = token.task
        override fun listen(identity: String, changed: (String, Any?) -> Unit, failed: (Exception) -> Unit): () -> Unit {
            this.identity = identity; this.changed = changed; this.failed = failed; listens++
            changed("Loading", !snapshotReady)
            return { removals++ }
        }
        override fun send(identity: String, id: String, name: String, text: String) = write.task.also {
            assertEquals(this.identity, identity); lastSendId = id; sends++
        }.onSuccessTask { com.google.android.gms.tasks.Tasks.forResult(delivery) }
        override fun name(identity: String, name: String) = rename.task.also { assertEquals(this.identity, identity); renames++ }
    }
    @Test fun initialHistoryHasLoadingFeedbackUntilTheSnapshotArrives() {
        val backend = Backend().apply { snapshotReady = false }
        context.getSharedPreferences("Settings", 0).edit().putString("UserName", "Fixture Name").commit()
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is contactChatActivity && stage == Stage.PRE_ON_CREATE)
                ViewModelProvider(activity)[ChatModel::class.java].backend = backend
        }
        main { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback) }
        try {
            ActivityScenario.launch(contactChatActivity::class.java).use {
                compose.onNodeWithTag("chat-loading").assertExists()
                main { backend.token.setResult("loading-fixture") }
                compose.onNodeWithTag("chat-dialog-confirm").performClick()
                compose.onNodeWithTag("chat-loading").assertIsDisplayed()
                main { backend.changed("-cached", mapOf("sender" to "admin", "msg" to "Cached history", "time" to 123L)) }
                compose.onNodeWithText("Cached history").assertIsDisplayed()
                compose.onNodeWithTag("chat-loading").assertDoesNotExist()
                main { backend.changed("Loading", false) }
                compose.onNodeWithText("Cached history").assertIsDisplayed()
            }
        } finally { main { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback) } }
    }
    @Test fun chatDetectionTracksExternalStopAndMenuRecreation() {
        val backend = Backend()
        val preferences = context.getSharedPreferences("Settings", 0)
        preferences.edit().putString("UserName", "Fixture Name").putBoolean("Mapp", true).commit()
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is contactChatActivity && stage == Stage.PRE_ON_CREATE)
                ViewModelProvider(activity)[ChatModel::class.java].backend = backend
        }
        main { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback) }
        try {
            ActivityScenario.launch(contactChatActivity::class.java).use { scenario ->
                main { backend.token.setResult("offline-detection-fixture") }
                compose.onNodeWithTag("chat-dialog-confirm").performClick()
                assertNativeDetectionUpdates(scenario)
                assertEquals(0, backend.sends)
            }
        } finally {
            main { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback) }
            preferences.edit().putBoolean("Mapp", false).commit()
        }
    }

    @Test fun keyboardKeepsHeaderAndWholeSendVisibleWithoutWrites() {
        val backend = Backend()
        context.getSharedPreferences("Settings", 0).edit().putString("UserName", "Fixture Name").commit()
        main { LocalHelper.setLocale(context, InstrumentationRegistry.getArguments().getString("captureLanguage") ?: "en") }
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is contactChatActivity && stage == Stage.PRE_ON_CREATE)
                ViewModelProvider(activity)[ChatModel::class.java].backend = backend
        }
        main { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback) }
        try {
            ActivityScenario.launch(contactChatActivity::class.java).use { scenario ->
                main { backend.token.setResult("offline-keyboard-fixture") }
                compose.onNodeWithTag("chat-dialog-confirm").performClick()
                compose.onNodeWithTag("chat-draft").performTextReplacement("Pending fixture")
                fun checkKeyboard() {
                    compose.waitUntil(5000) {
                        var focused = false
                        scenario.onActivity { focused = it.hasWindowFocus() }
                        focused
                    }
                    // IntegrationField's semantics click only requests focus;
                    // tap the native editor to reopen the IME after recreation.
                    // Initial focus can also open the IME automatically. Let its
                    // resize settle before Espresso computes physical coordinates.
                    instrumentation.uiAutomation.waitForIdle(500, 5000)
                    onView(androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(EditText::class.java)).perform(click())
                    compose.waitUntil(5000) {
                         val root = compose.onRoot().fetchSemanticsNode()
                         val sendBottom = compose.onNodeWithTag("chat-send").fetchSemanticsNode().boundsInRoot.bottom
                        var visible = false
                        scenario.onActivity { activity ->
                             val content = activity.findViewById<android.view.View>(android.R.id.content)
                            val frame = android.graphics.Rect()
                            activity.window.decorView.getWindowVisibleDisplayFrame(frame)
                            val location = IntArray(2)
                            content.getLocationOnScreen(location)
                            // IME visibility precedes the host's resize/layout on API37.
                            visible = androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
                                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true &&
                                !content.isLayoutRequested && content.height > 0 &&
                                 root.size.height == content.height &&
                                 location[1] + sendBottom <= frame.bottom
                        }
                        visible
                    }
                    compose.waitForIdle()
                    val sendNode = compose.onNodeWithTag("chat-send").fetchSemanticsNode()
                    val nameNode = compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.changeName))
                        .fetchSemanticsNode()
                    scenario.onActivity { activity ->
                        // Bounds are live layout queries. Read Compose and host geometry in
                        // one UI-thread turn, not on opposite sides of an IME resize.
                        val send = sendNode.boundsInRoot
                        val name = nameNode.boundsInRoot
                        assertTrue("Send must retain its full minimum height, not a clipped semantics sliver",
                            send.height >= 60 * activity.resources.displayMetrics.density - 1)
                        val frame = android.graphics.Rect()
                        activity.window.decorView.getWindowVisibleDisplayFrame(frame)
                        val location = IntArray(2)
                        activity.findViewById<android.view.View>(android.R.id.content).getLocationOnScreen(location)
                        for (bounds in listOf(send, name)) {
                            assertTrue("Whole control must remain above IME: $bounds / $frame; hostY=${location[1]}",
                                bounds.bottom + location[1] <= frame.bottom)
                            assertTrue("Header must not pan above visible frame", bounds.top + location[1] >= frame.top)
                            assertTrue(bounds.width > 0 && bounds.height > 0)
                        }
                        val toolbar = activity.findViewById<android.view.View>(R.id.toolbar)
                        toolbar.getLocationOnScreen(location)
                        assertTrue("Toolbar must remain visible", location[1] >= frame.top && location[1] + toolbar.height <= frame.bottom)
                    }
                    capture("keyboard-visible")
                }
                checkKeyboard()
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                // Do not recreate while the old window's asynchronous IME hide is pending.
                compose.waitUntil(5000) {
                    var hidden = false
                    scenario.onActivity { hidden = androidx.core.view.ViewCompat.getRootWindowInsets(it.window.decorView)
                        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == false }
                    hidden
                }
                compose.onNodeWithTag("chat-draft").assertTextContains("Pending fixture")
                capture("keyboard-hidden")
                scenario.recreate()
                compose.onNodeWithTag("chat-draft").assertTextContains("Pending fixture")
                assertTrue(analytics.push.isEmpty())
                checkKeyboard()
                assertEquals(0, backend.sends)
                assertEquals(0, backend.renames)
            }
        } finally { main { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback) } }
    }
    @Test fun tokenFailureRetriesAndCachedConversationSurvivesRefresh() {
        val backend = Backend()
        val store = ViewModelStore()
        lateinit var model: ChatModel
        main {
            model = ChatModel(context.applicationContext as Application).apply { this.backend = backend }
            store.put("chat", model)
            model.connect(); backend.token.setException(IllegalStateException("fixture token failure"))
        }
        main {
            assertTrue(model.state.value!!.error); assertEquals(0, backend.listens)
            backend.token = TaskCompletionSource()
            model.connect(); backend.token.setResult("empty")
        }
        main {
            assertTrue(model.state.value!!.error); assertEquals(0, backend.listens)
            backend.token = TaskCompletionSource()
            model.connect(); backend.token.setResult("valid-token")
        }
        main {
            assertEquals("valid-token", backend.identity); store.clear()
            assertEquals(listOf("chat_connect failure_category=internal result=failed",
                "chat_connect failure_category=invalid_response result=failed"), analytics.events)
            context.getSharedPreferences("Settings", 0).edit().remove("chatIdentity").putString("fcm", "old-token").commit()
            MyFirebaseMessagingService.saveToken(context, "new-delivery-token")
            assertEquals("old-token", MyFirebaseMessagingService.chatIdentity(context))
        }
    }
    @Test fun awaitsIdentityHandlesLiveSeenUpdatesRetryAndListenerCleanup() {
        val backend = Backend()
        val store = ViewModelStore()
        lateinit var model: ChatModel
        context.getSharedPreferences("Settings", 0).edit().putString("UserName", "Original").commit()
        main {
            model = ChatModel(context.applicationContext as Application).apply { this.backend = backend }
            store.put("chat", model)
            model.connect(); model.connect(); model.send("too soon")
            assertEquals(0, backend.listens); assertEquals(0, backend.sends)
            backend.token.setResult("historical-token")
        }
        main {
            assertEquals(1, backend.listens)
            backend.changed("Name", "Original")
            backend.changed("-a", mapOf("sender" to "admin", "msg" to "hello", "time" to 123L))
            backend.changed("-a", mapOf("sender" to "admin", "msg" to "edited", "time" to 123L))
            assertEquals(1, model.state.value!!.messages.size)
            assertEquals("edited", model.state.value!!.messages.single().text)
            backend.changed("SeenByAdmin", false); assertEquals(false, model.state.value!!.seen)
            backend.changed("SeenByAdmin", true); assertEquals(true, model.state.value!!.seen)
            model.changeName("Replacement")
            assertEquals("Original", model.name)
            backend.rename.setException(IllegalStateException("fixture rejection"))
        }
        main {
            assertEquals("Original", model.name)
            backend.rename = TaskCompletionSource()
            model.changeName("Replacement"); backend.rename.setResult(null)
        }
        main {
            assertEquals("Replacement", model.name)
            model.send("fixture"); model.send("duplicate")
            assertEquals(1, backend.sends)
            assertEquals("fixture", model.state.value!!.messages.last().text)
            assertEquals(backend.lastSendId, model.state.value!!.sending)
            assertTrue(model.state.value!!.messages.last().pending)
            assertNull(model.state.value!!.messages.last().time)
            backend.write.setException(IllegalStateException("fixture rejection"))
        }
        main {
            assertEquals(0L, model.state.value!!.sent)
            assertTrue(model.state.value!!.error)
            assertTrue(model.state.value!!.messages.last().failed)
            assertEquals("fixture", model.state.value!!.messages.last().text)
            backend.write = TaskCompletionSource()
            model.send("retry"); backend.write.setResult(null)
        }
        main {
            assertEquals(1L, model.state.value!!.sent)
            val id = backend.lastSendId!!
            assertNull(model.state.value!!.sending)
            assertTrue(model.state.value!!.messages.single { it.key == id }.pending)
            assertFalse(model.state.value!!.messages.single { it.key == id }.confirmed)
            backend.changed(id, null)
            backend.changed("Accepted", id)
            assertEquals("retry", model.state.value!!.messages.single { it.key == id }.text)
            assertTrue(model.state.value!!.messages.single { it.key == id }.confirmed)
            assertNull(model.state.value!!.messages.single { it.key == id }.time)
            backend.changed(id, mapOf("sender" to "historical-token", "msg" to "retry", "time" to 456L))
            assertEquals(1, model.state.value!!.messages.count { it.key == id })
            assertFalse(model.state.value!!.messages.single { it.key == id }.pending)
            assertEquals(456L, model.state.value!!.messages.single { it.key == id }.time)
            backend.changed(id, null)
            assertTrue(model.state.value!!.messages.none { it.key == id })
            backend.changed("-a", null)
            assertEquals(listOf("fixture"), model.state.value!!.messages.map { it.text })
            backend.write = TaskCompletionSource()
            backend.delivery = ChatDelivery.CONFIRMED
            model.send("direct")
            backend.write.setResult(null)
        }
        main {
            val direct = model.state.value!!.messages.single { it.key == backend.lastSendId }
            assertTrue(direct.confirmed)
            assertFalse(direct.failed)
            assertNull(direct.time)
            repeat(2) { backend.failed(android.database.sqlite.SQLiteException("private")) }
            assertFalse(model.state.value!!.ready)
            model.connect()
        }
        main {
            assertEquals(2, backend.listens)
            backend.changed("Accepted", backend.lastSendId)
            backend.changed("Rejected", "old-command")
            backend.delivery = ChatDelivery.QUEUED
            backend.write = TaskCompletionSource()
            model.send("receipt before queue callback")
            repeat(2) { backend.changed("Rejected", backend.lastSendId) }
            backend.write.setResult(null)
        }
        main {
            assertEquals(listOf("chat_send result=attempted", "chat_send failure_category=internal result=failed",
                "chat_send result=attempted", "chat_send result=queued", "chat_send result=acknowledged",
                "chat_send result=attempted", "chat_send delivery_path=direct result=acknowledged",
                "chat_history failure_category=storage result=failed",
                "chat_send result=attempted", "chat_send result=rejected"), analytics.events)
            store.clear()
            assertEquals(2, backend.removals)
        }
    }
    @Test fun recreationRetainsPendingSendAndPublishedChatLayout() {
        val backend = Backend()
        val preferences = context.getSharedPreferences("Settings", 0)
        preferences.edit().putString("UserName", "Fixture Name").putBoolean("Mapp", false).commit()
        main { LocalHelper.setLocale(context, InstrumentationRegistry.getArguments().getString("captureLanguage") ?: "en") }
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is contactChatActivity && stage == Stage.PRE_ON_CREATE) {
                ViewModelProvider(activity)[ChatModel::class.java].backend = backend
            }
        }
        main { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback) }
        try {
            val route = PushRoute.parse(mapOf("type" to "newChat", "msg" to "Fixture notification"))!!
            val intent = MyFirebaseMessagingService.destination(context, route)!!
            ActivityScenario.launch<contactChatActivity>(intent).use { scenario ->
                scenario.onActivity { assertEquals(it.getString(R.string.title_activity_contact), it.supportActionBar?.title.toString()) }
                capture("disclaimer")
                compose.onNodeWithTag("chat-dialog-confirm").assertIsDisplayed().performClick()
                main { backend.token.setResult("historical-token") }
                capture("empty")
                main {
                    backend.changed("SeenByAdmin", false)
                    backend.changed("-a", mapOf("sender" to "admin", "msg" to "Fixture reply / תשובת בדיקה", "time" to 1700000000000L))
                    backend.changed("-b", mapOf("sender" to "historical-token", "msg" to "Fixture question / שאלת בדיקה", "time" to 1700000001000L))
                }
                capture("messages")
                val entry = "push_entry delivery_path=push push_destination=chat"
                assertEquals(listOf(entry), analytics.push)
                // ActivityScenario mutates its launch Intent with CLEAR_TASK; real FCM does not.
                android.app.PendingIntent.getActivity(context, 987, MyFirebaseMessagingService.destination(context, route),
                    android.app.PendingIntent.FLAG_CANCEL_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE).send()
                compose.waitUntil(5_000) { analytics.push.size >= 2 }
                assertEquals(listOf(entry, entry), analytics.push)
                assertEquals(1, backend.listens)
                lateinit var retained: ChatModel
                scenario.onActivity {
                    retained = ViewModelProvider(it)[ChatModel::class.java]
                }
                compose.onNodeWithTag("chat-draft").performTextReplacement("Pending fixture")
                compose.onNodeWithTag("chat-send").performClick()
                compose.onNodeWithTag("chat-message-${backend.lastSendId}").assertExists()
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.chat_sending)).assertExists()
                scenario.recreate()
                compose.onNodeWithTag("chat-draft").assertTextContains("Pending fixture")
                assertEquals(listOf(entry, entry), analytics.push)
                scenario.onActivity {
                    assertSame(retained, ViewModelProvider(it)[ChatModel::class.java])
                    assertEquals(1, backend.sends); assertEquals(1, backend.listens)
                }
                main { backend.write.setResult(null); backend.changed("SeenByAdmin", true) }
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.chat_waiting_confirmation)).assertExists()
                assertEquals(listOf("chat_send result=attempted", "chat_send result=queued"), analytics.events)
                compose.onNodeWithTag("chat-draft").assert(SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
                compose.onNodeWithTag("chat-seen").assertTextEquals(LocalHelper.onAttach(context).getString(R.string.msgSeen))
                scenario.onActivity {
                    it.askForName(true)
                }
                capture("name")
                compose.onNodeWithTag("chat-name-draft").performScrollTo().performTextReplacement("123")
                compose.onNodeWithTag("chat-dialog-confirm").assertIsDisplayed().performClick()
                compose.onNodeWithText(LocalHelper.onAttach(context).getString(R.string.chatNameNum)).assertIsDisplayed()
                compose.onNodeWithTag("chat-name-draft").performScrollTo().performTextReplacement("Renamed Fixture")
                compose.onNodeWithTag("chat-dialog-confirm").assertIsDisplayed().performClick()
                scenario.onActivity { assertEquals("Fixture Name", retained.name) }
                scenario.recreate()
                main { backend.rename.setResult(null) }
                scenario.onActivity { assertEquals("Renamed Fixture", retained.name) }
            }
            assertEquals(1, backend.removals)
        } finally { main { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback) } }
    }
    @Test fun blankNameOpensAboveDisclaimerAndRestoresOrder() {
        val backend = Backend()
        context.getSharedPreferences("Settings", 0).edit().remove("UserName").putBoolean("Mapp", false).commit()
        main { LocalHelper.setLocale(context, InstrumentationRegistry.getArguments().getString("captureLanguage") ?: "en") }
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is contactChatActivity && stage == Stage.PRE_ON_CREATE) {
                ViewModelProvider(activity)[ChatModel::class.java].backend = backend
            }
        }
        main { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback) }
        try {
            ActivityScenario.launch(contactChatActivity::class.java).use { scenario ->
                main { backend.token.setResult("offline-first-open-fixture") }
                fun assertOrder() {
                    // Compose layout can precede WindowManager's focus transfer,
                    // both on first show and after restoring the two dialogs.
                    compose.waitUntil(5_000) {
                        var focused = false
                        scenario.onActivity { activity ->
                            val dialog = activity.supportFragmentManager.findFragmentByTag("chat-name")
                                as? contactChatActivity.ChatDialog
                            focused = dialog?.dialog?.window?.decorView?.hasWindowFocus() == true
                        }
                        focused
                    }
                    compose.onNodeWithTag("chat-name-draft").assertIsDisplayed()
                    scenario.onActivity { activity ->
                        val dialogs = activity.supportFragmentManager.fragments.filterIsInstance<contactChatActivity.ChatDialog>()
                        assertEquals(listOf("chat-disclaimer", "chat-name"), dialogs.map { it.tag })
                        assertTrue(dialogs.last().requireDialog().window!!.decorView.hasWindowFocus())
                        assertFalse(dialogs.last().isCancelable)
                    }
                }
                assertOrder()
                capture("first-open-name")
                compose.onNodeWithTag("chat-name-draft").performTextReplacement("First Fixture")
                scenario.recreate()
                assertOrder()
                compose.onNodeWithTag("chat-name-draft").assertTextContains("First Fixture")
                compose.onNode(hasTestTag("chat-dialog-confirm") and hasAnyAncestor(hasTestTag("chat-name-dialog")))
                    .assertIsDisplayed().performClick()
                main { backend.rename.setResult(null) }
                compose.onNodeWithTag("chat-name-draft").assertDoesNotExist()
                compose.onNodeWithTag("chat-disclaimer-dialog").assertIsDisplayed()
                capture("first-open-disclaimer")
                compose.onNodeWithTag("chat-dialog-confirm").assertIsDisplayed().performClick()
                compose.onNodeWithTag("chat-disclaimer-dialog").assertDoesNotExist()
                scenario.recreate()
                compose.onNodeWithTag("chat-name-draft").assertDoesNotExist()
                compose.onNodeWithTag("chat-disclaimer-dialog").assertDoesNotExist()
                assertEquals(0, backend.sends)
            }
        } finally { main { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback) } }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        // A resumed, accessible activity can still be covered by Android's
        // starting window. Use the same readiness contract as visual fixtures.
        compose.waitForShellCondition("chat-$name-starting-window") {
            val windows = android.os.ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand("dumpsys window windows"))
                .bufferedReader().use { it.readText() }
            "Splash Screen ${context.packageName}" !in windows &&
                "mAnimationType=starting_reveal" !in windows
        }
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(500, 5000)
        val dir = File(context.getExternalFilesDir(null), "chat").apply { mkdirs() }
        val language = context.getSharedPreferences("Settings", 0).getString("lng", "en")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            File(dir, "$name-$language.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (name == "empty" && android.os.Build.VERSION.SDK_INT >= 35)
                assertEquals(context.getColor(R.color.ColorPrimary), bitmap.getPixel(bitmap.width / 2, 2))
            bitmap.recycle()
        }
    }
}
