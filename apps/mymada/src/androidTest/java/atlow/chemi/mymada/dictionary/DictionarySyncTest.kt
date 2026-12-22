package atlow.chemi.mymada.dictionary

import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.sync.SyncMetrics
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Real pinned JNI/schema/subscriptions/mutations; synthetic receipts test client decisions only. */
class DictionarySyncTest {
    @get:org.junit.Rule val analytics = atlow.chemi.mymada.ToolAnalyticsFixture()

    @Test fun editorUsesCompleteLocalStateWithinOneSecondEvenWhenRefreshStalls() {
        val edit = DictionaryProposal("Edited", "Pending definition", "suggestion")
        val network = TaskCompletionSource<Boolean>()
        for (proposal in listOf(edit, null)) {
            val lookup = pendingDictionaryEdit(read = { Tasks.forResult(PendingSnapshot(proposal)) },
                refresh = { network.task })
            assertEquals(proposal, Tasks.await(lookup, 1, TimeUnit.SECONDS))
        }
        assertFalse(network.task.isComplete)

        var snapshot: PendingSnapshot? = null
        val cold = pendingDictionaryEdit(read = { Tasks.forResult(snapshot) }, refresh = {
            snapshot = PendingSnapshot(edit)
            Tasks.forResult(true)
        })
        assertEquals(edit, Tasks.await(cold, 1, TimeUnit.SECONDS))
        val incomplete = pendingDictionaryEdit(read = { Tasks.forResult(null) }, refresh = { Tasks.forResult(false) })
        assertThrows(java.util.concurrent.ExecutionException::class.java) { Tasks.await(incomplete, 1, TimeUnit.SECONDS) }
    }

    @Test fun publicPaginationNeverCommitsPartialOrMalformedSnapshots() {
        fun page(id: String, next: String?) = JSONObject().put("terms", org.json.JSONArray().put(
            JSONObject().put("id", id).put("name", "Term $id").put("definition", "Definition $id")))
            .put("next", next ?: JSONObject.NULL)
        val calls = mutableListOf<String?>()
        val entries = publishedDictionary {
            calls += it
            if (it == null) page("one", "one") else page("two", null)
        }
        assertEquals(listOf(null, "one"), calls)
        assertEquals(listOf("one", "two"), entries.map { it.key })
        for (response in listOf<(String?) -> JSONObject>(
            { if (it == null) page("one", "one") else error("offline") },
            { page("one", "one") },
            { JSONObject("""{"terms":[{"id":"bad","name":4,"definition":"text"}],"next":null}""") }
        )) {
            var committed = entries
            try { committed = publishedDictionary(response); fail("Invalid snapshot accepted") }
            catch (_: Exception) { assertSame(entries, committed) }
        }
    }

    @Test fun independentUnitsDurableOfflineEditsAndModerationRace() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "dictionary-${UUID.randomUUID()}").apply { mkdirs() }
        val journal = File(directory, "drafts.json")
        val events = mutableListOf<Pair<String, Map<String, String>>>()
        var foreground = true
        fun queue() = DictionaryQueue({ if (journal.exists()) journal.readText() else "[]" }, journal::writeText,
            SyncMetrics({ foreground }, { false }, { name, params -> events += name to params }), app)
        fun open() = SyncReplica(File(directory, "dictionary.db"),
            JSONObject(app.assets.open(DictionarySync.spec.schemaAsset).bufferedReader().use { it.readText() }),
            "dictionary-fixture", JSONObject(), { null }, {}).also { DictionarySync.spec.subscribe(it, "owner") }
        var first = ""
        var second = ""
        try {
            open().use { replica ->
                assertEquals(2, replica.command("units").getJSONArray("units").length())
                DictionarySync.spec.subscribe(replica, "owner")
                assertEquals(2, replica.command("units").getJSONArray("units").length())
                assertFalse(queue().hasPending())
                first = queue().submit("term", "term", mapOf("name" to "One", "definition" to "Full one"), null)
                assertTrue(queue().hasPending())
                assertEquals(first, queue().submit("term", "term", mapOf("name" to "One", "definition" to "Full one"), null))
                assertTrue(queue().drain("owner", replica))
                val proposal = queue().pending("term", replica)!!
                assertEquals(first, proposal.commandId)
                second = queue().submit("term", "term", mapOf("name" to "Two", "definition" to "Full two"), proposal)
                assertFalse(queue().drain("owner", replica))
                assertEquals("Two", queue().pending("term", replica)!!.name)
                assertEquals(1, replica.command("pendingCommitIds").getJSONArray("ids").length())
                assertTrue(DictionarySync.rows(replica, "dictionary_term_rows").isEmpty())
            }
            foreground = false
            open().use { replica ->
                assertEquals("Full two", queue().pending("term", replica)!!.definition)
                assertTrue(queue().hasPending())
                assertEquals(first, DictionarySync.rows(replica, "dictionary_commands").single().getString("id"))
                val suggestion = UUID.randomUUID().toString()
                fun receipt(id: String, result: String) = JSONObject().put("id", id).put("result",
                    JSONObject().put("id", id).put("result", result).put("suggestion_id", suggestion).toString())
                // Actual authority ID may differ from first UUID if an own pending proposal existed.
                assertTrue(queue().drain("owner", replica, mapOf(first to receipt(first, "accepted"))))
                val command = DictionarySync.rows(replica, "dictionary_commands").single { it.getString("id") == second }
                assertEquals(suggestion, command.getString("suggestion_id"))
                assertEquals("Full two", command.getString("definition"))
                assertTrue(command.isNull("current_revision_id"))
                queue().drain("owner", replica, mapOf(second to receipt(second, "suggestion_conflict")))
                queue().drain("owner", replica)
                val labels = mapOf("replica" to "dictionary", "delivery_path" to "background")
                assertEquals(listOf(
                    "sync_backlog" to mapOf("replica" to "dictionary", "delivery_path" to "foreground", "result" to "queued"),
                    "sync_backlog" to (labels + ("result" to "rejected")),
                    "sync_backlog" to (labels + ("result" to "drained"))), events)
                assertEquals(listOf(
                    "dictionary_edit result=attempted", "dictionary_edit result=queued",
                    "dictionary_edit result=attempted", "dictionary_edit result=queued",
                    "dictionary_edit result=acknowledged", "dictionary_edit reason=conflict result=rejected"
                ), analytics.events)
                assertFalse(queue().hasPending())
                assertEquals(mapOf(second to DictionaryRejected("Two", "suggestion_conflict")), queue().errors())
                assertNull("Reopening must reread authority after a decision", queue().pending("term", replica))
                val saved = org.json.JSONArray(journal.readText()).getJSONObject(1)
                assertEquals("Two", saved.getString("name"))
                assertEquals(suggestion, saved.getString("suggestion_id"))
                assertTrue(DictionarySync.rows(replica, "dictionary_term_rows").isEmpty())
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun duplicateNewNamesStayIndependentAndNativeFailureDoesNotPublish() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "dictionary-${UUID.randomUUID()}").apply { mkdirs() }
        var journal = "[]"
        var writable = true
        val queue = DictionaryQueue({ journal }, {
            if (!writable) throw java.io.IOException("fixture")
            journal = it
        }, SyncMetrics({ true }, { false }, { _, _ -> }), app)
        try {
            SyncReplica(File(directory, "dictionary.db"),
                JSONObject(app.assets.open(DictionarySync.spec.schemaAsset).bufferedReader().use { it.readText() }),
                "dictionary-fixture", JSONObject(), { null }, {}).use { replica ->
                DictionarySync.spec.subscribe(replica, "owner")
                val first = queue.submit("new-a", null, mapOf("name" to "Same", "definition" to "A"), null)
                val second = queue.submit("new-b", null, mapOf("name" to "Same", "definition" to "B"), null)
                queue.drain("owner", replica)
                assertNotEquals(first, second)
                assertEquals(2, DictionarySync.rows(replica, "dictionary_commands").size)
                val suggestion = UUID.randomUUID().toString()
                val receipt = JSONObject().put("id", first).put("result", JSONObject()
                    .put("id", first).put("result", "accepted").put("suggestion_id", suggestion).toString())
                writable = false
                assertThrows(java.io.IOException::class.java) {
                    queue.drain("owner", replica, commands = mapOf(first to receipt))
                }
                writable = true
                queue.drain("owner", replica, commands = mapOf(first to receipt))
                assertEquals(suggestion, queue.pending("new-a", replica)!!.suggestionId)
                // A restored editor retains the accepted proposal identity even without a
                // pending-row snapshot; moderation between these saves cannot reopen it.
                val late = queue.submit("new-a", null, mapOf("name" to "Same", "definition" to "Revised A"), null)
                queue.drain("owner", replica, rejected = setOf(second))
                queue.drain("owner", replica, rejected = setOf(second))
                assertEquals(listOf(
                    "dictionary_add result=attempted", "dictionary_add result=queued",
                    "dictionary_add result=attempted", "dictionary_add result=queued",
                    "dictionary_add result=acknowledged",
                    "dictionary_add result=attempted", "dictionary_add result=queued",
                    "dictionary_add result=rejected"
                ), analytics.events)
                assertEquals(suggestion, DictionarySync.rows(replica, "dictionary_commands")
                    .single { it.getString("id") == late }.getString("suggestion_id"))
                assertEquals(mapOf(second to DictionaryRejected("Same", "rejected")), queue.errors())
                assertEquals("B", queue.pending("new-b", replica)!!.definition)
                assertTrue(DictionarySync.rows(replica, "dictionary_term_rows").isEmpty())
                analytics.reset()
                val changed = mapOf("name" to "Same", "definition" to "Another change")
                writable = false
                assertThrows(java.io.IOException::class.java) { queue.submit("new-a", null, changed, null) }
                assertEquals(listOf("dictionary_add result=attempted"), analytics.events)
                writable = true
                queue.submit("new-a", null, changed, null)
                queue.drain("owner", replica, rejected = setOf(late))
                queue.drain("owner", replica, rejected = setOf(late))
                assertEquals(listOf(
                    "dictionary_add result=attempted",
                    "dictionary_add result=attempted", "dictionary_add result=queued",
                    "dictionary_add result=rejected", "dictionary_add reason=dependency result=blocked"
                ), analytics.events)
            }
        } finally { directory.deleteRecursively() }
    }
}
