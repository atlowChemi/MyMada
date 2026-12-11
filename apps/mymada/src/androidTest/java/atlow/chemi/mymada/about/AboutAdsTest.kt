package atlow.chemi.mymada.about

import android.app.Activity
import android.app.Instrumentation
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.InfoActivityKt
import atlow.chemi.mymada.PrivacyActivity
import atlow.chemi.mymada.R
import atlow.chemi.mymada.home.AdsLocalAcceptanceTest.FakeInterstitial
import com.google.android.gms.ads.AdError
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real About wiring with a fake loaded ad; run on the network-isolated emulator. */
class AboutAdsTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val adField = InfoActivityKt::class.java.getDeclaredField("goToPriv").apply { isAccessible = true }

    @Test fun privacyCompletionIsOncePerAdAndSuppressesFinishedAndRecreatedOwners() {
        instrumentation.targetContext.getSharedPreferences("Settings", 0).edit()
            .putBoolean("Mapp", false).commit()
        val monitor = instrumentation.addMonitor(PrivacyActivity::class.java.name,
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            for (outcome in listOf("unloaded", "dismiss", "failure", "finishing", "recreated")) {
                ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
                    val fake = FakeInterstitial()
                    var label = ""
                    scenario.onActivity {
                        label = it.getString(R.string.title_activity_privacy)
                        adField.set(it, if (outcome == "unloaded") null else fake)
                    }
                    val before = monitor.hits
                    compose.onNodeWithContentDescription(label).performScrollTo().performClick()
                    if (outcome == "unloaded") {
                        assertEquals(before + 1, monitor.hits)
                        assertEquals(0, fake.shows)
                        return@use
                    }
                    assertEquals(1, fake.shows)
                    assertEquals(before, monitor.hits)
                    if (outcome == "finishing") scenario.onActivity { it.finish() }
                    if (outcome == "recreated") scenario.recreate()
                    instrumentation.runOnMainSync {
                        if (outcome == "failure") fake.callback!!.onAdFailedToShowFullScreenContent(
                            AdError(0, "local fixture", "test"))
                        else fake.callback!!.onAdDismissedFullScreenContent()
                        fake.callback!!.onAdDismissedFullScreenContent()
                        fake.callback!!.onAdFailedToShowFullScreenContent(AdError(0, "duplicate", "test"))
                    }
                    val stale = outcome == "finishing" || outcome == "recreated"
                    assertEquals(before + if (stale) 0 else 1, monitor.hits)
                    if (outcome == "recreated") {
                        val fresh = FakeInterstitial()
                        scenario.onActivity { adField.set(it, fresh) }
                        compose.onNodeWithContentDescription(label).performScrollTo().performClick()
                        instrumentation.runOnMainSync {
                            fake.callback!!.onAdDismissedFullScreenContent()
                            assertEquals(before, monitor.hits)
                            fresh.callback!!.onAdDismissedFullScreenContent()
                            fresh.callback!!.onAdDismissedFullScreenContent()
                        }
                        assertEquals(before + 1, monitor.hits)
                    }
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }
}
