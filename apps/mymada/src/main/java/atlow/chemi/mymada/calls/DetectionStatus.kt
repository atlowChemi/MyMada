package atlow.chemi.mymada.calls

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.edit
import atlow.chemi.mymada.HomePage
import atlow.chemi.mymada.R
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.permissions.NotificationPermission
import atlow.chemi.mymada.permissions.NotificationChannels
import atlow.chemi.mymada.recieversAndServices.ActionReceiver
import atlow.chemi.mymada.recieversAndServices.SMSMonitorService

/** Ordinary controls only; Android owns listener binding and process lifetime. */
object DetectionStatus : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) { refresh(activity) }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private val health = DetectionHealth()

    internal fun report(context: Context, selection: ComponentName? = null, callback: ComponentName? = null): Boolean {
        val enabled = context.getSharedPreferences("Settings", 0).getBoolean("Mapp", false)
        val notifications = enabled && NotificationPermission.granted(context)
        val selected = selection ?: if (enabled) ListenerAccess.selected(context) else null
        if (callback == null || callback == selected) {
            health.transition(enabled = enabled, notifications = notifications, selected = selected?.className)?.let { result ->
                SdkAnalytics.event(context, "detection_state_changed", Bundle().apply { putString("result", result) })
            }
        }
        return notifications && selected != null
    }

    internal fun binding(component: ComponentName, state: Binding) = health.binding(component.className, state)

    @JvmStatic fun refresh(context: Context, callback: ComponentName? = null) = with(context) {
        if (!report(this, callback = callback)) {
            getSystemService(NotificationManager::class.java).cancel(78)
            return@with
        }
        val manager = getSystemService(NotificationManager::class.java)
        NotificationChannels.background(this)
        val home = PendingIntentCompat.getActivity(this, 1, Intent(this, HomePage::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK), 0, false)
        val stop = PendingIntentCompat.getBroadcast(this, 13, Intent(this, ActionReceiver::class.java)
            .putExtra("action", "runInBG"), PendingIntent.FLAG_UPDATE_CURRENT, false)
        manager.notify(78, NotificationCompat.Builder(this, "runInBg")
            .setSmallIcon(R.drawable.ic_noti).setContentTitle(getString(R.string.BGServiceTtl))
            .setTicker(getString(R.string.BGServiceTicker)).setContentText(getString(R.string.BGServiceTxt))
            .setContentIntent(home).setGroup("BG").setPriority(NotificationCompat.PRIORITY_MIN)
            .addAction(R.drawable.ic_close, getString(R.string.MetroStop), stop)
            .setShowWhen(false).setColor(Color.argb(50, 76, 119, 247))
            .setSilent(true).setSound(null).setVibrate(null).setOngoing(true).build())
    }

    // The installed notification action is the only production caller of the one-argument entry point.
    @JvmStatic fun stop(context: Context) = stop(context, StopReason.NOTIFICATION_ACTION)

    internal fun stop(context: Context, reason: StopReason?) {
        val settings = context.getSharedPreferences("Settings", 0)
        val enabled = settings.getBoolean("Mapp", false)
        CallRecovery.stop(context)
        settings.edit { putBoolean("Mapp", false) }
        health.stopped(reason)
        if (enabled && reason != null) {
            SdkAnalytics.event(context, "detection_stopped", Bundle().apply { putString("reason", reason.name.lowercase()) })
        }
        context.stopService(Intent(context, SMSMonitorService::class.java))
        context.getSystemService(NotificationManager::class.java).cancel(78)
    }
}
