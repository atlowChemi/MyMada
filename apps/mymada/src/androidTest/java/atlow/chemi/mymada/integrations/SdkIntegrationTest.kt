package atlow.chemi.mymada.integrations

import android.app.Activity
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.*
import atlow.chemi.mymada.fragments.*
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.perf.FirebasePerformance
import org.junit.Assert.*
import org.junit.Test

class SdkIntegrationTest {
    @Test fun manualRoutesIncludeFirstHomeAndDeduplicateRecreation() {
        val events = mutableListOf<Pair<String, Bundle>>()
        val observer = SdkAnalytics { name, parameters -> events += name to parameters }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val routes = listOf(
                HomePage() to "Home", UtillitiesAndTools() to "Tools", lockPage() to "Lock", MokedPage() to "Dispatch",
                contactChatActivity() to "ContactUs", codeRequest() to "RequestCode", codeC() to "ActivateCode",
                InfoActivityKt() to "About", PrivacyActivity() to "Privacy", SettingsPage() to "Settings", HomePage() to "Home"
            )
            for ((activity, name) in routes) {
                val before = events.size
                observer.onActivityResumed(activity)
                observer.onActivityResumed(activity)
                observer.onActivityResumed(Activity())
                assertEquals(before + 1, events.size)
                assertEquals("screen_view", events.last().first)
                assertEquals(setOf("screen_name", "screen_class", "tracking_source", "screen_level"), events.last().second.keySet())
                assertEquals(if (name in setOf("Tools", "Dispatch", "Settings")) "shell" else "leaf",
                    events.last().second.getString("screen_level"))
                assertEquals("manual", events.last().second.getString("tracking_source"))
                assertEquals(name, events.last().second.getString(FirebaseAnalytics.Param.SCREEN_NAME))
                assertEquals(name, events.last().second.getString(FirebaseAnalytics.Param.SCREEN_CLASS))
            }
        }
        assertNotNull(FirebasePerformance.getInstance())
    }

    @Test fun manualDestinationsCountChangesNotResumesDialogsOrRepeatedSelections() {
        val pages = mutableListOf<String>()
        val observer = SdkAnalytics { event, params ->
            assertEquals("screen_view", event)
            assertEquals("manual", params.getString("tracking_source"))
            assertEquals(if (params.getString("screen_name") in setOf("Tools", "Dispatch", "Settings")) "shell" else "leaf",
                params.getString("screen_level"))
            pages += params.getString("screen_name")!!
            error("Simulated SDK failure")
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val tools = UtillitiesAndTools()
            val fm = tools.supportFragmentManager
            observer.onActivityResumed(tools)
            observer.onFragmentResumed(fm, MetroActivity())
            observer.onActivityPaused(tools)
            observer.onActivityResumed(tools)
            observer.onFragmentResumed(fm, MetroActivity())
            observer.onActivityResumed(UtillitiesAndTools())
            observer.onFragmentResumed(fm, MetroActivity())
            observer.onFragmentResumed(fm, androidx.fragment.app.DialogFragment())
            listOf(ContracTimer(), PulseCalc(), VitalsChecker(), OxyCalc(), ApgarCalc(), GlazgoCalc(),
                DictionaryAdmin()).forEach { observer.onFragmentResumed(fm, it) }
            val documents = BlsProtocoles()
            observer.onFragmentResumed(fm, documents)
            documents.setCurrentPage(1)
            documents.setCurrentPage(1)
            documents.setCurrentPage(2)
            observer.onFragmentPaused(fm, documents)
            documents.setCurrentPage(0)
            observer.onActivityResumed(SettingsPage())
            listOf(SettingsNotifications(), SettingsNotificationsSounds(), SettingsAdvanced(),
                SettingsAmpm(), SettingsTools()).forEach { observer.onFragmentResumed(fm, it) }
            observer.onActivityResumed(MokedPage())
            listOf(MainActivity1(), MainActivity2(), MainActivity3()).forEach { observer.onFragmentResumed(fm, it) }
            observer.onActivityResumed(tools)
            observer.onFragmentResumed(fm, documents)
        }
        assertEquals(listOf("Tools", "Metronome", "ContractionTimer", "PulseCalculator", "Vitals",
            "OxygenCalculator", "ApgarCalculator", "GlasgowCalculator", "Dictionary",
            "Document_BLS", "Document_ALS", "Document_KUNTRES", "Settings", "SettingsNotifications",
            "SettingsSounds", "SettingsAdvanced", "SettingsHours", "SettingsTools", "Dispatch",
            "DispatchForm", "DispatchTeam", "DispatchCustom", "Tools", "Document_BLS"), pages)
    }
}
