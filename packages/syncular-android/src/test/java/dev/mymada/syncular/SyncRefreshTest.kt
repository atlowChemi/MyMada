package dev.mymada.syncular

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

class SyncRefreshTest {
    @Test fun requestsDuringIoRunAgainAndShareCompletionWithoutOverlappingRounds() {
        val rounds = mutableListOf<CompletableFuture<Boolean>>()
        val refresh = SyncRefresh(Executor { it.run() }) {
            CompletableFuture<Boolean>().also { rounds += it }
        }
        val first = refresh.request()
        repeat(10) { assertSame(first, refresh.request()) }
        assertEquals(1, rounds.size)
        assertFalse(first.isDone)
        rounds[0].complete(true)
        assertEquals(2, rounds.size)
        assertFalse(first.isDone)
        rounds[1].complete(true)
        assertTrue(first.get())
        assertNotSame(first, refresh.request())
        refresh.close()
        assertFalse(refresh.request().get())
        rounds[2].complete(true)
        assertEquals(3, rounds.size)
    }

    @Test fun failureIsNotHiddenByAFollowupAndExecutorRejectionDoesNotStrandTheCaller() {
        val round = CompletableFuture<Boolean>()
        var calls = 0
        val refresh = SyncRefresh(Executor { it.run() }) {
            if (++calls == 1) round else CompletableFuture.completedFuture(true)
        }
        val result = refresh.request()
        refresh.request()
        round.completeExceptionally(IllegalStateException("offline"))
        assertFalse(result.get())
        assertEquals(2, calls)
        val rejected = SyncRefresh(Executor { throw java.util.concurrent.RejectedExecutionException() }) {
            error("Must not execute")
        }
        assertFalse(rejected.request().get())
        refresh.close()
        rejected.close()
    }
}
