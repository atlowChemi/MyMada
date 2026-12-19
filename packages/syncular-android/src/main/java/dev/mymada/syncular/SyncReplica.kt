package dev.mymada.syncular

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One persisted replica. Feature code owns its schema, subscriptions and row decoding;
 * this owner handles native lifetime and realtime event draining. All methods block.
 */
class SyncReplica(
    path: File,
    schema: JSONObject,
    clientId: String,
    transport: JSONObject,
    headers: (JSONObject) -> JSONObject?,
    private val changed: () -> Unit,
    private val syncRequested: (delayMillis: Long) -> Unit = {},
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val client = SyncularClient(transport, headers)
    private val events: Thread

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
                            "realtime-wake" -> client.command("drainRealtime")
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
        val result = command("sync")
        if (!result.optBoolean("ok")) return false
        if (realtime) command("connectRealtime")
        return true
    }

    fun disconnect() { command("disconnectRealtime") }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            client.close()
            if (Thread.currentThread() !== events) events.join()
        }
    }
}
