package atlow.chemi.mymada.integrations

import android.app.Application
import atlow.chemi.mymada.sync.AppSync
import atlow.chemi.mymada.sync.pendingCommands
import atlow.chemi.mymada.sync.ReplicaSpec
import org.json.JSONArray
import org.json.JSONObject
import dev.mymada.syncular.SyncReplica

/** Access feature adapter. Only the read-only history table can confer activated status. */
internal object AccessSync {
    val spec = ReplicaSpec("access", "/access") { uid -> JSONArray().put(JSONObject().put("owner_id", uid)) }

    fun enqueue(app: Application, payload: Map<String, Any>) = AppSync.local(app, spec.name) { uid, replica ->
        enqueue(replica, uid, payload).also { pendingCommands(app, spec.name, uid, replica) }
    }.addOnSuccessListener { AppSync.refresh(app, spec.name) }

    internal fun enqueue(replica: SyncReplica, uid: String, payload: Map<String, Any>): String {
        val id = payload["id"] as String
        val pending = replica.command("readRows", JSONObject().put("table", "access_submissions")).getJSONArray("rows")
        val existing = (0 until pending.length()).map { pending.getJSONObject(it).getJSONObject("values") }
        val failed = failedRows(replica).map { it.getString("id") }.toSet()
        existing.firstOrNull { it.getString("id") !in failed && (it.optString("result") == "" || it.isNull("result")) }?.let {
            require(it.getString("id") == id) { "A submission is already queued" }
        }
        existing.firstOrNull { it.getString("id") == id }?.let {
            require(listOf("name", "email", "reason").all { key -> it.getString(key) == payload[key] }) {
                "Submission ID already belongs to different fields"
            }
        }
        if (existing.none { it.getString("id") == id }) replica.command("mutate", JSONObject().put("mutations",
            JSONArray().put(JSONObject().put("op", "upsert").put("table", "access_submissions")
                .put("values", JSONObject(payload).put("owner_id", uid)))))
        return id
    }

    fun history(app: Application) = AppSync.local(app, spec.name) { _, replica -> history(replica) }

    internal fun history(replica: SyncReplica): List<AccessRequest> {
        fun rows(table: String): List<JSONObject> {
            val result = replica.command("readRows", JSONObject().put("table", table)).getJSONArray("rows")
            return (0 until result.length()).map { result.getJSONObject(it).getJSONObject("values") }
        }
        val history = rows("access_history").map { row ->
            val json = JSONObject(row.getString("data"))
            val state = when {
                !json.isNull("activated_at") -> "activated"
                json.getString("status") == "approved" && json.optLong("expires_at") <= System.currentTimeMillis() -> "expired"
                else -> json.getString("status")
            }
            AccessRequest(json.getString("id"), state, json.getString("name"), json.getString("email"),
                json.getString("reason"), json.getLong("created_at"),
                if (json.isNull("decision_reason")) null else json.getString("decision_reason"),
                if (json.isNull("expires_at")) null else json.getLong("expires_at"))
        }
        val failures = failedRows(replica)
        val pending = (rows("access_submissions") + failures).distinctBy { it.getString("id") }
            .filter { row -> history.none { it.id == row.getString("id") } }
            .map { row -> AccessRequest(row.getString("id"),
                if (failures.any { it.getString("id") == row.getString("id") }) "invalid"
                else when (row.optString("result")) { "duplicate" -> "duplicate"; "invalid" -> "invalid"; else -> "queued" },
                row.getString("name"), row.getString("email"), row.getString("reason"), 0) }
        return (history + pending).sortedByDescending { it.createdAt }
    }

    internal fun failedRows(replica: SyncReplica): List<JSONObject> {
        val outcomes = replica.command("commitOutcomes", JSONObject().put("query",
            JSONObject().put("activeOnly", true))).getJSONArray("outcomes")
        return (0 until outcomes.length()).flatMap { index ->
            val outcome = outcomes.getJSONObject(index)
            val operations = outcome.optJSONArray("operations") ?: JSONArray()
            if (outcome.optString("status") !in listOf("rejected", "conflict")) emptyList()
            else (0 until operations.length()).mapNotNull {
                val op = operations.getJSONObject(it)
                if (op.optString("table") == "access_submissions") op.optJSONObject("values") else null
            }
        }
    }
}
