package atlow.chemi.mymada.permissions

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.graphics.Color
import android.os.Build

/** Installed IDs and defaults shared by Home and cold background entry points. */
internal object NotificationChannels {
    fun background(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < 26) return
        manager.createNotificationChannelGroup(NotificationChannelGroup("grpOthers", "התראות שונות"))
        manager.createNotificationChannel(NotificationChannel("runInBg", "פעילות ברקע", NotificationManager.IMPORTANCE_LOW).apply {
            group = "grpOthers"
            description = "חיוני כדי לאפשר זיהוי מקרים"
            enableVibration(false); enableLights(false); setShowBadge(false)
            setSound(null, null)
        })
    }

    fun push(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < 26) return
        manager.createNotificationChannelGroup(NotificationChannelGroup("grpOthers", "התראות שונות"))
        manager.createNotificationChannel(NotificationChannel("Push", "הודעות פוש", NotificationManager.IMPORTANCE_HIGH).apply {
            group = "grpOthers"; enableVibration(true); enableLights(true); setBypassDnd(true); setShowBadge(true)
            description = "התראות להודעות פוש שישלחו כגון בקשות קוד וכדו'"
            lightColor = Color.RED
        })
    }

    fun calls(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < 26) return
        manager.createNotificationChannelGroup(NotificationChannelGroup("grpTog", "התראות מקרים"))
        manager.createNotificationChannel(NotificationChannel("notWithWin", "זיהוי הודעות", NotificationManager.IMPORTANCE_LOW).apply {
            enableVibration(false); setBypassDnd(false); enableLights(false); setShowBadge(true)
            description = "התראות עבור הודעות כאשר מוגדר להקפיץ גם חלון"
            lightColor = Color.RED; group = "grpTog"
        })
    }
}
