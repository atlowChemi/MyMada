package atlow.chemi.mymada.integrations

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.sync.failedOperationValues
import atlow.chemi.mymada.sync.pendingCommands
import atlow.chemi.mymada.sync.SyncMetrics
import dev.mymada.syncular.SyncReplica
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real native SQLite/outbox with no transport: run only on an isolated emulator. */
class AccessSyncOfflineTest {
    @Test fun reopenedReplicaReturnsOnlyActiveFailuresInOutcomeAndOperationOrder() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val path = File(app.cacheDir, "outcomes-${UUID.randomUUID()}.db")
        val schema = JSONObject(app.assets.open("sync-schema.json").bufferedReader().use { it.readText() })
        fun open() = SyncReplica(path, schema, "outcome-fixture", JSONObject(), { null }, {})
        try {
            open().use { replica ->
                AccessSync.spec.subscribe(replica, "owner")
                AccessSync.enqueue(replica, "owner", ActivationContract.request(UUID.randomUUID().toString(),
                    "offline@example.test", "Name", "Reason"))
            }
            // Seed the pinned native outcome format only while this disposable replica is closed.
            SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                val template = db.rawQuery("SELECT ops_json FROM _syncular_outbox", null).use {
                    check(it.moveToFirst())
                    JSONArray(it.getString(0)).getJSONObject(0).toString()
                }
                fun op(id: String, table: String = "access_submissions") = JSONObject(template).apply {
                    // Journal operations omit absent versions; the outbox stores explicit null.
                    if (isNull("baseVersion")) remove("baseVersion")
                    put("table", table).put("rowId", id)
                    getJSONObject("values").put("id", id)
                }
                fun outcome(status: String, ops: JSONArray?, resolution: String = "active") {
                    val commit = UUID.randomUUID().toString()
                    // Only redacted failures (no retained operations) can have empty results.
                    val results = JSONArray()
                    if (ops != null) for (index in 0 until ops.length()) {
                        val operation = ops.getJSONObject(index)
                        val record = JSONObject().put("clientCommitId", commit).put("opIndex", index)
                            .put("code", "fixture").put("message", "fixture")
                        results.put(when (status) {
                            "rejected" -> JSONObject().put("status", "error")
                                .put("rejection", record.put("retryable", false))
                            "conflict" -> JSONObject().put("status", "conflict").put("conflict",
                                record.put("table", operation.getString("table")).put("rowId", operation.getString("rowId"))
                                    .put("serverVersion", 1).put("serverRow", JSONObject()))
                            "applied" -> JSONObject().put("status", "applied").put("opIndex", index)
                            else -> error("Unexpected outcome: $status")
                        })
                    }
                    db.execSQL("""INSERT INTO _syncular_commit_outcomes
                        (client_commit_id, status, recorded_at_ms, results_json, operations_json, resolution)
                        VALUES (?, ?, 1, ?, ?, ?)""",
                        arrayOf(commit, status, results.toString(), ops?.toString(), resolution))
                }
                outcome("rejected", JSONArray().put(op("older")))
                outcome("conflict", JSONArray().put(op("first")).put(op("other", "chat_commands")).put(op("last")))
                outcome("rejected", null)
                outcome("applied", JSONArray().put(op("accepted")))
                outcome("conflict", JSONArray().put(op("inactive")), "dismissed")
            }
            open().use { replica ->
                assertEquals(listOf("first", "last", "older"),
                    replica.failedOperationValues("access_submissions").map { it.getString("id") })
                assertEquals(setOf("other"), ChatSync.failures(replica))
                assertEquals("invalid", AccessSync.history(replica).single { it.id == "first" }.state)
            }
        } finally { SQLiteDatabase.deleteDatabase(path) }
    }

    @Test fun backupKeepsQueuedSubmissionOwnerScopedUntilFreshReplicaBootstraps() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as android.app.Application
        val uid = UUID.randomUUID().toString()
        val directory = File(app.cacheDir, uid).apply { mkdirs() }
        val schema = JSONObject(app.assets.open("sync-schema.json").bufferedReader().use { it.readText() })
        val id = UUID.randomUUID().toString()
        val prefs = app.getSharedPreferences("PendingCommands", 0)
        val key = "access_submissions:$uid"
        val events = mutableListOf<Pair<String, Map<String, String>>>()
        fun metrics() = SyncMetrics({ true }, { false }, { name, params -> events += name to params })
        try {
            SyncReplica(File(directory, "old.db"), schema, "old", JSONObject(), { null }, {}).use {
                AccessSync.spec.subscribe(it, uid)
                AccessSync.enqueue(it, uid, ActivationContract.request(id, "offline@example.test", "Name", "Reason"))
                assertFalse(pendingCommands(app, "access", uid, it, metrics()))
            }
            val saved = prefs.getString(key, null)!!
            assertEquals(id, org.json.JSONArray(saved).getJSONObject(0).getString("id"))
            for (owner in listOf(uid, "different-$uid")) {
                SyncReplica(File(directory, "$owner.db"), schema, owner, JSONObject(), { null }, {}).use {
                    AccessSync.spec.subscribe(it, owner)
                    assertFalse(pendingCommands(app, "access", owner, it, metrics()))
                    assertTrue(AccessSync.history(it).isEmpty())
                    assertEquals(saved, prefs.getString(key, null))
                }
            }
            assertEquals(listOf("sync_backlog" to mapOf("replica" to "access",
                "delivery_path" to "foreground", "result" to "queued")), events)
        } finally {
            prefs.edit().remove(key).commit()
            directory.deleteRecursively()
        }
    }

    @Test fun nativeTransportRefreshesCredentialsAndPersistsServerHistory() {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("nativeSyncUrl")
        org.junit.Assume.assumeTrue("Requires the loopback built-Worker fixture", url != null)
        require(java.net.URI(url!!).host == "127.0.0.1") { "Never run this fixture against a live service" }
        val token = requireNotNull(args.getString("nativeSyncBearer"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "native-wire-${UUID.randomUUID()}").apply { mkdirs() }
        val schema = JSONObject(app.assets.open("sync-schema.json").bufferedReader().use { it.readText() })
        val id = UUID.randomUUID().toString()
        val path = File(directory, "replica.db")
        val payload = ActivationContract.request(id, "native@example.test", "Native שלום", "Offline to online")
        val refreshed = java.util.concurrent.atomic.AtomicBoolean()
        try {
            SyncReplica(path, schema, "native-wire", JSONObject(), { null }, {}).use {
                AccessSync.spec.subscribe(it, "native-owner")
                AccessSync.enqueue(it, "native-owner", payload)
                assertEquals("queued", AccessSync.history(it).single().state)
            }
            SyncReplica(path, schema, "native-wire", JSONObject().put("baseUrl", url)
                .put("requestTimeoutMs", 5000).put("roundDeadlineMs", 10000), { question ->
                if (!question.isNull("rejected")) refreshed.set(true)
                JSONObject().put("Authorization", "Bearer ${if (refreshed.get()) token else "stale-fixture"}")
            }, {}).use {
                // Each round is actual protocol work: bootstrap, push acknowledgement and
                // subsequent authority projection. No timers or simulated callbacks.
                var rows = AccessSync.history(it)
                val deadline = android.os.SystemClock.elapsedRealtime() + 15000
                val outcomes = mutableSetOf<String>()
                for (round in 1..50) {
                    if (rows.singleOrNull()?.state == "pending" || android.os.SystemClock.elapsedRealtime() >= deadline) break
                    val outcome = it.command("sync")
                    outcomes += "${outcome.optBoolean("ok")}:${outcome.optString("errorCode")}"
                    rows = AccessSync.history(it)
                    if (outcomes.size == 1 && !outcome.optBoolean("ok") && !refreshed.get()) break
                }
                assertTrue("401 must ask the header provider for refreshed credentials", refreshed.get())
                assertEquals("rounds $outcomes, pending commits ${it.command("pendingCommitIds").getJSONArray("ids").length()}", "pending", rows.single().state)
                assertEquals(id, rows.single().id)
                assertEquals(0, it.command("pendingCommitIds").getJSONArray("ids").length())
                val rejectedId = UUID.randomUUID().toString()
                AccessSync.enqueue(it, "native-owner", payload + ("id" to rejectedId) + ("email" to "invalid"))
                repeat(3) { _ -> it.sync(false) }
                assertEquals("invalid", AccessSync.history(it).single { row -> row.id == rejectedId }.state)
                assertFalse(AccessSync.history(it).single { row -> row.id == rejectedId }.active)
            }
            SyncReplica(path, schema, "native-wire", JSONObject(), { null }, {}).use {
                assertEquals("pending", AccessSync.history(it).single { row -> row.id == id }.state)
                assertEquals(payload["reason"], AccessSync.history(it).single { row -> row.id == id }.reason)
                assertEquals(1, AccessSync.history(it).count { row -> row.state == "invalid" })
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun queuedSubmissionSurvivesDatabaseReopenAndNeverLooksApproved() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "offline-sync-${UUID.randomUUID()}").apply { mkdirs() }
        val path = File(directory, "replica.db")
        val schema = JSONObject(app.assets.open("sync-schema.json").bufferedReader().use { it.readText() })
        fun replica() = SyncReplica(path, schema, "offline-fixture", JSONObject(), { null }, {})
        val id = UUID.randomUUID().toString()
        val payload = ActivationContract.request(id, "offline@example.test", "שם", "First\nשלום 🚑")
        try {
            replica().use { replica ->
                AccessSync.spec.subscribe(replica, "fixture-owner")
                assertEquals(1, replica.command("units").getJSONArray("units").length())
                assertEquals(id, AccessSync.enqueue(replica, "fixture-owner", payload))
                assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
                val row = AccessSync.history(replica).single()
                assertEquals("queued", row.state)
                assertTrue(row.active)
                assertEquals(payload["reason"], row.reason)
            }
            replica().use { replica ->
                assertEquals(id, AccessSync.history(replica).single().id)
                assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
                // Lost local acknowledgement repeats the ID, not the durable mutation.
                assertEquals(id, AccessSync.enqueue(replica, "fixture-owner", payload))
                assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
                assertThrows(IllegalArgumentException::class.java) {
                    AccessSync.enqueue(replica, "fixture-owner", payload + ("id" to UUID.randomUUID().toString()))
                }
                assertThrows(IllegalArgumentException::class.java) {
                    AccessSync.enqueue(replica, "fixture-owner", payload + ("reason" to "different"))
                }
                assertEquals("queued", AccessSync.history(replica).single().state)
            }
        } finally { directory.deleteRecursively() }
    }
}
