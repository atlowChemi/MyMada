package dev.mymada.syncular

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Executor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

/**
 * One persisted replica. Feature code owns its schema, subscriptions and row decoding;
 * this owner handles native lifetime and realtime event draining. Use syncAsync to
 * keep network exchanges separate from local state commands.
 */
class SyncReplica(
    path: File,
    schema: JSONObject,
    clientId: String,
    transport: JSONObject,
    headers: (JSONObject) -> JSONObject?,
    private val changed: () -> Unit,
    private val syncRequested: (delayMillis: Long) -> Unit = {},
    private val owner: Executor = Executor { it.run() },
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val client = SyncularClient(transport, headers)
    private val events: Thread
    private val connections = Executors.newSingleThreadExecutor()
    private var connecting: CompletableFuture<JSONObject>? = null

    init {
        try {
            path.parentFile?.mkdirs()
            client.command("create", JSONObject().put("dbPath", path.absolutePath)
                .put("schema", schema).put("clientId", clientId))
            events = Thread({
                while (!closed.get()) {
                    try {
                        val event = client.pollEvent(500)
                        when (event?.optString("type")) {
                            "realtime-wake" -> owner.execute {
                                if (!closed.get()) runCatching { client.command("drainRealtime") }
                                    .onFailure { if (!closed.get()) changed() }
                            }
                            "change", "scopes-changed" -> changed()
                            "sync-intent" -> event.optJSONObject("intent")?.let { intent ->
                                when (intent.optString("kind")) {
                                    "interactive" -> syncRequested(0)
                                    "background" -> syncRequested(intent.getLong("delayMs").coerceAtLeast(0))
                                }
                            }
                        }
                    } catch (_: Exception) {
                        // A rejected/revoked socket must not kill the pump; later reconnects
                        // still need it. No auth material or row data is logged.
                        if (!closed.get()) changed()
                    }
                }
            }, "syncular-events").apply { start() }
        } catch (error: Throwable) {
            client.close()
            throw error
        }
    }

    fun command(method: String, params: JSONObject = JSONObject()) = client.command(method, params)

    fun sync(realtime: Boolean): Boolean {
        var result = command("sync")
        if (expiredSocket(result)) {
            disconnect()
            result = command("sync")
        }
        if (!result.optBoolean("ok")) return false
        if (realtime) command("connectRealtime")
        return true
    }

    private fun expiredSocket(result: JSONObject): Boolean =
        result.optString("errorCode") == "sync.auth_required" &&
            result.optJSONObject("details")?.optString("causeKind") != "header_source" &&
            command("diagnosticsSnapshot").optJSONObject("host")?.optString("realtime") == "connected"

    /**
     * The owner serializes compound local tasks with prepare/apply. Only exchange runs on
     * the per-replica I/O executor. Keep both executors alive until completion or close().
     */
    fun syncAsync(network: Executor, realtime: () -> Boolean,
                  captured: () -> Unit = {}): CompletableFuture<JSONObject> {
        fun round(retryAuthentication: Boolean): CompletableFuture<JSONObject> =
            on(owner) { command("prepareSyncRound").also { if (it.has("round")) captured() } }.thenCompose { prepared ->
                prepared.optJSONObject("outcome")?.let { CompletableFuture.completedFuture(it) }
                    ?: exchange(owner, network, Phase.ROUND, prepared).thenApply { applied ->
                        applied.getJSONObject("outcome")
                            .put("hostTransport", if (prepared.getBoolean("realtime")) "websocket" else "http")
                            .put("hostExchangeMillis", applied.getLong("exchangeMillis"))
                    }
            }.thenComposeAsync({ result ->
                if (retryAuthentication && expiredSocket(result)) {
                    disconnect()
                    round(retryAuthentication = false)
                } else if (result.optBoolean("ok") && realtime()) {
                    if (connecting?.isDone != false) {
                        connecting = on(owner) {
                            if (realtime()) command("prepareRealtimeConnect")
                            else JSONObject().put("connected", false)
                        }.thenCompose { prepared ->
                            if (!prepared.has("connect")) CompletableFuture.completedFuture(prepared)
                            else exchange(owner, connections, Phase.CONNECT, prepared, realtime)
                        }
                    }
                    CompletableFuture.completedFuture(result)
                } else CompletableFuture.completedFuture(result)
            }, owner)
        return round(retryAuthentication = true)
    }

    private enum class Phase(val command: String, val token: String) {
        ROUND("SyncRound", "round"), CONNECT("RealtimeConnect", "connect")
    }

    private fun exchange(owner: Executor, network: Executor, phase: Phase,
                         prepared: JSONObject, applyAllowed: () -> Boolean = { true }): CompletableFuture<JSONObject> {
        val token = JSONObject().put(phase.token, prepared.getString(phase.token))
        val result = CompletableFuture<JSONObject>()
        var elapsed = 0L
        fun finish(value: JSONObject?, error: Throwable?) {
            // A failed executor/command must not leave a prepared token suppressing later rounds.
            on(owner) { command("cancel${phase.command}", token) }.whenComplete { _, cleanupError ->
                val failure = error ?: cleanupError
                if (failure != null) result.completeExceptionally(failure)
                else result.complete(requireNotNull(value).put("exchangeMillis", elapsed))
            }
        }
        fun step() {
            on(network) {
                val started = System.nanoTime()
                try { command("exchange${phase.command}", token) }
                finally { elapsed += TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) }
            }.thenCompose { on(owner) {
                if (applyAllowed()) command("apply${phase.command}", token)
                else {
                    command("cancel${phase.command}", token)
                    JSONObject().put("connected", false)
                }
            } }
                .whenComplete { applied, error ->
                    if (error == null && applied.has(phase.token)) step()
                    else finish(applied, error)
                }
        }
        step()
        return result
    }

    private fun <T> on(executor: Executor, work: () -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        try {
            executor.execute {
                try { result.complete(work()) }
                catch (error: Throwable) { result.completeExceptionally(error) }
            }
        } catch (error: Exception) { result.completeExceptionally(error) }
        return result
    }

    fun disconnect() { command("disconnectRealtime") }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try { client.close() } finally { connections.shutdown() }
            if (Thread.currentThread() !== events) events.join()
        }
    }
}
