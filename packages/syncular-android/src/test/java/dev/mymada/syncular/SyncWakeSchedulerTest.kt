package dev.mymada.syncular

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SyncWakeSchedulerTest {
    @Test fun wakesCoalesceButANewWakeDuringWorkGetsAnotherRoundAndCloseCancelsRetries() {
        val executor = Executors.newSingleThreadScheduledExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val second = CountDownLatch(1)
        val calls = AtomicInteger()
        val wake = SyncWakeScheduler(executor) {
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            } else second.countDown()
        }
        try {
            wake.request(60000)
            wake.request(0)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            wake.request(0)
            wake.request(60000)
            release.countDown()
            assertTrue(second.await(5, TimeUnit.SECONDS))
            wake.request(60000)
            wake.close()
            wake.request(0)
            executor.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(2, calls.get())
        } finally {
            release.countDown()
            wake.close()
            executor.shutdownNow()
        }
    }
}
