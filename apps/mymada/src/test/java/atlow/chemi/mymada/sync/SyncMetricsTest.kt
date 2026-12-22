package atlow.chemi.mymada.sync

import atlow.chemi.mymada.integrations.SafeDiagnostics
import dev.mymada.syncular.SyncRefresh
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

class SyncMetricsTest {
    private var foreground = true
    private var online = true
    private val events = mutableListOf<Pair<String, Map<String, String>>>()
    private val starts = mutableListOf<String>()
    private val stops = mutableListOf<Map<String, String>>()
    private fun metrics() = SyncMetrics({ foreground }, { online }, { name, labels -> events += name to labels }) {
        starts.add(it)
        return@SyncMetrics { labels -> stops += labels }
    }

    @Test fun capturedWaitersShareOneTraceAndDirtyRequestsGetOneMore() {
        val metrics = metrics()
        val first = CompletableFuture<String?>()
        val second = CompletableFuture<String?>()
        val refresh = SyncRefresh({ it.run() }) {
            metrics.round("chat") { if (starts.size == 1) first else second }
        }
        val pending = refresh.request()
        repeat(5) { assertSame(pending, refresh.request()) }
        refresh.captured()
        repeat(3) { assertSame(pending, refresh.request()) }
        first.complete("transport.timeout")
        assertFalse(pending.isDone)
        foreground = false
        second.complete(null)
        assertFalse(pending.join())
        assertEquals(listOf("sync_round", "sync_round"), starts)
        val failed = mapOf("replica" to "chat", "delivery_path" to "foreground", "failure_category" to "timeout")
        val ok = mapOf("replica" to "chat", "delivery_path" to "background")
        assertEquals(listOf(failed + ("result" to "failure"), ok + ("result" to "success")), stops)
        assertEquals(listOf("sync_health" to (failed + ("result" to "degraded")),
            "sync_health" to (ok + ("result" to "recovered"))), events)
    }

    @Test fun durableEdgesSurviveScreenClosureAndFreshObserverWithoutInventingAcceptance() {
        online = false
        val metrics = metrics()
        metrics.backlog("access", wasPending = false, pending = true, rejected = false)
        foreground = false
        val restarted = metrics()
        repeat(5) { restarted.backlog("access", wasPending = true, pending = true, rejected = false) }
        restarted.backlog("access", wasPending = true, pending = false, rejected = true)
        restarted.backlog("access", wasPending = false, pending = false, rejected = false)
        restarted.backlog("private", wasPending = true, pending = false, rejected = true)
        val labels = mapOf("replica" to "access", "delivery_path" to "background")
        assertEquals(listOf(
            "sync_backlog" to mapOf("replica" to "access", "delivery_path" to "foreground", "result" to "queued"),
            "sync_backlog" to (labels + ("result" to "rejected")),
            "sync_backlog" to (labels + ("result" to "drained"))), events)
        assertTrue(starts.isEmpty())
    }

    @Test fun expectedFailuresAndPollsStayQuietAndLocalFaultsAreSanitized() {
        val metrics = metrics()
        val reports = mutableListOf<Throwable>()
        val previous = SafeDiagnostics.shared
        SafeDiagnostics.shared = SafeDiagnostics { reports += it }
        try {
            fun run(code: String?) = metrics.round("dictionary") { CompletableFuture.completedFuture(code) }.join()
            online = false
            assertFalse(run("transport.failed"))
            online = true
            assertFalse(run("client.round_cancelled"))
            repeat(4) { assertTrue(run(null)) }
            assertTrue(events.isEmpty())
            repeat(4) { assertFalse(run("private")) }
            assertThrows(ExecutionException::class.java) {
                metrics.round("dictionary") { throw ExecutionException(Exception("private")) }
            }
            assertTrue(reports.isEmpty())
            repeat(2) {
                assertFalse(metrics.round("dictionary") {
                    CompletableFuture<String?>().apply { completeExceptionally(IllegalStateException("private")) }
                }.join())
            }
            repeat(3) { assertTrue(run(null)) }
            assertEquals("sync_replica:invalid_state", reports.single().message)
            assertNull(reports.single().cause)
            val labels = mapOf("replica" to "dictionary", "delivery_path" to "foreground")
            assertEquals(listOf("sync_health" to (labels + mapOf("result" to "degraded", "failure_category" to "exchange")),
                "sync_health" to (labels + ("result" to "recovered"))), events)
            assertEquals(16, starts.size)
            assertEquals(starts.size, stops.size)
            assertEquals(listOf("offline", "cancelled"), stops.take(2).map { it["result"] })
            assertFalse(stops.toString().contains("private"))
        } finally { SafeDiagnostics.shared = previous }
    }

    @Test fun throwingSinksCannotChangeRoundResultsOrPreventCleanup() {
        var attempts = 0
        var stops = 0
        val metrics = SyncMetrics({ false }, { true }, { _, _ -> attempts++; error("event") }) {
            if (attempts == 0) error("start")
            return@SyncMetrics { stops++; error("stop") }
        }
        assertFalse(metrics.round("chat") { CompletableFuture.completedFuture("sync.auth_required") }.join())
        assertTrue(metrics.round("chat") { CompletableFuture.completedFuture(null) }.join())
        metrics.backlog("chat", wasPending = true, pending = false, rejected = true)
        assertEquals(4, attempts)
        assertEquals(1, stops)
    }

    @Test fun localCancellationIsQuietAndThrowingDiagnosticsPreserveTheFault() {
        var reports = 0
        val previous = SafeDiagnostics.shared
        SafeDiagnostics.shared = SafeDiagnostics { reports++; error("sink") }
        try {
            assertThrows(CancellationException::class.java) { SyncMetrics.local { throw CancellationException() } }
            assertEquals(0, reports)
            val failure = IllegalStateException("private")
            assertSame(failure, assertThrows(IllegalStateException::class.java) {
                SyncMetrics.local { throw failure }
            })
            assertEquals(1, reports)
        } finally { SafeDiagnostics.shared = previous }
    }
}
