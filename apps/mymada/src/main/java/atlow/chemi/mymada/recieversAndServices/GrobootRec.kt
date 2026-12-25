package atlow.chemi.mymada.recieversAndServices

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.IntentCompat
import atlow.chemi.mymada.MokedPage
import atlow.chemi.mymada.R
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.calls.CallDiagnostics
import atlow.chemi.mymada.calls.CallAlertAnalytics
import atlow.chemi.mymada.calls.CallAlerts
import atlow.chemi.mymada.calls.CallEvent
import atlow.chemi.mymada.calls.CallRecovery
import atlow.chemi.mymada.calls.DecisionResult
import atlow.chemi.mymada.calls.NoticeResult
import atlow.chemi.mymada.calls.WindowResult
import atlow.chemi.mymada.calls.alertSoundUri
import atlow.chemi.mymada.permissions.NotificationPermission
import atlow.chemi.mymada.permissions.NotificationChannels
import atlow.chemi.mymada.helpers.LocalHelper
import java.util.Calendar

/** Installed receiver identity. Every callback carries its own payload and source action. */
class GrobootRec : BroadcastReceiver() {
    private var notificationId = 0

    @SuppressLint("MissingPermission") // Current OS grant is checked immediately before notify.
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val trace = if (BuildConfig.DEBUG) intent.getLongExtra(CallDiagnostics.EXTRA, 0).takeIf { it != 0L } ?: CallDiagnostics.next() else 0L
        if (BuildConfig.DEBUG) CallDiagnostics.record(trace, "receive", "correlated=${intent.hasExtra(CallDiagnostics.EXTRA)}")
        val path = CallAlertAnalytics.deliveryPath(intent)
        val sink = CallAlertAnalytics.sink(context)
        if (!CallRecovery.allow(context, intent)) {
            if (BuildConfig.DEBUG) CallDiagnostics.record(trace, "guard", "decision=receiver_recovery_rejected")
            CallRecovery.handled(context, intent)
            CallAlertAnalytics.decision(path, DecisionResult.RECOVERY_REJECTED, sink = sink)
            return
        }
        val preferences = context.getSharedPreferences("Settings", 0)
        val strings = LocalHelper.onAttach(context)
        val event = CallEvent(intent.getIntExtra("callT", 1), intent.getCharSequenceExtra("text")?.toString() ?: "",
            IntentCompat.getParcelableExtra(intent, "sourceIntent", PendingIntent::class.java))
        val audio = context.getSystemService(AudioManager::class.java)
        val decision = CallAlerts.decide(preferences.all, event.type, Calendar.getInstance().get(Calendar.HOUR_OF_DAY), audio?.ringerMode ?: -1, false)
        if (BuildConfig.DEBUG) CallDiagnostics.record(trace, "classify", "type=${event.type} bodyLen=${event.text.length} enabled=${decision.enabled} sourcePI=${event.source != null} popup=${preferences.getBoolean("win", true)} notification=${preferences.getBoolean("not", true)} replace=${preferences.getBoolean("ride", false)}")
        if (!decision.enabled) {
            CallRecovery.handled(context, intent)
            CallAlertAnalytics.decision(path, DecisionResult.SUPPRESSED, sink = sink)
            return
        }
        val popup = preferences.getBoolean("win", true)
        val loop = preferences.getBoolean("loop", false)
        var notice = NoticeResult.DISABLED
        var window = WindowResult.NONE
        if (preferences.getBoolean("not", true)) {
            val manager = context.getSystemService(NotificationManager::class.java)
            NotificationChannels.calls(context)
            val dictation = PendingIntentCompat.getActivity(context, System.currentTimeMillis().toInt(),
                Intent(context, MokedPage::class.java).putExtra("msg", true)
                    .addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_NEW_TASK), 0, false)
            val redacted = intent.getBooleanExtra("redacted", false)
            val message = redacted || event.type == 4 || event.type == 6
            val notification = NotificationCompat.Builder(context, "notWithWin")
                .setContentTitle(strings.getString(if (message) R.string.call_notification_message else R.string.call_notification_event))
                .setContentText(if (redacted) event.text else context.getString(R.string.call_open_alert))
                .setSmallIcon(R.drawable.ic_siren)
                .setLargeIcon(BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher))
                .setVibrate(LongArray(9)).setSound(null).setContentIntent(dictation).setAutoCancel(true)
                .addAction(R.drawable.ic_edit, strings.getString(R.string.call_dictate), dictation)
                .setTicker(strings.getString(if (message) R.string.call_ticker_message else R.string.call_ticker_event))
                .setStyle(NotificationCompat.BigTextStyle().bigText(event.text)).setGroup("Calls")
            event.source?.let { notification.addAction(R.drawable.ic_info, strings.getString(R.string.call_details), it) }
            if (NotificationPermission.granted(context)) {
                if (preferences.getBoolean("ride", false)) {
                    // Replace calls only: metronome and background-control notifications are unrelated.
                    manager.activeNotifications.filter { it.notification.group == "Calls" }.forEach {
                        manager.cancel(it.tag, it.id)
                        if (BuildConfig.DEBUG) CallDiagnostics.record(trace, "cancel", "ourId=${it.id} reason=replacement")
                    }
                } else {
                    nextNotificationId = maxOf(nextNotificationId, manager.activeNotifications
                        .filter { it.notification.group == "Calls" }.maxOfOrNull { it.id } ?: 0) + 1
                    notificationId = nextNotificationId
                }
                notification.setContentIntent(PendingIntentCompat.getActivity(context, notificationId,
                    event.popupIntent(context, notificationId, loop).putExtra("openSource", true)
                        .putExtra(CallAlertAnalytics.PATH, path).apply {
                        if (BuildConfig.DEBUG) putExtra(CallDiagnostics.EXTRA, trace)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT, false))
                manager.notify(notificationId, notification.build())
                notice = if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel("notWithWin")?.importance ==
                    NotificationManager.IMPORTANCE_NONE) NoticeResult.CHANNEL_BLOCKED else NoticeResult.REQUESTED
                if (BuildConfig.DEBUG) CallDiagnostics.record(trace, "notify", "ourId=$notificationId channelImportance=${if (Build.VERSION.SDK_INT >= 26) manager.getNotificationChannel("notWithWin")?.importance else -1} sourcePI=${event.source != null}")
            } else {
                notice = NoticeResult.PERMISSION_BLOCKED
                if (BuildConfig.DEBUG) CallDiagnostics.record(trace, "notify_skipped", "reason=permission")
            }
            if (!popup && !Settings.canDrawOverlays(context)) window = WindowResult.OVERLAY_BLOCKED
            else if (!popup) {
                window = WindowResult.OVERLAY_FAILED
                val overlay = Intent(context, FloatingWidgetService::class.java)
                    .putExtra("vib", decision.overlayVibrate).putExtra("sou", decision.sound).putExtra("loop", loop)
                    .putExtra("uri", decision.alertSoundUri(context.packageName))
                    .putExtra("timeK", preferences.getString("timeK", "6")).putExtra("ShabbatM", preferences.getBoolean("killS", false))
                    .putExtra(CallAlertAnalytics.PATH, path)
                try { if (context.startService(overlay) != null) window = WindowResult.OVERLAY_REQUESTED }
                catch (error: IllegalStateException) { Log.w("GrobootRec", "Cannot start call overlay", error) }
                catch (error: SecurityException) { Log.w("GrobootRec", "Cannot start call overlay", error) }
            }
        }
        if (popup) {
            if (BuildConfig.DEBUG) CallDiagnostics.record(trace, "popup_request", "ourId=$notificationId automatic=true")
            try {
                context.startActivity(event.popupIntent(context, notificationId, loop)
                    .putExtra(CallAlertAnalytics.PATH, path).apply {
                        if (BuildConfig.DEBUG) putExtra(CallDiagnostics.EXTRA, trace)
                    })
                // Android can block a background launch silently; only smsRes knows it was shown.
                window = WindowResult.POPUP_REQUESTED
            } catch (error: RuntimeException) {
                CallAlertAnalytics.decision(path, CallAlertAnalytics.surfaces(notice, WindowResult.POPUP_FAILED),
                    notice, WindowResult.POPUP_FAILED, sink)
                throw error
            }
        }
        CallRecovery.handled(context, intent, dispatched = true)
        CallAlertAnalytics.decision(path, CallAlertAnalytics.surfaces(notice, window), notice, window, sink)
    }

    companion object { private var nextNotificationId = 5000 }
}
