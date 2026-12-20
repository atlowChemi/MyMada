package atlow.chemi.mymada

import android.app.Application
import android.content.Context
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.appcompat.app.AppCompatDelegate
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import atlow.chemi.mymada.calls.ListenerAccess
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.recieversAndServices.GrobootRec
import atlow.chemi.mymada.calls.DetectionStatus
import atlow.chemi.mymada.settings.LocaleRefresh
import atlow.chemi.mymada.settings.PreferenceMigration
import com.google.firebase.crashlytics.FirebaseCrashlytics

internal fun clearLegacyCrashUserId(setUserId: (String) -> Unit) {
    try {
        setUserId("")
    } catch (_: RuntimeException) {
        // Crash reporting must not block startup. Retry on the next process start.
    }
}

/** Keep the installed Application identity; register call execution before rebinding listeners. */
class Applicatio : Application() {
    override fun attachBaseContext(base: Context) {
        PreferenceMigration.migrate(base)
        super.attachBaseContext(LocalHelper.onAttachApplication(base))
    }
    override fun onCreate() {
        super.onCreate()
        clearLegacyCrashUserId { FirebaseCrashlytics.getInstance().setUserId(it) }
        atlow.chemi.mymada.helpers.MyFirebaseMessagingService.preserveLegacyIdentity(this)
        atlow.chemi.mymada.sync.AppSync.register(atlow.chemi.mymada.integrations.AccessSync.spec)
        atlow.chemi.mymada.sync.AppSync.register(atlow.chemi.mymada.integrations.ChatSync.spec)
        atlow.chemi.mymada.sync.AppSync.register(atlow.chemi.mymada.dictionary.DictionarySync.spec)
        atlow.chemi.mymada.sync.AppSync.install(this)
        atlow.chemi.mymada.integrations.ChatSync.start(this)
        atlow.chemi.mymada.documents.PublicAssets.refresh()
        registerActivityLifecycleCallbacks(LocaleRefresh)
        registerActivityLifecycleCallbacks(DetectionStatus)
        getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(
            object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    atlow.chemi.mymada.integrations.DeviceRegistration.retry(this@Applicatio)
                }
                override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) {
                    if (capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        atlow.chemi.mymada.integrations.DispatchConfiguration.invalidateRefresh()
                        atlow.chemi.mymada.sync.AppSync.refresh(this@Applicatio)
                    }
                }
            })
        registerActivityLifecycleCallbacks(atlow.chemi.mymada.integrations.SdkAnalytics { name, parameters ->
            com.google.firebase.analytics.FirebaseAnalytics.getInstance(this).logEvent(name, parameters)
        })
        contentResolver.registerContentObserver(Settings.Secure.getUriFor("enabled_notification_listeners"), false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { ListenerAccess.stopIfRevoked(this@Applicatio) }
            })
        LocalBroadcastManager.getInstance(this).registerReceiver(GrobootRec(), IntentFilter("MADA_APP").apply {
            addAction("atlow.chemi.MyMada.MADA_APP")
        })
        if (getSharedPreferences("Settings", 0).getBoolean("Mapp", false)) {
            DetectionStatus.refresh(this)
            ListenerAccess.rebind(this)
        }
    }
    companion object { init { AppCompatDelegate.setCompatVectorFromResourcesEnabled(true) } }
}
