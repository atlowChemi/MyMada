package dev.mymada.syncular

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

class SyncularClientTest {
    @Test fun localReadAndMutationDoNotWaitForNetworkCredentialsAndFailedRoundKeepsTheOutbox() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val owner = Executors.newSingleThreadExecutor()
        val network = Executors.newSingleThreadExecutor()
        val db = database()
        val replica = SyncReplica(db, schema, "split-round",
            JSONObject("""{"baseUrl":"http://127.0.0.1:9","requestTimeoutMs":1000,"roundDeadlineMs":10000}"""),
            headers = {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                null
            }, changed = {}, owner = owner)
        try {
            owner.submit { replica.command("subscribe", JSONObject("""{"scopes":{"list_id":"shared"}}""")) }
                .get(5, TimeUnit.SECONDS)
            val sync = replica.syncAsync(owner, network, realtime = { false })
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val local = owner.submit<String> {
                replica.command("mutate", JSONObject("""{"mutations":[{"op":"upsert","table":"note",
                    "values":{"id":"during-round","list_id":"shared","title":"local stays responsive"}}]}"""))
                replica.command("readRows", JSONObject().put("table", "note"))
                    .getJSONArray("rows").getJSONObject(0).getJSONObject("values").getString("title")
            }
            assertEquals("local stays responsive", local.get(1, TimeUnit.SECONDS))
            assertFalse("The credentials provider is still blocked", sync.isDone)
            release.countDown()
            assertFalse(sync.get(5, TimeUnit.SECONDS).getBoolean("ok"))
            assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
            assertFalse(replica.syncAsync(owner, network, realtime = { false })
                .get(5, TimeUnit.SECONDS).getBoolean("ok"))
        } finally {
            release.countDown()
            replica.close()
            owner.shutdownNow()
            network.shutdownNow()
        }
        SyncularClient().use { reopened ->
            reopened.command("create", JSONObject().put("schema", schema).put("clientId", "split-round")
                .put("dbPath", db.absolutePath))
            assertEquals(1, reopened.command("pendingCommitIds").getJSONArray("ids").length())
        }
    }

    @Test fun nativeSyncIntentsWakeTheHostWithoutWaitingForPeriodicRefresh() {
        val intents = java.util.concurrent.LinkedBlockingQueue<Long>()
        SyncReplica(database(), schema, "wake-test", JSONObject(), { null }, {},
            syncRequested = { intents.offer(it) }).use { replica ->
            replica.command("subscribe", JSONObject("""{"scopes":{"list_id":"shared"}}"""))
            assertEquals(0L, intents.poll(5, TimeUnit.SECONDS))
            replica.command("mutate", JSONObject("""{"mutations":[{"op":"upsert","table":"note",
                "values":{"id":"one","list_id":"shared","title":"queued offline"}}]}"""))
            assertEquals(0L, intents.poll(5, TimeUnit.SECONDS))
        }
    }

    private val schema = JSONObject("""{"version":1,"tables":[{"name":"note","primaryKey":"id","columns":[{"name":"id","type":"string","nullable":false},{"name":"list_id","type":"string","nullable":false},{"name":"title","type":"string","nullable":false}],"scopes":[{"pattern":"list:{list_id}"}]}]}""")
    private fun create(client: SyncularClient, path: String) {
        client.command("create", JSONObject().put("schema", schema).put("clientId", "binding-test").put("dbPath", path))
    }
    private fun database() = File.createTempFile("syncular-", ".db",
        InstrumentationRegistry.getInstrumentation().targetContext.cacheDir).apply { delete() }

    @Test fun unicodeAndOutboxSurviveReopen() {
        val db = database()
        val title = "שלום 🩺"
        SyncularClient().use { client ->
            create(client, db.absolutePath)
            client.command("mutate", JSONObject().put("mutations", JSONArray().put(
                JSONObject().put("op", "upsert").put("table", "note")
                    .put("values", JSONObject().put("id", "one").put("list_id", "shared").put("title", title)))))
            assertEquals(1, client.command("pendingCommitIds").getJSONArray("ids").length())
        }
        SyncularClient().use { client ->
            create(client, db.absolutePath)
            assertEquals(title, client.command("readRows", JSONObject().put("table", "note"))
                .getJSONArray("rows").getJSONObject(0).getJSONObject("values").getString("title"))
            assertEquals(1, client.command("pendingCommitIds").getJSONArray("ids").length())
            assertThrows(SyncularException::class.java) { client.command("notACommand") }
            // A command error must not poison the handle.
            assertEquals(1, client.command("pendingCommitIds").getJSONArray("ids").length())
        }
    }

    @Test fun closeWakesEventPollAndRejectsLaterCalls() {
        val client = SyncularClient()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val started = CountDownLatch(1)
            val poll = executor.submit<JSONObject?> {
                started.countDown()
                try { client.pollEvent(60000) } catch (_: IllegalStateException) { null }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            client.close()
            assertNull(poll.get(5, TimeUnit.SECONDS))
            client.close()
            assertThrows(IllegalStateException::class.java) { client.command("pendingCommitIds") }
            assertThrows(IllegalStateException::class.java) { client.pollEvent() }
        } finally {
            client.close()
            executor.shutdownNow()
        }
    }

    @Test fun missingOrThrowingCredentialsFailClosed() {
        for (throws in listOf(false, true)) {
            val calls = AtomicInteger()
            SyncularClient(JSONObject("""{"baseUrl":"http://127.0.0.1:9","requestTimeoutMs":1000,"roundDeadlineMs":2000}""")) {
                calls.incrementAndGet()
                if (throws) error("Token unavailable")
                null
            }.use { client ->
                create(client, database().absolutePath)
                client.command("subscribe", JSONObject("""{"scopes":{"list_id":"shared"}}"""))
                val result = client.command("sync")
                assertFalse(result.getBoolean("ok"))
                assertTrue("Transport must ask for credentials", calls.get() > 0)
                assertTrue(result.toString(), result.toString().contains("auth_required"))
            }
        }
    }

    @Test fun closeDrainsInFlightHeaderCallback() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val client = SyncularClient(JSONObject("""{"baseUrl":"http://127.0.0.1:9","requestTimeoutMs":1000,"roundDeadlineMs":2000}""")) {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            null
        }
        try {
            create(client, database().absolutePath)
            client.command("subscribe", JSONObject("""{"scopes":{"list_id":"shared"}}"""))
            val sync = executor.submit { client.command("sync") }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val closing = CountDownLatch(1)
            val closed = executor.submit { closing.countDown(); client.close() }
            assertTrue(closing.await(5, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { closed.get(100, TimeUnit.MILLISECONDS) }
            release.countDown()
            sync.get(5, TimeUnit.SECONDS)
            closed.get(5, TimeUnit.SECONDS)
            assertThrows(IllegalStateException::class.java) { client.command("sync") }
        } finally {
            release.countDown()
            client.close()
            executor.shutdownNow()
        }
    }
}
