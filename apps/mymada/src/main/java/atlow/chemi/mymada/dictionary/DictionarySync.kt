package atlow.chemi.mymada.dictionary

import android.app.Application
import atlow.chemi.mymada.integrations.ChatSync
import atlow.chemi.mymada.integrations.InstallationIdentity
import atlow.chemi.mymada.sync.ReplicaSpec
import dev.mymada.syncular.SyncReplica
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal object DictionarySync {
    val spec = ReplicaSpec("dictionary", "/dictionary",
        prepare = { app, uid, replica -> queue(app, uid).drain(uid, replica) },
        schemaAsset = "dictionary-sync-schema.json") { uid ->
        JSONArray().put(JSONObject().put("owner_id", uid))
            .put(JSONObject().put("public_scope", "published"))
    }

    fun queue(app: Application, uid: String): DictionaryQueue {
        val preferences = app.getSharedPreferences("DictionaryDrafts", 0)
        val key = "${InstallationIdentity.id(app)}:$uid"
        return DictionaryQueue(
            { preferences.getString(key, "[]")!! },
            { check(preferences.edit().putString(key, it).commit()) { "Cannot persist dictionary draft" } })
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
 * Serial-worker journal for full drafts and dependencies between immutable commands.
 * A second offline save waits for the first receipt's actual suggestion ID. Guessing
 * that ID could reopen a decided proposal or overwrite a different pending proposal.
 */
internal class DictionaryQueue(private val load: () -> String, private val persist: (String) -> Unit) {
    private fun records(): List<JSONObject> = JSONArray(load()).let { array ->
        (0 until array.length()).map(array::getJSONObject)
    }
    private fun save(records: List<JSONObject>) = persist(JSONArray(records).toString())

    fun submit(key: String, termId: String?, fields: Map<String, Any>, proposal: DictionaryProposal?): String {
        val records = records()
        val previous = records.lastOrNull { it.getString("key") == key && it.getString("state") in listOf("waiting", "queued") }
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
        save(records + record)
        return id
    }

    fun pending(key: String, replica: SyncReplica): DictionaryProposal? {
        val draft = records().lastOrNull { it.getString("key") == key }
        if (draft != null && draft.getString("state") != "accepted" &&
            draft.optString("error") != "suggestion_conflict") {
            return DictionaryProposal(draft.getString("name"), draft.getString("definition"),
                draft.nullable("suggestion_id"),
                draft.getString("id").takeIf { draft.getString("state") in listOf("waiting", "queued") })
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

    fun errors(): Set<String> = records().filter { it.getString("state") == "error" }.map { it.getString("id") }.toSet()
    fun state(id: String): String = records().first { it.getString("id") == id }.getString("state")
    fun failure(id: String): String = records().first { it.getString("id") == id }.optString("error", "rejected")

    fun drain(uid: String, replica: SyncReplica,
              commands: Map<String, JSONObject> = DictionarySync.rows(replica, "dictionary_commands").associateBy { it.getString("id") },
              rejected: Set<String> = DictionarySync.failures(replica)): Boolean {
        val records = records()
        val pendingIds = DictionarySync.rows(replica, "dictionary_pending_rows").map { it.getString("id") }.toSet()
        var queued = false
        for (record in records) {
            val id = record.getString("id")
            if (record.getString("state") in listOf("accepted", "error")) {
                if (record.nullable("suggestion_id") in pendingIds) record.put("observed", true)
                continue
            }
            val command = commands[id]
            if (id in rejected) {
                record.put("state", "error").put("error", "rejected")
                continue
            }
            if (command != null && !command.isNull("result")) {
                val receipt = JSONObject(command.getString("result"))
                require(receipt.getString("id") == id)
                val accepted = receipt.getString("result") == "accepted"
                record.put("state", if (accepted) "accepted" else "error")
                if (!accepted) record.put("error", receipt.getString("result"))
                if (accepted) record.put("suggestion_id", receipt.getString("suggestion_id"))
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
                            record.put("state", "error").put("error", "suggestion_conflict")
                            continue
                        }
                        record.put("suggestion_id", actual)
                    }
                    "error", null -> {
                        if (previous != null && record.isNull("suggestion_id"))
                            record.put("suggestion_id", previous.get("suggestion_id"))
                        record.put("state", "error").put("error", previous?.optString("error", "rejected") ?: "rejected")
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
        return queued
    }
}

private fun JSONObject.nullable(key: String): String? = if (isNull(key)) null else getString(key)
