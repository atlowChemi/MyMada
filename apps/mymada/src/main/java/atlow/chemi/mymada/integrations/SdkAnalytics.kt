package atlow.chemi.mymada.integrations

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import atlow.chemi.mymada.*
import atlow.chemi.mymada.documents.DocumentKind
import atlow.chemi.mymada.fragments.*
import com.google.firebase.analytics.FirebaseAnalytics

/** Logical destinations complement Firebase's automatic Activity reporting. */
class SdkAnalytics(private val log: (String, Bundle) -> Unit) :
    FragmentManager.FragmentLifecycleCallbacks(), Application.ActivityLifecycleCallbacks {
    private var route: String? = null
    private var subpage: String? = null

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        if (activity is UtillitiesAndTools || activity is SettingsPage || activity is MokedPage) {
            (activity as FragmentActivity).supportFragmentManager.registerFragmentLifecycleCallbacks(this, false)
        }
    }

    override fun onActivityResumed(activity: Activity) {
        val page = when (activity) {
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
            else -> return
        }
        if (page == route) return
        route = page
        subpage = null
        screen(page)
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
            is MainActivity1 -> "DispatchForm"
            is MainActivity2 -> "DispatchTeam"
            is MainActivity3 -> "DispatchCustom"
            else -> return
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

    private fun screen(page: String) {
        try {
            log(FirebaseAnalytics.Event.SCREEN_VIEW, Bundle().apply {
                putString(FirebaseAnalytics.Param.SCREEN_NAME, page)
                putString(FirebaseAnalytics.Param.SCREEN_CLASS, page)
                putString("tracking_source", "manual")
            })
        } catch (_: RuntimeException) {
            // Reporting failures must not interrupt navigation.
        }
    }
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    companion object {
        internal var logRating: (Context, String, Bundle) -> Unit = { context, name, parameters ->
            FirebaseAnalytics.getInstance(context).logEvent(name, parameters)
        }

        internal fun ratingPrompt(context: Context, action: String? = null) {
            try {
                if (action == null) logRating(context, "rating_prompt_shown", Bundle.EMPTY)
                else logRating(context, "rating_prompt_action", Bundle().apply { putString("action", action) })
            } catch (_: RuntimeException) {
                // Analytics must not interrupt the dialog or its actions.
            }
        }
    }
}
