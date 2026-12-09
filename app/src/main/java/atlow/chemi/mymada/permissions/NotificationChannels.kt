package atlow.chemi.mymada.permissions

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.graphics.Color
import android.os.Build
import android.content.Context
import atlow.chemi.mymada.R
import atlow.chemi.mymada.helpers.LocalHelper

/** Installed IDs and defaults shared by Home and cold background entry points. */
internal object NotificationChannels {
    fun background(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val strings = LocalHelper.onAttach(context)
        manager.createNotificationChannelGroup(NotificationChannelGroup("grpOthers", strings.getString(R.string.channel_other)))
        manager.createNotificationChannel(NotificationChannel("runInBg", strings.getString(R.string.channel_background), NotificationManager.IMPORTANCE_LOW).apply {
            group = "grpOthers"
            description = strings.getString(R.string.channel_background_description)
            enableVibration(false); enableLights(false); setShowBadge(false)
            setSound(null, null)
        })
    }

    fun push(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val strings = LocalHelper.onAttach(context)
        manager.createNotificationChannelGroup(NotificationChannelGroup("grpOthers", strings.getString(R.string.channel_other)))
        manager.createNotificationChannel(NotificationChannel("Push", strings.getString(R.string.channel_push), NotificationManager.IMPORTANCE_HIGH).apply {
            group = "grpOthers"; enableVibration(true); enableLights(true); setBypassDnd(true); setShowBadge(true)
            description = strings.getString(R.string.channel_push_description)
            lightColor = Color.RED
        })
    }

    fun calls(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val strings = LocalHelper.onAttach(context)
        manager.createNotificationChannelGroup(NotificationChannelGroup("grpTog", strings.getString(R.string.channel_calls_group)))
        manager.createNotificationChannel(NotificationChannel("notWithWin", strings.getString(R.string.channel_calls), NotificationManager.IMPORTANCE_LOW).apply {
            enableVibration(false); setBypassDnd(false); enableLights(false); setShowBadge(true)
            description = strings.getString(R.string.channel_calls_description)
            lightColor = Color.RED; group = "grpTog"
        })
    }
}
