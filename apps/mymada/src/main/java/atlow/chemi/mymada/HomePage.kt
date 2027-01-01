package atlow.chemi.mymada

import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import atlow.chemi.mymada.helpers.MyFirebaseMessagingService
import atlow.chemi.mymada.helpers.rateUs
import atlow.chemi.mymada.home.HomeContent
import atlow.chemi.mymada.home.HomePrompt
import atlow.chemi.mymada.settings.DetectionMenuActivity
import atlow.chemi.mymada.permissions.NotificationChannels
import atlow.chemi.mymada.permissions.PermissionGuide
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.messaging.FirebaseMessaging

/** Preserve the installed launcher, notification channels, and onboarding destinations. */
class HomePage : DetectionMenuActivity() {
    private val preferences get() = getSharedPreferences("Settings", 0)
    internal var assignment by mutableStateOf(Experience.Legacy)
        private set

    internal fun chooseDebugMode() {
        if (!BuildConfig.DEBUG) return
        val prefs = getSharedPreferences("responder_rollout", 0)
        val modes = listOf(null, Experience.Legacy, Experience.Redesign, Experience.RedesignWithEmergency)
        val labels = arrayOf(getString(R.string.debug_auto), getString(R.string.debug_existing),
            getString(R.string.debug_redesign), getString(R.string.debug_emergency))
        fun active() = getString(R.string.debug_active, labels[modes.indexOf(assignment)])
        val selected = prefs.getString("debug_override", null)
        val current = modes.indexOfFirst { it?.name == selected }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle(active())
            .setSingleChoiceItems(labels, current) { dialog, index ->
                prefs.edit().putString("debug_override", modes[index]?.name).apply()
                setHomeAssignment(ResponderRollout.next(this))
                dialog.dismiss()
                Toast.makeText(this, active(), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun setHomeAssignment(mode: Experience) {
        assignment = mode
        try {
            FirebaseCrashlytics.getInstance().setCustomKey("home_assignment", mode.name)
        } catch (_: RuntimeException) {
            // Telemetry must not prevent access to Home.
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("home_assignment", assignment.name)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.MyMaterialTheme)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && MyFirebaseMessagingService.routeLauncher(this, intent)) {
            finish()
            return
        }
        setTitle(R.string.app_name)
        setHomeAssignment(if (savedInstanceState == null) ResponderRollout.next(this) else
            Experience.entries.firstOrNull { it.name == savedInstanceState.getString("home_assignment") }
                ?: Experience.Legacy)
        createChannels()
        if (assignment == Experience.Legacy) rateUs.app_launched(this)
        MyFirebaseMessagingService.getToken(applicationContext)
        FirebaseMessaging.getInstance().subscribeToTopic("news")
        FirebaseAnalytics.getInstance(applicationContext)
        HomeContent.install(this)
        if (savedInstanceState != null) return
        when {
            !preferences.getBoolean("oldU", false) -> HomePrompt.show(this, R.string.newSettings, 0,
                R.string.title_activity_settings, Intent(this, SettingsPage::class.java), false, 0)
            PermissionGuide.hasMissing(this) -> PermissionGuide.show(this)
            !preferences.getBoolean("privacy", false) -> HomePrompt.show(this, R.string.privacyMsg, 0,
                R.string.title_activity_privacy, Intent(this, PrivacyActivity::class.java), false, 0)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        MyFirebaseMessagingService.routeLauncher(this, intent)
    }

    private fun createChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        NotificationChannels.background(this)
        NotificationChannels.push(this)
        NotificationChannels.calls(this)
    }
}
