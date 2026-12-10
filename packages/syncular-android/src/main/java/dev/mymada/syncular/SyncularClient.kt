package dev.mymada.syncular

import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

class SyncularException(val error: JSONObject) : RuntimeException(error.toString()) {
    val code: String get() = error.getString("code")
}

/**
 * Blocking, version-pinned JSON binding. Call from a worker thread, and close when
 * its database owner stops. The header callback runs on a dedicated thread, must
 * return promptly, and must not call back into this client.
 *
 * The callback receives the upstream header question (including rejected headers
 * on a 401 retry), and returns fresh headers or null to refuse authentication.
 */
class SyncularClient(
    config: JSONObject = JSONObject(),
    private val headers: (JSONObject) -> JSONObject? = { null },
) : Closeable {
    private val lifetime = ReentrantReadWriteLock(true)
    private val commands = Any()
    private val shutdown = Any()
    private val closing = AtomicBoolean(false)
    private val handle = Native.open(config.toString().toByteArray(Charsets.UTF_8)).also {
        require(it != 0L) { "Invalid or unsupported Syncular configuration" }
    }
    private val headerThread = Thread({
        while (!closing.get()) {
            lifetime.read {
                if (!closing.get()) {
                    Native.pollHeaders(handle)?.let { bytes ->
                        val question = JSONObject(bytes.toString(Charsets.UTF_8))
                        val answer = try {
                            headers(question)?.also { values ->
                                require(values.keys().asSequence().all { values.get(it) is String }) {
                                    "Headers must have string values"
                                }
                            }?.toString() ?: "null"
                        } catch (_: Exception) {
                            // Refuse this request rather than strand it or reuse stale credentials.
                            """{"refused":{"cause":"auth.header_provider_failed"}}"""
                        }
                        Native.answerHeaders(handle, question.getLong("requestId"), answer.toByteArray(Charsets.UTF_8))
                    }
                }
            }
        }
    }, "syncular-headers")

    init {
        try {
            headerThread.start()
        } catch (failure: Throwable) {
            Native.close(handle)
            throw failure
        }
    }

    /** Commands are serialized; upstream structured errors are preserved. */
    fun command(method: String, params: JSONObject = JSONObject()): JSONObject {
        check(Thread.currentThread() !== headerThread) { "Header callback cannot call this client" }
        return synchronized(commands) {
            lifetime.read {
                check(!closing.get()) { "Syncular client is closed" }
                val request = JSONObject().put("method", method).put("params", params)
                val response = JSONObject(checkNotNull(Native.command(handle,
                    request.toString().toByteArray(Charsets.UTF_8))).toString(Charsets.UTF_8))
                response.optJSONObject("error")?.let {
                    throw SyncularException(it)
                }
                response.getJSONObject("result")
            }
        }
    }

    /** Poll regularly while realtime is connected; handle realtime-wake with drainRealtime. */
    fun pollEvent(timeoutMillis: Long = 500): JSONObject? {
        require(timeoutMillis >= 0) { "Use a bounded event wait" }
        check(Thread.currentThread() !== headerThread) { "Header callback cannot call this client" }
        return lifetime.read {
            check(!closing.get()) { "Syncular client is closed" }
            Native.pollEvent(handle, timeoutMillis)?.let { JSONObject(it.toString(Charsets.UTF_8)) }
        }
    }

    override fun close() {
        check(Thread.currentThread() !== headerThread) { "Header callback cannot close this client" }
        synchronized(shutdown) {
            if (closing.compareAndSet(false, true)) {
                // Wake polls and cancel pending auth before waiting for in-flight native calls.
                Native.beginClose(handle)
                lifetime.write { Native.close(handle) }
            }
        }
    }
}
