package atlow.mymadaadmin

import android.app.Application
import org.json.JSONObject
import java.net.URLEncoder

internal class AdminRequestsBackend(private val app: Application, private val account: AdminAccount,
    private val api: AdminApi = AdminApi(account)) : ActivationRequestsBackend {
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    override fun page(filter: RequestFilter, after: String?) =
        api.call("GET", "/api/admin/codes?filter=${filter.wire}" + (after?.let { "&after=${encode(it)}" } ?: ""))
            .continueWith {
                val json = it.resultOrThrow()
                val rows = json.getJSONArray("requests")
                RequestPage((0 until rows.length()).map { index -> decode(rows.getJSONObject(index)) },
                    json.stringOrNull("next"), json.getLong("revision"), json.longOrNull("nextExpiry"), json.getLong("asOf"))
            }
    override fun detail(id: String) = api.call("GET", "/api/admin/codes/${encode(id)}")
        .continueWith { decode(it.resultOrThrow()) }
    override fun review(id: String, decision: String, reason: String) =
        api.call("POST", "/api/admin/codes/${encode(id)}/review",
            JSONObject().put("decision", decision).apply { if (reason.isNotBlank()) put("reason", reason) })
            .continueWith { decode(it.resultOrThrow()) }

    override fun observe(changed: (Long?, Boolean) -> Unit) =
        observeAdminRevision(app, account, resource = "requests", table = "admin_request_revision", changed = changed)
    private fun com.google.android.gms.tasks.Task<JSONObject>.resultOrThrow(): JSONObject {
        if (!isSuccessful) throw exception ?: IllegalStateException("Request failed")
        return result
    }
    private fun JSONObject.stringOrNull(key: String) = if (isNull(key)) null else getString(key)
    private fun JSONObject.longOrNull(key: String) = if (isNull(key)) null else getLong(key)
    private fun decode(json: JSONObject) = ActivationRequest(
        json.getString("id"), json.getString("name"), json.getString("email"), json.getString("reason"),
        json.getString("state"), json.longOrNull("created_at"), json.longOrNull("reviewed_at"),
        json.longOrNull("expires_at"), json.longOrNull("activated_at"), json.stringOrNull("decision_reason"),
        json.stringOrNull("reviewer_name"), json.stringOrNull("legacy_key"), json.optBoolean("canApprove"),
    )
}
