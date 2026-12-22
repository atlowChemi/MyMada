package atlow.chemi.mymada.integrations

import com.google.firebase.crashlytics.FirebaseCrashlytics

internal enum class DiagnosticOperation { CALL_RECOVERY_READ, CALL_RECOVERY_WRITE, SYNC_REPLICA }
internal enum class FailureCategory { INVALID_STATE, STORAGE }

/** Fixed labels and code locations only: no source message, cause, suppressed error or class name. */
internal class SanitizedFailure(label: String, frames: Array<StackTraceElement>) :
    Exception(label, null, false, true) {
    init { stackTrace = frames }
}

/**
 * Nonfatal reports for unexpected local faults. Expected offline, permission, cancellation
 * and retry outcomes belong in Analytics results, which Crashlytics already keeps as breadcrumbs.
 */
internal class SafeDiagnostics(
    private val perOperation: Int = 1,
    // Crashlytics retains only the latest eight nonfatals of a session.
    private val total: Int = 4,
    private val record: (Throwable) -> Unit,
) {
    private val reported = IntArray(DiagnosticOperation.entries.size)

    fun failure(operation: DiagnosticOperation, category: FailureCategory, source: Throwable? = null) {
        try {
            synchronized(this) {
                if (reported[operation.ordinal] >= perOperation || reported.sum() >= total) return
                reported[operation.ordinal]++
            }
            // Frames identify where the fault was raised; a fault without one identifies its caller.
            val frames = source?.let(::origin)
                ?: Throwable().stackTrace.dropWhile { it.className == SafeDiagnostics::class.java.name }
            record(SanitizedFailure("${operation.name.lowercase()}:${category.name.lowercase()}",
                frames.take(MAX_FRAMES).toTypedArray()))
        } catch (_: RuntimeException) {
            // Reporting must not interrupt the operation that failed.
        }
    }

    private fun origin(source: Throwable): List<StackTraceElement> {
        var deepest = source
        // ponytail: bounded walk instead of cycle detection; a longer chain reports its eighth cause.
        repeat(8) { deepest = deepest.cause ?: return@repeat }
        return deepest.stackTrace.toList()
    }

    companion object {
        private const val MAX_FRAMES = 32
        @Volatile internal var shared = SafeDiagnostics { FirebaseCrashlytics.getInstance().recordException(it) }
    }
}
