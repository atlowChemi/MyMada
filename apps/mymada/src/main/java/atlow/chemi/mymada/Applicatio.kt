package atlow.chemi.mymada

import android.app.Application
import android.content.Context
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Bundle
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
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.perf.FirebasePerformance

internal fun tagTelemetryBuild(vararg sinks: (String, String) -> Unit) {
    for (write in sinks) {
        try {
            write("build_type", BuildConfig.BUILD_TYPE)
        } catch (_: RuntimeException) {
            // A failed SDK must not block the other tags or app startup.
        }
    }
}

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
        tagTelemetryBuild(
            { key, value ->
                FirebaseAnalytics.getInstance(this).setDefaultEventParameters(Bundle().apply { putString(key, value) })
            },
            { key, value -> FirebaseAnalytics.getInstance(this).setUserProperty(key, value) },
            { key, value -> FirebaseCrashlytics.getInstance().setCustomKey(key, value) },
            { key, value -> FirebasePerformance.getInstance().putAttribute(key, value) },
        )
        atlow.chemi.mymada.helpers.MyFirebaseMessagingService.preserveLegacyIdentity(this)
        atlow.chemi.mymada.sync.AppSync.register(atlow.chemi.mymada.integrations.AccessSync.spec)
        atlow.chemi.mymada.sync.AppSync.register(atlow.chemi.mymada.integrations.ChatSync.spec)
        atlow.chemi.mymada.sync.AppSync.register(atlow.chemi.mymada.dictionary.DictionarySync.spec)
        atlow.chemi.mymada.sync.AppSync.install(this)
        try {
            ResponderRollout.refresh(this)
        } catch (_: RuntimeException) {
            // Remote Config initialization must not block emergency entry points.
        }
        registerActivityLifecycleCallbacks(LocaleRefresh)
        registerActivityLifecycleCallbacks(DetectionStatus)
        getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(
            object : android.net.ConnectivityManager.NetworkCallback() {
                private var validated: android.net.Network? = null
                override fun onLost(network: android.net.Network) {
                    if (validated == network) validated = null
                }
                override fun onAvailable(network: android.net.Network) {
                    atlow.chemi.mymada.integrations.DeviceRegistration.retry(this@Applicatio)
                }
                override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) {
                    if (!capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        if (validated == network) validated = null
                    } else if (validated != network) {
                        validated = network
                        atlow.chemi.mymada.sync.AppSync.reconnect(this@Applicatio)
                    }
                }
            })
        registerActivityLifecycleCallbacks(atlow.chemi.mymada.integrations.SdkAnalytics { name, parameters ->
            FirebaseAnalytics.getInstance(this).logEvent(name, parameters)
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
