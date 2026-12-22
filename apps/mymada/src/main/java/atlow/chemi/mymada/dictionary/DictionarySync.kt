package atlow.chemi.mymada.dictionary

import android.app.Application
import android.content.Context
import atlow.chemi.mymada.integrations.ChatSync
import atlow.chemi.mymada.integrations.InstallationIdentity
import atlow.chemi.mymada.integrations.Submission
import atlow.chemi.mymada.integrations.SubmissionReason
import atlow.chemi.mymada.integrations.SubmissionResult
import atlow.chemi.mymada.sync.AppSync
import atlow.chemi.mymada.sync.ReplicaSpec
import atlow.chemi.mymada.sync.SyncMetrics
import atlow.chemi.mymada.sync.complete
import dev.mymada.syncular.SyncReplica
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal object DictionarySync {
    val spec = ReplicaSpec("dictionary", "/dictionary",
        prepare = { app, uid, replica -> synchronized(DictionarySync) {
            val preferences = app.getSharedPreferences("DictionaryDrafts", 0)
            val marker = InstallationIdentity.id(app)
            if (preferences.contains(uid) && preferences.getString("source:$uid", null) != marker &&
                !complete(replica, "owner_id")) false
            else queue(app, uid).drain(uid, replica)
        } },
        schemaAsset = "dictionary-sync-schema.json") { uid ->
        JSONArray().put(JSONObject().put("owner_id", uid))
            .put(JSONObject().put("public_scope", "published"))
    }

    @Synchronized fun queue(app: Application, uid: String): DictionaryQueue {
        val preferences = app.getSharedPreferences("DictionaryDrafts", 0)
        val marker = InstallationIdentity.id(app)
        val previous = "$marker:$uid"
        if (!preferences.contains(uid) && preferences.contains(previous)) {
            check(preferences.edit().putString(uid, preferences.getString(previous, null))
                .putString("source:$uid", marker).remove(previous).commit())
        }
        return DictionaryQueue(
            { preferences.getString(uid, "[]")!! },
            { check(preferences.edit().putString(uid, it).putString("source:$uid", marker).commit()) {
                "Cannot persist dictionary draft" } }, AppSync.metrics, app)
    }

    fun rows(replica: SyncReplica, table: String) = ChatSync.rows(replica, table)

    fun failures(replica: SyncReplica): Set<String> {
        val outcomes = replica.command("commitOutcomes",
            JSONObject().put("query", JSONObject().put("activeOnly", true))).getJSONArray("outcomes")
        return buildSet {
            for (i in 0 until outcomes.length()) {
                val outcome = outcomes.getJSONObject(i)
                if (outcome.optString("status") !in listOf("rejected", "conflict")) continue
                val operations = outcome.optJSONArray("operations") ?: continue
                for (j in 0 until operations.length()) {
                    val op = operations.getJSONObject(j)
                    if (op.optString("table") == "dictionary_commands")
                        op.optJSONObject("values")?.optString("id")?.let(::add)
                }
            }
        }
    }
}

/**
 * Local saves and replica preparation share a lock for journal updates, never network I/O.
 * A second offline save waits for the first receipt's actual suggestion ID. Guessing
 * that ID could reopen a decided proposal or overwrite a different pending proposal.
 */
internal class DictionaryQueue(private val load: () -> String, private val persist: (String) -> Unit,
                               private val metrics: SyncMetrics, private val context: Context) {
    private fun JSONObject.submission() =
        if (isNull("term_id")) Submission.DICTIONARY_ADD else Submission.DICTIONARY_EDIT

    private fun records(): List<JSONObject> = JSONArray(load()).let { array ->
        (0 until array.length()).map(array::getJSONObject)
    }
    private fun save(records: List<JSONObject>) = SyncMetrics.local { persist(JSONArray(records).toString()) }

    private fun isPending(state: String) = state == "waiting" || state == "queued"
    fun hasPending() = records().any { isPending(it.getString("state")) }

    fun submit(key: String, termId: String?, fields: Map<String, Any>, proposal: DictionaryProposal?): String {
        val records = records()
        val previous = records.lastOrNull { it.getString("key") == key && isPending(it.getString("state")) }
        val editor = proposal?.editorId ?: key
        val sameEditor = records.lastOrNull { it.optString("editor") == editor && it.getString("key") == key }
        if (sameEditor != null && sameEditor.getString("state") != "error" &&
            sameEditor.getString("name") == fields["name"] && sameEditor.getString("definition") == fields["definition"])
            return sameEditor.getString("id")
        val ownNewTerm = if (termId == null) records.lastOrNull { it.getString("key") == key } else null
        val id = UUID.randomUUID().toString()
        val record = JSONObject(fields).put("id", id).put("key", key).put("editor", editor)
            .put("term_id", termId ?: JSONObject.NULL)
            .put("suggestion_id", proposal?.suggestionId ?: sameEditor?.nullable("suggestion_id") ?: ownNewTerm?.nullable("suggestion_id") ?: JSONObject.NULL)
            .put("after", previous?.getString("id") ?: sameEditor?.takeIf { it.getString("state") == "accepted" }?.getString("id")
                ?: proposal?.commandId ?: JSONObject.NULL)
            .put("state", "waiting")
        record.submission().record(context, SubmissionResult.ATTEMPTED)
        save(records + record)
        record.submission().record(context, SubmissionResult.QUEUED)
        metrics.backlog("dictionary", wasPending = records.any { isPending(it.optString("state")) },
            pending = true, rejected = false)
        return id
    }

    fun pending(key: String, replica: SyncReplica): DictionaryProposal? {
        val draft = records().lastOrNull { it.getString("key") == key }
        if (draft != null && draft.getString("state") != "accepted" &&
            draft.optString("error") != "suggestion_conflict") {
            return DictionaryProposal(draft.getString("name"), draft.getString("definition"),
                draft.nullable("suggestion_id"),
                draft.getString("id").takeIf { isPending(draft.getString("state")) })
        }
        val row = DictionarySync.rows(replica, "dictionary_pending_rows").firstOrNull {
            it.nullable("term_id") == key || it.getString("id") == draft?.nullable("suggestion_id")
        }
        if (row == null) {
            // Receipt publication can precede the pending-row projection. Keep the
            // returned ID as a decision guard, never infer a new proposal from that gap.
            if (draft?.getString("state") == "accepted" && !draft.optBoolean("observed"))
                return DictionaryProposal(draft.getString("name"), draft.getString("definition"),
                    draft.getString("suggestion_id"))
            return null
        }
        return DictionaryProposal(row.getString("name"), row.getString("definition"), row.getString("id"))
    }

    fun errors() = records().associateBy { it.getString("key") }.values
        .filter { it.getString("state") == "error" }
        .associate { it.getString("id") to DictionaryRejected(it.getString("name"), it.optString("error")) }

    fun drain(uid: String, replica: SyncReplica,
              commands: Map<String, JSONObject> = DictionarySync.rows(replica, "dictionary_commands").associateBy { it.getString("id") },
              rejected: Set<String> = DictionarySync.failures(replica)): Boolean {
        val records = records()
        val pendingIds = DictionarySync.rows(replica, "dictionary_pending_rows").map { it.getString("id") }.toSet()
        var queued = false
        var wasPending = false
        var newError = false
        // Only report new terminal transitions once the entire checkpoint succeeds.
        val outcomes = mutableListOf<() -> Unit>()
        fun JSONObject.terminal(result: SubmissionResult, reason: SubmissionReason? = null) {
            val event = submission()
            outcomes += { event.record(context, result, reason = reason) }
        }
        fun JSONObject.reject(reason: String) {
            put("state", "error").put("error", reason)
            newError = true
        }
        for (record in records) {
            val id = record.getString("id")
            if (record.getString("state") in listOf("accepted", "error")) {
                if (record.nullable("suggestion_id") in pendingIds) record.put("observed", true)
                continue
            }
            wasPending = true
            val command = commands[id]
            if (id in rejected) {
                record.reject("rejected")
                record.terminal(SubmissionResult.REJECTED)
                continue
            }
            if (command != null && !command.isNull("result")) {
                val receipt = JSONObject(command.getString("result"))
                require(receipt.getString("id") == id)
                val result = receipt.getString("result")
                if (result == "accepted") {
                    record.put("state", "accepted").put("suggestion_id", receipt.getString("suggestion_id"))
                    record.terminal(SubmissionResult.ACKNOWLEDGED)
                } else {
                    record.reject(result)
                    record.terminal(SubmissionResult.REJECTED,
                        reason = if (result == "suggestion_conflict") SubmissionReason.CONFLICT else null)
                }
                if (record.nullable("suggestion_id") in pendingIds) record.put("observed", true)
                continue
            }
            if (command != null) {
                record.put("state", "queued")
                continue
            }
            val after = record.nullable("after")
            if (after != null) {
                val previous = records.firstOrNull { it.getString("id") == after }
                when (previous?.getString("state")) {
                    "accepted" -> {
                        val actual = previous.getString("suggestion_id")
                        val expected = record.nullable("suggestion_id")
                        if (expected != null && expected != actual) {
                            record.reject("suggestion_conflict")
                            record.terminal(SubmissionResult.BLOCKED, SubmissionReason.CONFLICT)
                            continue
                        }
                        record.put("suggestion_id", actual)
                    }
                    "error", null -> {
                        if (previous != null && record.isNull("suggestion_id"))
                            record.put("suggestion_id", previous.get("suggestion_id"))
                        record.reject(previous?.optString("error", "rejected") ?: "rejected")
                        record.terminal(SubmissionResult.BLOCKED, SubmissionReason.DEPENDENCY)
                        continue
                    }
                    else -> continue
                }
            }
            val values = JSONObject().put("id", id).put("kind", "save").put("owner_id", uid)
                .put("term_id", record.get("term_id")).put("suggestion_id", record.get("suggestion_id"))
                .put("name", record.getString("name")).put("definition", record.getString("definition"))
            replica.command("mutate", JSONObject().put("mutations", JSONArray().put(JSONObject()
                .put("op", "upsert").put("table", "dictionary_commands").put("values", values))))
            record.put("state", "queued")
            queued = true
        }
        // The intent is durable before mutate; a crash between mutate and this checkpoint
        // recovers by the same command UUID instead of creating another suggestion.
        save(records)
        outcomes.forEach { it() }
        if (wasPending) metrics.backlog("dictionary", wasPending = true,
            pending = records.any { isPending(it.optString("state")) }, rejected = newError)
        return queued
    }
}

private fun JSONObject.nullable(key: String): String? = if (isNull(key)) null else getString(key)
