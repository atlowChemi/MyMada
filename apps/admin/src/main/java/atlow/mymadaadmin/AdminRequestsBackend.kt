package atlow.mymadaadmin

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    override fun observe(changed: (Long?, Boolean) -> Unit): Closeable {
        val closed = AtomicBoolean(false)
        val executor = Executors.newSingleThreadScheduledExecutor()
        val main = Handler(Looper.getMainLooper())
        var replica: SyncReplica? = null
        fun notify(revision: Long?, available: Boolean) {
            main.post { if (!closed.get()) changed(revision, available) }
        }
        fun readRevision() {
            val rows = replica?.command("readRows", JSONObject().put("table",
                "admin_request_revision"))?.getJSONArray("rows")
            notify(if (rows != null && rows.length() > 0) rows.getJSONObject(0).getJSONObject("values").getLong("revision") else null, true)
        }
        executor.scheduleWithFixedDelay({
            if (!closed.get()) try {
                if (replica == null) {
                    val identity = java.security.MessageDigest.getInstance("SHA-256").digest(account.uid.toByteArray())
                        .joinToString("") { "%02x".format(it) }
                    replica = SyncReplica(File(app.noBackupFilesDir, "admin-requests/$identity.db"),
                        JSONObject(app.assets.open("sync-schema.json").bufferedReader().use { it.readText() }),
                        "admin-requests-$identity", JSONObject().put("baseUrl", BuildConfig.BACKEND_URL + "/admin-requests")
                            .put("requestTimeoutMs", 10000).put("roundDeadlineMs", 15000),
                        { question -> JSONObject().put("Authorization", "Bearer " +
                            Tasks.await(account.bearer(!question.isNull("rejected")), 30, TimeUnit.SECONDS)) },
                        { if (!closed.get()) runCatching { executor.execute { if (!closed.get()) runCatching { readRevision() }.onFailure { notify(null, false) } } } })
                    replica!!.command("subscribe", JSONObject().put("scopes", JSONObject().put("admin_scope", "requests")))
                }
                if (replica!!.sync(true)) readRevision() else notify(null, false)
            } catch (_: Exception) { notify(null, false) }
        }, 0, 30, TimeUnit.SECONDS)
        return Closeable {
            closed.set(true)
            executor.execute { replica?.close() }
            executor.shutdown()
        }
    }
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
