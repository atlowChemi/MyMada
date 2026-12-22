package atlow.chemi.mymada.sync

import dev.mymada.syncular.SyncReplica
import org.json.JSONObject

internal fun SyncReplica.rowValues(table: String): List<JSONObject> {
    val rows = command("readRows", JSONObject().put("table", table)).getJSONArray("rows")
    return (0 until rows.length()).map { rows.getJSONObject(it).getJSONObject("values") }
}

internal fun SyncReplica.failedOperationValues(table: String): List<JSONObject> {
    val outcomes = command("commitOutcomes", JSONObject().put("query",
        JSONObject().put("activeOnly", true))).getJSONArray("outcomes")
    return buildList {
        for (index in 0 until outcomes.length()) {
            val outcome = outcomes.getJSONObject(index)
            when (outcome.optString("status")) {
                "rejected", "conflict" -> Unit
                else -> continue
            }
            val operations = outcome.optJSONArray("operations") ?: continue
            for (i in 0 until operations.length()) {
                val op = operations.getJSONObject(i)
                if (op.optString("table") == table) op.optJSONObject("values")?.let { add(it) }
            }
        }
    }
}
