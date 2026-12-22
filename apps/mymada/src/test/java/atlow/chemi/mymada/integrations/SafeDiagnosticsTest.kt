package atlow.chemi.mymada.integrations

import org.junit.Assert.*
import org.junit.Test
import java.io.PrintWriter
import java.io.StringWriter

class SafeDiagnosticsTest {
    private val secret = "PRIVATE_ADDRESS_PHONE_URI_TOKEN"
    private val reports = mutableListOf<Throwable>()
    private fun recording(perOperation: Int = 1, total: Int = 4) =
        SafeDiagnostics(perOperation, total) { reports += it }
    private fun rendered(error: Throwable) = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()

    @Test fun nestedFailuresKeepOnlyFixedLabelsAndOriginFrames() {
        val origin = IllegalStateException(secret)
        val wrapped = object : RuntimeException(secret, origin) {
            override val message get() = secret
            override fun getLocalizedMessage() = secret
            override fun toString() = secret
        }
        val source = IllegalArgumentException(secret, wrapped).apply { addSuppressed(Exception(secret)) }

        recording().failure(DiagnosticOperation.CALL_RECOVERY_READ, FailureCategory.INVALID_STATE, source)

        val report = reports.single()
        assertSame(SanitizedFailure::class.java, report.javaClass)
        assertEquals("call_recovery_read:invalid_state", report.message)
        assertNull(report.cause)
        report.addSuppressed(Exception(secret))
        assertEquals(0, report.suppressed.size)
        assertArrayEquals(origin.stackTrace.take(32).toTypedArray(), report.stackTrace)
        assertEquals(javaClass.name, report.stackTrace.first().className)
        val text = rendered(report)
        for (leak in listOf(secret, "IllegalStateException", "IllegalArgumentException", wrapped.javaClass.name)) {
            assertFalse(leak, text.contains(leak))
        }
    }

    @Test fun everyLabelIsFixedAndFramesAreBounded() {
        fun deep(remaining: Int): Throwable = if (remaining == 0) IllegalStateException(secret) else deep(remaining - 1)
        val diagnostics = recording(perOperation = Int.MAX_VALUE, total = Int.MAX_VALUE)
        for (operation in DiagnosticOperation.entries) for (category in FailureCategory.entries) {
            diagnostics.failure(operation, category, deep(64))
        }
        assertEquals(DiagnosticOperation.entries.size * FailureCategory.entries.size, reports.map { it.message }.toSet().size)
        for (report in reports) {
            assertTrue(report.message, report.message!!.matches(Regex("[a-z_]{1,40}:[a-z_]{1,40}")))
            assertEquals(32, report.stackTrace.size)
        }
    }

    @Test fun faultWithoutThrowableLocatesItsCaller() {
        recording().failure(DiagnosticOperation.CALL_RECOVERY_WRITE, FailureCategory.STORAGE)
        val top = reports.single().stackTrace.first()
        assertEquals(javaClass.name, top.className)
        assertEquals("faultWithoutThrowableLocatesItsCaller", top.methodName)
        assertEquals("call_recovery_write:storage", reports.single().message)
    }

    @Test fun repeatsAreDeduplicatedPerOperationAndTotalVolumeIsCapped() {
        val defaults = recording()
        repeat(3) { defaults.failure(DiagnosticOperation.CALL_RECOVERY_READ, FailureCategory.INVALID_STATE) }
        repeat(3) { defaults.failure(DiagnosticOperation.CALL_RECOVERY_WRITE, FailureCategory.STORAGE) }
        assertEquals(listOf("call_recovery_read:invalid_state", "call_recovery_write:storage"), reports.map { it.message })

        reports.clear()
        val repeated = recording(perOperation = Int.MAX_VALUE)
        repeat(10) { repeated.failure(DiagnosticOperation.CALL_RECOVERY_READ, FailureCategory.INVALID_STATE) }
        repeated.failure(DiagnosticOperation.CALL_RECOVERY_WRITE, FailureCategory.STORAGE)
        assertEquals(List(4) { "call_recovery_read:invalid_state" }, reports.map { it.message })
    }

    @Test fun unavailableSinkAndHostileSourceNeverReachTheCallerOrRetry() {
        var attempts = 0
        val unavailable = SafeDiagnostics { attempts++; error(secret) }
        repeat(3) { unavailable.failure(DiagnosticOperation.CALL_RECOVERY_WRITE, FailureCategory.STORAGE) }
        assertEquals(1, attempts)

        val hostile = object : RuntimeException() {
            override val cause: Throwable get() = error(secret)
        }
        recording().failure(DiagnosticOperation.CALL_RECOVERY_READ, FailureCategory.INVALID_STATE, hostile)
        assertEquals(emptyList<Throwable>(), reports)
    }
}
