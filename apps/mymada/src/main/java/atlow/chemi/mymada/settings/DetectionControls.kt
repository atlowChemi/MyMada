package atlow.chemi.mymada.settings

import android.view.MenuItem
import androidx.core.content.edit
import androidx.fragment.app.FragmentActivity
import atlow.chemi.mymada.R
import atlow.chemi.mymada.calls.DetectionStatus
import atlow.chemi.mymada.calls.ListenerAccess
import atlow.chemi.mymada.calls.StopReason
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.integrations.SetupResult
import atlow.chemi.mymada.permissions.PermissionStep
import atlow.chemi.mymada.permissions.NotificationPermission
import atlow.chemi.mymada.permissions.PermissionGuide

object DetectionControls {
    fun render(item: MenuItem, enabled: Boolean) {
        item.isChecked = enabled
        item.setIcon(if (enabled) R.drawable.ic_detect_on else R.drawable.ic_detect_off)
    }

    @JvmStatic fun toggle(activity: FragmentActivity, item: MenuItem) {
        val preferences = activity.getSharedPreferences("Settings", 0)
        val enabling = !(preferences.getBoolean("Mapp", false) && NotificationPermission.granted(activity) &&
            ListenerAccess.selected(activity) != null)
        DetectionStatus.stop(activity, reason = if (enabling) null else StopReason.USER)
        render(item, false)
        if (enabling) {
            if (PermissionGuide.hasMissing(activity, enable = true)) PermissionGuide.show(activity, enable = true)
            else {
                SdkAnalytics.detectionSetup(activity)
                enable(activity)
            }
        }
    }

    internal fun enable(activity: FragmentActivity) {
        val blocker = when {
            !NotificationPermission.granted(activity) -> PermissionStep.NOTIFICATIONS
            ListenerAccess.selected(activity) == null -> PermissionStep.LISTENER
            else -> null
        }
        if (blocker != null) return SdkAnalytics.detectionSetup(activity, SetupResult.BLOCKED, blocker)
        activity.getSharedPreferences("Settings", 0).edit { putBoolean("Mapp", true) }
        atlow.chemi.mymada.calls.CallRecovery.enable(activity)
        ListenerAccess.rebind(activity)
        DetectionStatus.refresh(activity)
        activity.invalidateOptionsMenu()
        SdkAnalytics.detectionSetup(activity, SetupResult.COMPLETED)
    }
}
