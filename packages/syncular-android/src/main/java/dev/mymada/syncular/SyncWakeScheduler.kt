package dev.mymada.syncular

import java.io.Closeable
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Coalesce native wake intents, preserving an earlier deadline and wakes received during a round. */
class SyncWakeScheduler(private val executor: ScheduledExecutorService, private val work: () -> Unit) : Closeable {
    private var pending: ScheduledFuture<*>? = null
    private var closed = false
    private var generation = 0

    @Synchronized fun request(delayMillis: Long) {
        if (closed) return
        val delay = delayMillis.coerceAtLeast(0)
        pending?.let {
            if (!it.isDone && it.getDelay(TimeUnit.MILLISECONDS) <= delay) return
            it.cancel(false)
        }
        val request = ++generation
        pending = executor.schedule({
            synchronized(this) {
                if (closed || request != generation) return@schedule
                pending = null
            }
            work()
        }, delay, TimeUnit.MILLISECONDS)
    }

    @Synchronized override fun close() {
        closed = true
        pending?.cancel(false)
        pending = null
    }
}
