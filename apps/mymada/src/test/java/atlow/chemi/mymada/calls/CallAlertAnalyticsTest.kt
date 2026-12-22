package atlow.chemi.mymada.calls

import org.junit.Assert.*
import org.junit.Test

class CallAlertAnalyticsTest {
    private val events = mutableListOf<Pair<String, Map<String, String>>>()
    private val sink: AlertSink = { name, values -> events += name to values }
    private fun report(path: String? = "live", sent: Collection<String> = emptyList()) =
        CallAlertReport(AlertSurface.POPUP, path, sent, sink)
    private fun event(name: String, field: String, value: String) =
        "call_alert_$name" to mapOf("delivery_path" to "live", "alert_surface" to "popup", field to value)

    @Test fun rotationKeepsCountsAndANewAlertStartsFresh() {
        val first = report()
        first.playback(PlaybackResult.STARTED)
        first.presented(PresentationResult.SHOWN)
        val rotated = report(sent = first.sent)
        rotated.playback(PlaybackResult.STARTED)
        rotated.playback(PlaybackResult.FALLBACK)
        rotated.presented(PresentationResult.SHOWN)
        rotated.action(AlertAction.EXPAND)
        rotated.action(AlertAction.EXPAND)
        rotated.action(AlertAction.TIMEOUT)
        rotated.action(AlertAction.CLOSE)
        report().presented(PresentationResult.SHOWN)
        assertEquals(listOf(event("playback", "result", "started"), event("presentation", "result", "shown"),
            event("playback", "result", "fallback"), event("action", "action", "expand"),
            event("action", "action", "timeout"), event("presentation", "result", "shown")), events)
    }

    @Test fun unattributedAlertsRecordNothing() {
        report(path = null).apply {
            presented(PresentationResult.SHOWN); playback(PlaybackResult.OFF); action(AlertAction.CLOSE)
        }
        CallAlertAnalytics.decision(null, DecisionResult.SUPPRESSED, sink = sink)
        assertTrue(events.isEmpty())
    }

    @Test fun decisionsSummarizeSurfacesWithoutCallDetails() {
        fun result(notice: NoticeResult, window: WindowResult) = CallAlertAnalytics.surfaces(notice, window)
        assertEquals(DecisionResult.NO_SURFACE, result(NoticeResult.DISABLED, WindowResult.NONE))
        assertEquals(DecisionResult.UNAVAILABLE, result(NoticeResult.DISABLED, WindowResult.POPUP_FAILED))
        assertEquals(DecisionResult.UNAVAILABLE, result(NoticeResult.PERMISSION_BLOCKED, WindowResult.OVERLAY_BLOCKED))
        assertEquals(DecisionResult.UNAVAILABLE, result(NoticeResult.CHANNEL_BLOCKED, WindowResult.OVERLAY_FAILED))
        assertEquals(DecisionResult.REQUESTED, result(NoticeResult.REQUESTED, WindowResult.OVERLAY_BLOCKED))
        assertEquals(DecisionResult.REQUESTED, result(NoticeResult.PERMISSION_BLOCKED, WindowResult.POPUP_REQUESTED))
        CallAlertAnalytics.decision("recovered", DecisionResult.RECOVERY_REJECTED, sink = sink)
        CallAlertAnalytics.decision("live", DecisionResult.REQUESTED, NoticeResult.REQUESTED, WindowResult.NONE, sink)
        assertEquals(listOf(
            "call_alert_decision" to mapOf("delivery_path" to "recovered", "result" to "recovery_rejected"),
            "call_alert_decision" to mapOf("delivery_path" to "live", "result" to "requested",
                "notification_result" to "requested", "window_result" to "none")), events)
    }
}
