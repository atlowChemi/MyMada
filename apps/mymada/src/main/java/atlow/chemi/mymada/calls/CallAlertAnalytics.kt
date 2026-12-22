package atlow.chemi.mymada.calls

import android.content.Context
import android.content.Intent
import android.os.Bundle
import atlow.chemi.mymada.integrations.SdkAnalytics

internal enum class DecisionResult { REQUESTED, SUPPRESSED, RECOVERY_REJECTED, NO_SURFACE, UNAVAILABLE }
internal enum class NoticeResult { DISABLED, PERMISSION_BLOCKED, CHANNEL_BLOCKED, REQUESTED }
internal enum class WindowResult { NONE, POPUP_REQUESTED, POPUP_FAILED, OVERLAY_REQUESTED, OVERLAY_BLOCKED, OVERLAY_FAILED }
internal enum class AlertSurface { POPUP, OVERLAY, NOTIFICATION }
internal enum class PresentationResult { SHOWN, ATTACHED, BLOCKED, FAILED }
internal enum class PlaybackResult { OFF, STARTED, FALLBACK, FAILED }
internal enum class AlertAction { EXPAND, CLOSE, DETAILS, SOURCE_UNAVAILABLE, DICTATION, TIMEOUT }

internal typealias AlertSink = (String, Map<String, String>) -> Unit

/** One alert on one surface. A null path (Home test calls, older intents) records nothing. */
internal class CallAlertReport(private val surface: AlertSurface, private val path: String?,
    sent: Collection<String> = emptyList(), private val sink: AlertSink) {
    private val recorded = sent.toMutableSet()
    val sent get() = ArrayList(recorded)

    fun presented(result: PresentationResult) = once("presented", "call_alert_presentation", "result", result)
    /** Asynchronous failure can follow a start, so each distinct result counts once. */
    fun playback(result: PlaybackResult) = once("playback:$result", "call_alert_playback", "result", result)
    /** Expanding the overlay is not yet a response; keep it apart from the action that ends the alert. */
    fun action(action: AlertAction) =
        once(if (action == AlertAction.EXPAND) "expand" else "response", "call_alert_action", "action", action)

    private fun once(key: String, event: String, field: String, value: Enum<*>) {
        if (path == null || !recorded.add(key)) return
        sink(event, mapOf("delivery_path" to path, "alert_surface" to surface.name.lowercase(),
            field to value.name.lowercase()))
    }
}

internal object CallAlertAnalytics {
    const val PATH = "callAlertPath"
    private const val LIVE = "live"
    private const val RECOVERED = "recovered"

    fun sink(context: Context): AlertSink = { name, values ->
        SdkAnalytics.event(context, name, Bundle().apply { values.forEach { (key, value) -> putString(key, value) } })
    }

    /** Only listener deliveries carry recovery metadata; Home test calls do not. */
    fun deliveryPath(event: Intent): String? = when {
        !event.hasExtra(CallRecovery.RECOVERED) -> null
        event.getBooleanExtra(CallRecovery.RECOVERED, false) -> RECOVERED
        else -> LIVE
    }

    /** The popup alias is exported, so accept known values only. */
    fun surfacePath(intent: Intent): String? = intent.getStringExtra(PATH)?.takeIf { it == LIVE || it == RECOVERED }

    fun decision(path: String?, result: DecisionResult, notice: NoticeResult? = null, window: WindowResult? = null,
        sink: AlertSink) {
        if (path == null) return
        sink("call_alert_decision", buildMap {
            put("delivery_path", path)
            put("result", result.name.lowercase())
            if (notice != null) put("notification_result", notice.name.lowercase())
            if (window != null) put("window_result", window.name.lowercase())
        })
    }

    fun surfaces(notice: NoticeResult, window: WindowResult) = when {
        notice == NoticeResult.REQUESTED || window == WindowResult.POPUP_REQUESTED ||
            window == WindowResult.OVERLAY_REQUESTED -> DecisionResult.REQUESTED
        notice == NoticeResult.DISABLED && window == WindowResult.NONE -> DecisionResult.NO_SURFACE
        else -> DecisionResult.UNAVAILABLE
    }
}
