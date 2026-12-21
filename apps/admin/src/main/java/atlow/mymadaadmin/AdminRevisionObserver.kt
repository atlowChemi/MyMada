package atlow.mymadaadmin

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import dev.mymada.syncular.SyncWakeScheduler
import dev.mymada.syncular.SyncRefresh
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Only a revision signal is replicated; private lists remain bounded HTTP pages. */
internal fun observeAdminRevision(app: Application, account: AdminAccount, resource: String,
    table: String, changed: (Long?, Boolean) -> Unit): Closeable {
    val closed = AtomicBoolean(false)
    val executor = Executors.newSingleThreadScheduledExecutor()
    val network = Executors.newSingleThreadExecutor()
    val main = Handler(Looper.getMainLooper())
    var replica: SyncReplica? = null
    fun notify(revision: Long?, available: Boolean) {
        main.post { if (!closed.get()) changed(revision, available) }
    }
    fun readRevision() {
        val rows = replica?.command("readRows", JSONObject().put("table", table))?.getJSONArray("rows")
        notify(if (rows != null && rows.length() > 0)
            rows.getJSONObject(0).getJSONObject("values").getLong("revision") else null, true)
    }
    lateinit var wake: SyncWakeScheduler
    lateinit var refresh: SyncRefresh
    refresh = SyncRefresh(executor) {
        if (closed.get()) CompletableFuture.completedFuture(false)
        else try {
            if (replica == null) {
                val installation = File(app.noBackupFilesDir, "admin-installation").readText()
                val identity = java.security.MessageDigest.getInstance("SHA-256").digest("$installation:${account.uid}".toByteArray())
                    .joinToString("") { "%02x".format(it) }
                val created = SyncReplica(File(app.noBackupFilesDir, "admin-$resource/$identity.db"),
                    JSONObject(app.assets.open("sync-schema.json").bufferedReader().use { it.readText() }),
                    "admin-$resource-$identity", JSONObject().put("baseUrl", BuildConfig.BACKEND_URL + "/admin-$resource")
                        .put("requestTimeoutMs", 10000).put("roundDeadlineMs", 15000),
                    { question -> JSONObject().put("Authorization", "Bearer " +
                        Tasks.await(account.bearer(!question.isNull("rejected")), 30, TimeUnit.SECONDS)) },
                    { if (!closed.get()) runCatching { executor.execute {
                        if (!closed.get()) runCatching { readRevision() }.onFailure { notify(null, false) }
                    } } }, syncRequested = wake::request, owner = executor)
                try {
                    created.command("subscribe", JSONObject().put("scopes", JSONObject().put("admin_scope", resource)))
                    replica = created
                } catch (error: Throwable) {
                    created.close()
                    throw error
                }
            }
            replica!!.syncAsync(network, realtime = { !closed.get() },
                captured = refresh::captured).handleAsync({ result, error ->
                val success = error == null && result.optBoolean("ok")
                if (!closed.get()) {
                    if (success) {
                        try { readRevision() } catch (_: Exception) {
                            notify(null, false)
                            return@handleAsync false
                        }
                    } else notify(null, false)
                }
                success
            }, executor)
        } catch (_: Exception) {
            notify(null, false)
            CompletableFuture.completedFuture(false)
        }
    }
    wake = SyncWakeScheduler(executor) {
        refresh.request().whenComplete { ok, error ->
            if (!closed.get()) wake.request(if (error == null && ok == true) 300_000 else 30_000)
        }
    }
    wake.request(0)
    return Closeable {
        closed.set(true)
        wake.close()
        refresh.close()
        executor.execute {
            try { replica?.close() } finally { network.shutdown() }
        }
        executor.shutdown()
    }
}
