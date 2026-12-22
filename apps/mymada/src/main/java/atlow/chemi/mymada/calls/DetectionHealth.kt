package atlow.chemi.mymada.calls

internal enum class StopReason { USER, NOTIFICATION_ACTION, LISTENER_REVOKED }
internal enum class Binding { CONNECTED, DISCONNECTED, RECONCILIATION_FAILED }

/** Main-thread, process-local. Android can keep both installed listeners bound even while opted out. */
internal class DetectionHealth {
    private val bindings = mutableMapOf<String, Binding>()
    private var last: String? = null

    fun binding(component: String, state: Binding) {
        bindings[component] = state
    }

    fun stopped(reason: StopReason?) {
        last = null
        if (reason == StopReason.LISTENER_REVOKED) bindings.clear()
    }

    fun transition(enabled: Boolean, notifications: Boolean, selected: String?): String? {
        val result = when {
            !enabled -> null
            !notifications -> "notifications_blocked"
            selected == null -> "listener_missing"
            else -> bindings[selected]?.name?.lowercase() ?: "configured"
        }
        if (result == last) return null
        last = result
        return result
    }
}
