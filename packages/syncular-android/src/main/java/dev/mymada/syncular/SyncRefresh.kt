package dev.mymada.syncular

import java.io.Closeable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor

/** One asynchronous round at a time; a request during I/O must get a later round. */
class SyncRefresh(private val owner: Executor, private val work: () -> CompletionStage<Boolean>) : Closeable {
    private var pending: CompletableFuture<Boolean>? = null
    private var again = false
    private var closed = false

    @Synchronized fun active(): CompletableFuture<Boolean>? = pending
    @Synchronized fun captured() { again = false }

    @Synchronized fun request(): CompletableFuture<Boolean> {
        if (closed) return CompletableFuture.completedFuture(false)
        pending?.let { again = true; return it }
        return CompletableFuture<Boolean>().also {
            pending = it
            run(it, success = true)
        }
    }

    private fun run(result: CompletableFuture<Boolean>, success: Boolean) {
        try {
            owner.execute {
                synchronized(this) { if (closed || pending !== result) return@execute }
                try {
                    work().whenComplete { ok, error -> finish(result, success && error == null && ok == true) }
                } catch (_: Throwable) { finish(result, success = false) }
            }
        } catch (_: Exception) { finish(result, success = false, retry = false) }
    }

    private fun finish(result: CompletableFuture<Boolean>, success: Boolean, retry: Boolean = true) {
        val repeat = synchronized(this) {
            if (closed || pending !== result) return
            (again && retry).also {
                again = false
                if (!it) pending = null
            }
        }
        if (repeat) run(result, success) else result.complete(success)
    }

    @Synchronized override fun close() {
        closed = true
        again = false
        pending?.complete(false)
        pending = null
    }
}
