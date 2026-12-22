package atlow.chemi.mymada.sync

import atlow.chemi.mymada.integrations.DiagnosticOperation
import atlow.chemi.mymada.integrations.FailureCategory
import atlow.chemi.mymada.integrations.SafeDiagnostics
import com.google.firebase.perf.FirebasePerformance
import dev.mymada.syncular.SyncularException
import org.json.JSONException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

private typealias FinishTrace = (Map<String, String>) -> Unit

internal class SyncMetrics(
    private val foreground: () -> Boolean,
    private val online: () -> Boolean,
    private val event: (String, Map<String, String>) -> Unit,
    private val start: (String) -> FinishTrace = { name ->
        val trace = FirebasePerformance.getInstance().newTrace(name)
        trace.start()
        fun finish(attributes: Map<String, String>) {
            try { attributes.forEach { (key, value) -> trace.putAttribute(key, value) } }
            finally { trace.stop() }
        }
        ::finish
    },
) {
    private val degraded = ConcurrentHashMap.newKeySet<String>()

    private fun labels(name: String, result: String, failure: String? = null) = buildMap {
        put("replica", name)
        put("delivery_path", if (foreground()) "foreground" else "background")
        put("result", result)
        if (failure != null) put("failure_category", failure)
    }

    // Compare durable checkpoints, not process memory. A rejection can also empty the queue.
    fun backlog(name: String, wasPending: Boolean, pending: Boolean, rejected: Boolean) {
        if (name !in replicas) return
        if (rejected) runCatching { event("sync_backlog", labels(name, "rejected")) }
        if (wasPending != pending) runCatching {
            event("sync_backlog", labels(name, if (pending) "queued" else "drained"))
        }
    }

    /** One SyncRefresh work item, including setup and reconciliation. Null means success. */
    fun round(name: String, work: () -> CompletableFuture<String?>): CompletableFuture<Boolean> {
        if (name !in replicas) return work().thenApply { it == null }
        val finish = runCatching { start("sync_round") }.getOrNull()
        fun end(code: String?, error: Throwable?): Boolean {
            val cause = if (error is CompletionException) error.cause else error
            val failure = when {
                cause is CancellationException || cause is InterruptedException -> "cancelled"
                cause is ExecutionException || cause is TimeoutException -> "auth"
                error != null -> "local"
                code == null -> null
                code == "client.round_cancelled" -> "cancelled"
                code == "sync.auth_required" || code == "sync.forbidden" -> "auth"
                code == "transport.timeout" -> "timeout"
                code == "transport.failed" -> "transport"
                else -> "exchange"
            }
            val result = when {
                failure == null -> "success"
                failure == "cancelled" -> "cancelled"
                !runCatching(online).getOrDefault(false) -> "offline"
                else -> "failure"
            }
            runCatching { finish?.invoke(labels(name, result, failure)) }
            if (failure == "local" && cause != null) localFailure(cause)
            runCatching {
                if (failure == null && degraded.remove(name)) event("sync_health", labels(name, "recovered"))
                if (result == "failure" && degraded.add(name))
                    event("sync_health", labels(name, "degraded", failure))
            }
            return failure == null
        }
        val task = try { work() } catch (error: Throwable) {
            end(null, error)
            throw error
        }
        return task.handle(::end)
    }

    companion object {
        private val replicas = setOf("access", "chat", "dictionary")

        inline fun <T> local(work: () -> T): T = try {
            work()
        } catch (error: Exception) {
            localFailure(error)
            throw error
        }

        fun localFailure(error: Throwable) {
            // Do not report auth, transport, cancellation or feature validation failures.
            if (error is CancellationException) return
            if (error is IllegalStateException || error is JSONException || error is SyncularException)
                SafeDiagnostics.shared.failure(DiagnosticOperation.SYNC_REPLICA, FailureCategory.INVALID_STATE, error)
        }
    }
}
