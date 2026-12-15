package atlow.chemi.mymada

import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import atlow.chemi.mymada.helpers.MyFirebaseMessagingService
import atlow.chemi.mymada.helpers.rateUs
import atlow.chemi.mymada.home.HomeContent
import atlow.chemi.mymada.home.HomePrompt
import atlow.chemi.mymada.settings.DetectionMenuActivity
import atlow.chemi.mymada.permissions.NotificationChannels
import atlow.chemi.mymada.permissions.PermissionGuide
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.messaging.FirebaseMessaging

/** Preserve the installed launcher, notification channels, and onboarding destinations. */
class HomePage : DetectionMenuActivity() {
    private val preferences get() = getSharedPreferences("Settings", 0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && MyFirebaseMessagingService.routeLauncher(this, intent)) {
            finish()
            return
        }
        setTitle(R.string.app_name)
        createChannels()
        rateUs.app_launched(this)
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
