package atlow.chemi.mymada

import android.os.Build

import android.app.PendingIntent
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Vibrator
import android.util.Log
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.doOnPreDraw
import atlow.chemi.mymada.calls.AlertAction
import atlow.chemi.mymada.calls.AlertSurface
import atlow.chemi.mymada.calls.CallAlertAnalytics
import atlow.chemi.mymada.calls.CallAlertReport
import atlow.chemi.mymada.calls.CallAlerts
import atlow.chemi.mymada.calls.CallAlertPlayback
import atlow.chemi.mymada.calls.alertSoundUri
import atlow.chemi.mymada.calls.callAlertAudioAttributes
import atlow.chemi.mymada.calls.callAlertTimeoutMillis
import atlow.chemi.mymada.calls.callAlertVibrationPattern
import atlow.chemi.mymada.calls.CallEvent
import atlow.chemi.mymada.calls.CallText
import atlow.chemi.mymada.calls.CallPopupScreen
import atlow.chemi.mymada.calls.CallDiagnostics
import atlow.chemi.mymada.calls.PlaybackResult
import atlow.chemi.mymada.calls.PresentationResult
import atlow.chemi.mymada.helpers.LocalHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Keep the installed popup activity identity. Payload belongs to its Intent. */
class smsRes : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var playback: CallAlertPlayback? = null
    private var audio: AudioManager? = null
    private var vibrator: Vibrator? = null
    private var sourceAttempted = false
    private var report: CallAlertReport? = null
    private var replaced = false

    private fun newReport(saved: Bundle?) = CallAlertReport(
        if (intent.getBooleanExtra("openSource", false)) AlertSurface.NOTIFICATION else AlertSurface.POPUP,
        CallAlertAnalytics.surfacePath(intent), saved?.getStringArrayList("alertReported").orEmpty(),
        CallAlertAnalytics.sink(this)).also { report = it }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(LocalHelper.onAttach(base))
    override fun onCreate(savedInstanceState: Bundle?) {
        window.requestFeature(Window.FEATURE_ACTION_BAR)
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        window.statusBarColor = ContextCompat.getColor(this, R.color.OldPrimary)
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        val event = CallEvent.from(intent)
        val report = newReport(savedInstanceState)
        if (BuildConfig.DEBUG) CallDiagnostics.record(intent.getLongExtra(CallDiagnostics.EXTRA, 0), "popup_create",
            "ourId=${intent.getIntExtra("notNum", -1)} sourceTap=${intent.getBooleanExtra("openSource", false)} restored=${savedInstanceState != null} sourcePI=${event.source != null} bodyLen=${event.text.length}")
        sourceAttempted = savedInstanceState?.getBoolean("sourceAttempted") ?: false
        if (intent.getBooleanExtra("openSource", false)) {
            dismissNotification()
            if (sourceAttempted) showCall(event)
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
        val preferences = getSharedPreferences("Settings", 0)
        val now = Calendar.getInstance()
        audio = getSystemService(AudioManager::class.java)
        vibrator = getSystemService(Vibrator::class.java)
        val decision = CallAlerts.decide(preferences.all, event.type, now.get(Calendar.HOUR_OF_DAY), audio?.ringerMode ?: -1, false)
        val loop = preferences.getBoolean("loop", false)
        if (decision.popupVibrate) vibrator?.vibrate(callAlertVibrationPattern(), if (loop) 0 else -1, callAlertAudioAttributes())
        if (decision.sound) {
            playback = CallAlertPlayback(this, report::playback).also {
                it.play(decision.alertSoundUri(packageName).toUri(), loop)
            }
        } else report.playback(PlaybackResult.OFF)
        if (preferences.getBoolean("killS", false)) {
            val timeout = callAlertTimeoutMillis(preferences.getString("timeK", null))
            handler.postDelayed({ report.action(AlertAction.TIMEOUT); releaseAlert(); finish() }, timeout)
        }

        showCall(event)
    }

    private fun showCall(event: CallEvent) {
        val text = CallText.parse(event.type, event.text, SimpleDateFormat("HH:mm", Locale.getDefault()).format(Calendar.getInstance().time))
        setContent { CallPopupScreen(event, text, onClose = { finish() }, onDetails = { openDetails(event) }) }
    }

    private fun dismissNotification() {
        val notifications = getSystemService(NotificationManager::class.java)
        val notificationId = intent.getIntExtra("notNum", -1)
        notifications.activeNotifications.filter { it.id == notificationId && it.notification.group == "Calls" }
            .forEach {
                notifications.cancel(it.tag, it.id)
                if (BuildConfig.DEBUG) CallDiagnostics.record(intent.getLongExtra(CallDiagnostics.EXTRA, 0), "cancel", "ourId=${it.id} reason=explicit_source_action")
            }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (intent.getBooleanExtra("openSource", false) && !sourceAttempted) {
            sourceAttempted = true
            val event = CallEvent.from(intent)
            if (sendSource(event)) finish() else showCall(event)
        } else if (!intent.getBooleanExtra("openSource", false) && !replaced) {
            val shown = report
            window.decorView.doOnPreDraw { shown?.presented(PresentationResult.SHOWN) }
        }
    }

    /** Close and Back both end here; an earlier details, source or timeout response wins. */
    override fun finish() {
        report?.action(AlertAction.CLOSE)
        super.finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("sourceAttempted", sourceAttempted)
        outState.putStringArrayList("alertReported", report?.sent)
        super.onSaveInstanceState(outState)
    }

    private fun sendSource(event: CallEvent): Boolean {
        if (BuildConfig.DEBUG) CallDiagnostics.record(intent.getLongExtra(CallDiagnostics.EXTRA, 0), "source_send", "ourId=${intent.getIntExtra("notNum", -1)} sourcePI=${event.source != null}")
        val sent = launchSource(event)
        report?.action(if (sent) AlertAction.DETAILS else AlertAction.SOURCE_UNAVAILABLE)
        return sent
    }

    private fun launchSource(event: CallEvent): Boolean {
        val source = event.source ?: return false
        // Explicit user click: modern targets must opt in to lending the visible sender's BAL privilege.
        val options = if (Build.VERSION.SDK_INT >= 34) android.app.ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(if (Build.VERSION.SDK_INT >= 36)
                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
            else android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
        try {
            source.send(this, 0, null, null, null, null, options)
            if (BuildConfig.DEBUG) CallDiagnostics.record(intent.getLongExtra(CallDiagnostics.EXTRA, 0), "source_send_returned", "result=returned_not_launch_proof")
            return true
        }
        catch (error: PendingIntent.CanceledException) { Log.w("smsRes", "Source action canceled", error) }
        catch (error: SecurityException) { Log.w("smsRes", "Source action unavailable", error) }
        return false
    }

    private fun openDetails(event: CallEvent) {
        dismissNotification()
        sendSource(event)
        finish()
    }

    private fun releaseAlert() {
        handler.removeCallbacksAndMessages(null)
        vibrator?.cancel()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playback?.stop(); playback = null
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (BuildConfig.DEBUG) CallDiagnostics.record(intent.getLongExtra(CallDiagnostics.EXTRA, 0), "popup_new_intent", "ourId=${intent.getIntExtra("notNum", -1)} sourceTap=${intent.getBooleanExtra("openSource", false)}")
        sourceAttempted = false
        newReport(null)
        if (intent.getBooleanExtra("openSource", false)) {
            // A singleTop tap resumes this owner before any scheduled recreation.
            releaseAlert()
            audio = null
            vibrator = null
            dismissNotification()
            setContent {}
        } else {
            replaced = true // The recreated window presents the new alert.
            recreate()
        }
    }
    override fun onDestroy() { releaseAlert(); super.onDestroy() }
}
