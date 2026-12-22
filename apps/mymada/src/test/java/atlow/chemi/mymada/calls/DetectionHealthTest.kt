package atlow.chemi.mymada.calls

import org.junit.Assert.*
import org.junit.Test

class DetectionHealthTest {
    @Test fun grantsAreNotBindingAndOnlySelectedCallbacksChangeReadiness() {
        val health = DetectionHealth()
        fun refresh() = health.transition(enabled = true, notifications = true, selected = "native")
        assertNull(health.transition(enabled = false, notifications = true, selected = "native"))
        assertEquals("configured", refresh())
        health.binding("legacy", Binding.CONNECTED)
        assertNull(refresh())
        health.binding("native", Binding.CONNECTED)
        assertEquals("connected", refresh())
        assertNull(refresh())
        health.binding("legacy", Binding.DISCONNECTED)
        assertNull(refresh())
        health.binding("native", Binding.RECONCILIATION_FAILED)
        assertEquals("reconciliation_failed", refresh())
        assertNull(refresh())
        health.binding("native", Binding.DISCONNECTED)
        assertEquals("disconnected", refresh())
        assertNull(refresh())
        health.binding("native", Binding.CONNECTED)
        assertEquals("connected", refresh())
    }

    @Test fun permissionLossDoesNotForgetBindingAndOffResetsTheEpisode() {
        val health = DetectionHealth()
        health.binding("legacy", Binding.CONNECTED)
        fun refresh() = health.transition(enabled = true, notifications = true, selected = "legacy")
        assertEquals("connected", refresh())
        assertEquals("notifications_blocked", health.transition(enabled = true, notifications = false, selected = "legacy"))
        assertNull(health.transition(enabled = true, notifications = false, selected = "legacy"))
        assertEquals("connected", refresh())
        assertEquals("listener_missing", health.transition(enabled = true, notifications = true, selected = null))
        assertEquals("connected", refresh())
        assertNull(health.transition(enabled = false, notifications = true, selected = "legacy"))
        assertEquals("connected", refresh())
        health.stopped(StopReason.LISTENER_REVOKED)
        assertEquals("configured", refresh())
    }
}
