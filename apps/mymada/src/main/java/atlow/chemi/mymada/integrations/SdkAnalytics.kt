package atlow.chemi.mymada.integrations

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import atlow.chemi.mymada.*
import atlow.chemi.mymada.calls.ParseResult
import atlow.chemi.mymada.documents.DocumentKind
import atlow.chemi.mymada.fragments.*
import atlow.chemi.mymada.permissions.PermissionStep
import com.google.firebase.analytics.FirebaseAnalytics
import java.lang.ref.WeakReference

internal enum class SetupResult { COMPLETED, CANCELLED, BLOCKED }
internal enum class MetroSource { SCREEN, WIDGET, TILE }
internal enum class MetroResult { REQUESTED, STARTED, REJECTED, FAILED }
internal enum class DispatchResult { OPENED, UNAVAILABLE, CANCELLED }
internal enum class DispatchType(val screen: String) {
    FORM("DispatchForm"), TEAM("DispatchTeam"), CUSTOM("DispatchCustom")
}

internal fun Fragment.dispatchType() = when (this) {
    is MainActivity1 -> DispatchType.FORM
    is MainActivity2 -> DispatchType.TEAM
    is MainActivity3 -> DispatchType.CUSTOM
    else -> null
}

/** Logical destinations complement Firebase's automatic Activity reporting. */
class SdkAnalytics(private val log: (String, Bundle) -> Unit) :
    FragmentManager.FragmentLifecycleCallbacks(), Application.ActivityLifecycleCallbacks {
    private var route: String? = null
    private var subpage: String? = null
    private var owner: WeakReference<Activity>? = null

    private fun Activity.isShell() = this is UtillitiesAndTools || this is SettingsPage || this is MokedPage

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        if (activity.isShell()) {
            (activity as FragmentActivity).supportFragmentManager.registerFragmentLifecycleCallbacks(this, false)
        }
    }

    override fun onActivityResumed(activity: Activity) {
        val page = routeName(activity) ?: return
        owner = WeakReference(activity)
        if (page == route) return
        route = page
        subpage = null
        screen(page, shell = activity.isShell())
    }

    override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
        val page = when (f) {
            is MetroActivity -> "Metronome"
            is ContracTimer -> "ContractionTimer"
            is PulseCalc -> "PulseCalculator"
            is VitalsChecker -> "Vitals"
            is OxyCalc -> "OxygenCalculator"
            is ApgarCalc -> "ApgarCalculator"
            is GlazgoCalc -> "GlasgowCalculator"
            is DictionaryAdmin -> "Dictionary"
            is BlsProtocoles -> {
                f.onDocumentChanged = ::document
                return document(f.document)
            }
            is SettingsNotifications -> "SettingsNotifications"
            is SettingsNotificationsSounds -> "SettingsSounds"
            is SettingsAdvanced -> "SettingsAdvanced"
            is SettingsAmpm -> "SettingsHours"
            is SettingsTools -> "SettingsTools"
            else -> f.dispatchType()?.screen ?: return
        }
        destination(page)
    }

    override fun onFragmentPaused(fm: FragmentManager, f: Fragment) {
        if (f is BlsProtocoles) f.onDocumentChanged = null
    }

    private fun document(kind: DocumentKind) = destination("Document_${kind.name}")

    private fun destination(page: String) {
        if (page == subpage) return
        subpage = page
        screen(page)
    }

    private fun screen(page: String, shell: Boolean = false) {
        try {
            log(FirebaseAnalytics.Event.SCREEN_VIEW, Bundle().apply {
                putString(FirebaseAnalytics.Param.SCREEN_NAME, page)
                putString(FirebaseAnalytics.Param.SCREEN_CLASS, page)
                putString("tracking_source", "manual")
                putString("screen_level", if (shell) "shell" else "leaf")
            })
        } catch (_: RuntimeException) {
            // Reporting failures must not interrupt navigation.
        }
    }
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) {
        // A covered Activity can stop after the next route has already resumed.
        if (owner?.get() === activity && !activity.isChangingConfigurations) {
            route = null
            subpage = null
        }
    }
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    companion object {
        private fun routeName(activity: Activity) = when (activity) {
            is HomePage -> "Home"
            is UtillitiesAndTools -> "Tools"
            is lockPage -> "Lock"
            is MokedPage -> "Dispatch"
            is contactChatActivity -> "ContactUs"
            is codeRequest -> "RequestCode"
            is codeC -> "ActivateCode"
            is InfoActivityKt -> "About"
            is PrivacyActivity -> "Privacy"
            is SettingsPage -> "Settings"
            else -> null
        }

        internal var eventSink: (Context, String, Bundle) -> Unit = { context, name, parameters ->
            FirebaseAnalytics.getInstance(context).logEvent(name, parameters)
        }

        internal fun event(context: Context, name: String, parameters: Bundle) {
            try {
                eventSink(context, name, parameters)
            } catch (_: RuntimeException) {
                // Analytics must not interrupt app operations.
            }
        }

        internal fun ratingPrompt(context: Context, action: String? = null) {
            if (action == null) event(context, "rating_prompt_shown", Bundle.EMPTY)
            else event(context, "rating_prompt_action", Bundle().apply { putString("action", action) })
        }

        internal fun detectionSetup(activity: Activity, result: SetupResult? = null, blocker: PermissionStep? = null) {
            val name = if (result == null) "detection_setup_started" else "detection_setup_finished"
            event(activity, name, Bundle().apply {
                putString("setup_source", routeName(activity) ?: "Other")
                if (result != null) putString("result", result.name.lowercase())
                if (blocker != null) putString("blocker", blocker.name.lowercase())
            })
        }

        internal fun metronomeStart(context: Context, source: MetroSource, result: MetroResult) {
            event(context, "metronome_start", Bundle().apply {
                putString("start_source", source.name.lowercase())
                putString("result", result.name.lowercase())
            })
        }

        internal fun dispatchHandoff(context: Context, type: DispatchType, result: DispatchResult) {
            event(context, "dispatch_sms_handoff", Bundle().apply {
                putString("dispatch_type", type.name.lowercase())
                putString("result", result.name.lowercase())
            })
        }

        internal fun detectionObserved(context: Context, result: ParseResult, recovered: Boolean) {
            event(context, "detection_observed", Bundle().apply {
                putString("parse_result", result.name.lowercase())
                putString("delivery_path", if (recovered) "recovered" else "live")
            })
        }
    }
}
