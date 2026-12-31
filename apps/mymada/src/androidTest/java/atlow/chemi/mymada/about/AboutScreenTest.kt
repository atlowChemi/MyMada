package atlow.chemi.mymada.about

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.HomePage
import atlow.chemi.mymada.InfoActivityKt
import atlow.chemi.mymada.PrivacyActivity
import atlow.chemi.mymada.R
import atlow.chemi.mymada.SettingsPage
import atlow.chemi.mymada.home.homeDestination
import atlow.chemi.mymada.waitForShellCondition
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Disposable rootable emulator only, with IPv4/IPv6 egress blocked before app startup. */
class AboutScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val preferences = instrumentation.targetContext.getSharedPreferences("Settings", 0)

    @Test fun englishAboutNavigationAndState() = verifyScreen("en", "Info")
    @Test fun hebrewAboutNavigationAndState() = verifyScreen("he", "אודות")

    @Test fun offlineLicensesReturnToAbout() {
        ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
            var navy = 0
            var privacy = ""
            scenario.onActivity {
                navy = it.getColor(R.color.ColorPrimary)
                privacy = it.getString(R.string.title_activity_privacy)
            }
            fun SemanticsNodeInteraction.labelStyle(): androidx.compose.ui.text.TextStyle {
                val results = mutableListOf<TextLayoutResult>()
                performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                return results.single().layoutInput.style
            }
            val policy = compose.onNodeWithText(privacy).performScrollTo()
            val privacyWidth = policy.fetchSemanticsNode().boundsInRoot.width
            val style = policy.labelStyle()
            val licenses = compose.onNodeWithTag("licenses").performScrollTo()
            assertEquals(privacyWidth, licenses.fetchSemanticsNode().boundsInRoot.width, 1f)
            assertEquals(style, licenses.labelStyle())
            verifyArtwork(scenario, licenses.fetchSemanticsNode().boundsInRoot)
            licenses.performClick()
            assertEquals(navy, compose.onNodeWithTag("licenses-back").labelStyle().color.toArgb())
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("license-index").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("license-index").performScrollToNode(hasText("Syncular"))
            compose.onNodeWithText("Syncular").performClick()
            scenario.recreate()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("license-text").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("github.com/syncular/syncular", substring = true).assertIsDisplayed()
            assertEquals(navy, compose.onNodeWithTag("licenses-back").labelStyle().color.toArgb())
            compose.onNodeWithTag("licenses-back").performClick()
            compose.onNodeWithTag("licenses-back").performClick()
            compose.onNodeWithTag("licenses").assertIsDisplayed()
        }
    }

    @Test fun hardwareMenuSettingsAndCompatibilityUpSurviveRecreation() {
        val context = instrumentation.targetContext
        val settings = instrumentation.addMonitor(SettingsPage::class.java.name,
            android.app.Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            for (language in listOf("en", "he")) {
                instrumentation.runOnMainSync {
                    atlow.chemi.mymada.helpers.LocalHelper.setLocale(context, language)
                }
                ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
                    scenario.recreate()
                    var title = ""
                    compose.waitUntil(5_000) {
                        var focused = false
                        scenario.onActivity {
                            title = it.getString(R.string.action_settings)
                            focused = it.hasWindowFocus()
                        }
                        focused
                    }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
                    val settingsItem = onView(withText(title))
                    lateinit var menuView: View
                    settingsItem.check { view, error ->
                        if (error != null) throw error
                        menuView = view
                    }
                    // Activity focus precedes the separate hardware-menu window's input readiness.
                    compose.waitForShellCondition("about-menu-$language") {
                        var ready = false
                        instrumentation.runOnMainSync {
                            ready = menuView.isShown && menuView.hasWindowFocus() &&
                                !menuView.rootView.isLayoutRequested
                        }
                        ready
                    }
                    settingsItem.perform(click())
                    compose.waitForShellCondition("about-settings-launch-$language") {
                        settings.hits == if (language == "en") 1 else 2
                    }
                    assertEquals(if (language == "en") 1 else 2, settings.hits)
                    scenario.onActivity {
                        val menu = androidx.appcompat.widget.PopupMenu(it, View(it)).menu
                        assertTrue(it.onCreateOptionsMenu(menu))
                        assertTrue(menu.findItem(R.id.one).isCheckable)
                        val up = menu.add(0, android.R.id.home, 0, "Up")
                        assertTrue(it.onOptionsItemSelected(up))
                        assertTrue(it.isFinishing)
                    }
                }
            }
        } finally { instrumentation.removeMonitor(settings) }
    }

    @Test fun detectionTracksChangesAcrossPauseAndRecreation() {
        preferences.edit().putBoolean("Mapp", false).commit()
        try {
            ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
                var label = ""
                scenario.onActivity { label = it.getString(R.string.pref_title_enable) }
                val detection = compose.onNodeWithContentDescription(label)
                detection.assertIsOff()
                scenario.onActivity { preferences.edit().putBoolean("Mapp", true).apply() }
                detection.assertIsOn()
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                preferences.edit().putBoolean("Mapp", false).commit()
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                detection.assertIsOff()
                scenario.recreate()
                scenario.onActivity { preferences.edit().putBoolean("Mapp", true).apply() }
                detection.assertIsOn()
                scenario.onActivity { preferences.edit().putBoolean("Mapp", false).apply() }
                detection.assertIsOff()
            }
        } finally {
            preferences.edit().putBoolean("Mapp", false).commit()
        }
    }

    private fun verifyScreen(language: String, title: String) {
        instrumentation.runOnMainSync {
            atlow.chemi.mymada.helpers.LocalHelper.setLocale(instrumentation.targetContext, language)
        }
        preferences.edit().putString("lng", language).putBoolean("privacy", true)
            .putBoolean("oldU", true).putBoolean("Mapp", true).commit()
        ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
            var back = ""
            var settings = ""
            var detection = ""
            var privacy = ""
            var body = ""
            scenario.onActivity {
                assertEquals("atlow.chemi.mymada.InfoActivityKt", it.componentName.className)
                assertEquals(if (language == "en") View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL,
                    it.resources.configuration.layoutDirection)
                back = it.getString(androidx.appcompat.R.string.abc_action_bar_up_description)
                settings = it.getString(R.string.action_settings)
                detection = it.getString(R.string.pref_title_enable)
                privacy = it.getString(R.string.title_activity_privacy)
                val version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                body = it.getString(R.string.TversionNumber, "\u2066$version\u2069")
            }
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithText(body).assertIsDisplayed()
            val toolbarBounds = compose.onNodeWithTag("information-toolbar").fetchSemanticsNode().boundsInRoot
            scenario.onActivity {
                assertEquals(56 * it.resources.displayMetrics.density, toolbarBounds.height, 1f)
            }
            compose.onNodeWithContentDescription(detection).assertIsOn().performClick().assertIsOff()
            declineMissingDetectionAccess(scenario)
            assertFalse(preferences.getBoolean("Mapp", true))
            val backBounds = compose.onNodeWithContentDescription(back).assertHasClickAction()
                .fetchSemanticsNode().touchBoundsInRoot
            val settingsBounds = compose.onNodeWithContentDescription(settings).assertHasClickAction()
                .fetchSemanticsNode().touchBoundsInRoot
            assertEquals(language == "en", backBounds.center.x < settingsBounds.center.x)
            scenario.onActivity {
                val minimum = 48 * it.resources.displayMetrics.density
                assertTrue("Back touch target: $backBounds, minimum $minimum",
                    backBounds.width >= minimum && backBounds.height >= minimum)
                assertTrue("Settings touch target: $settingsBounds, minimum $minimum",
                    settingsBounds.width >= minimum && settingsBounds.height >= minimum)
            }
            val tile = compose.onNodeWithText(privacy).performScrollTo().assertIsDisplayed().assertHasClickAction()
            val tileBounds = tile.fetchSemanticsNode().boundsInRoot
            scenario.onActivity {
                val density = it.resources.displayMetrics.density
                assertEquals(85 * density, tileBounds.height, 1f)
                assertEquals(minOf(340 * density, toolbarBounds.width - 32 * density), tileBounds.width, 1f)
            }
            verifyArtwork(scenario, tileBounds)
            scenario.recreate()
            // rememberScrollState must retain the reachable privacy action after recreation.
            compose.onNodeWithText(privacy).assertIsDisplayed()
            compose.onNodeWithContentDescription(detection).assertIsOff()
            compose.onNodeWithText(body).assertExists()
            lateinit var owner: InfoActivityKt
            scenario.onActivity { owner = it }

            val privacyMonitor = instrumentation.addMonitor(PrivacyActivity::class.java.name, null, false)
            try {
                compose.onNodeWithText(privacy).performClick()
                val activity = instrumentation.waitForMonitorWithTimeout(privacyMonitor, 5_000)
                assertNotNull(activity)
                compose.onNodeWithText(privacy).assertIsDisplayed()
                compose.onNodeWithContentDescription(back).performClick()
                awaitStage(owner, Stage.RESUMED)
                compose.onNodeWithText(title).assertIsDisplayed()
            } finally { instrumentation.removeMonitor(privacyMonitor) }

            val settingsMonitor = instrumentation.addMonitor(SettingsPage::class.java.name, null, false)
            try {
                compose.onNodeWithContentDescription(settings).performClick()
                val activity = instrumentation.waitForMonitorWithTimeout(settingsMonitor, 5_000)
                assertNotNull(activity)
                // Settings permission dialogs are outside this slice; simulate a changed detection preference.
                preferences.edit().putBoolean("Mapp", true).commit()
                instrumentation.runOnMainSync { activity!!.finish() }
                awaitStage(owner, Stage.RESUMED)
                compose.onNodeWithContentDescription(detection).assertIsOn().performClick().assertIsOff()
                declineMissingDetectionAccess(scenario)
            } finally { instrumentation.removeMonitor(settingsMonitor) }
            compose.onNodeWithContentDescription(back).performClick()
            awaitStage(owner, Stage.DESTROYED)
        }
        ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
            lateinit var owner: InfoActivityKt
            scenario.onActivity { owner = it }
            pressBackWhenFocused(owner)
            awaitStage(owner, Stage.DESTROYED)
        }
        verifyHomeEntry(title)
    }

    private fun declineMissingDetectionAccess(scenario: ActivityScenario<InfoActivityKt>) {
        val context = instrumentation.targetContext
        // A stale enabled preference without OS access opens a permission prompt.
        // Decline it before sampling artwork or interacting with the underlying screen.
        if (!atlow.chemi.mymada.permissions.NotificationPermission.granted(context) ||
            atlow.chemi.mymada.calls.ListenerAccess.selected(context) == null) {
            atlow.chemi.mymada.awaitDialogAction("dialog-negative")
            compose.waitUntil(5_000) {
                var focused = false
                scenario.onActivity { focused = it.hasWindowFocus() }
                focused
            }
        }
    }

    private fun verifyHomeEntry(title: String) {
        // Avoid the unrelated first-run overlay prompt on this disposable test installation.
        instrumentation.uiAutomation.executeShellCommand(
            "appops set ${instrumentation.targetContext.packageName} SYSTEM_ALERT_WINDOW allow"
        ).use { descriptor -> java.io.FileInputStream(descriptor.fileDescriptor).use { it.readBytes() } }
        val monitor = instrumentation.addMonitor(InfoActivityKt::class.java.name, null, false)
        try {
            ActivityScenario.launch(HomePage::class.java).use { home ->
                lateinit var owner: HomePage
                home.onActivity { owner = it }
                compose.homeDestination(owner.getString(R.string.home_about)).performClick()
                val about = instrumentation.waitForMonitorWithTimeout(monitor, 5_000)
                assertNotNull(about)
                compose.onNodeWithText(title).assertIsDisplayed()
                pressBackWhenFocused(requireNotNull(about))
                awaitStage(owner, Stage.RESUMED)
            }
        } finally { instrumentation.removeMonitor(monitor) }
    }

    private fun pressBackWhenFocused(activity: Activity) {
        compose.waitUntil(5_000) {
            var focused = false
            instrumentation.runOnMainSync { focused = activity.hasWindowFocus() }
            focused
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    }

    private fun awaitStage(activity: Activity, expected: Stage) {
        compose.waitUntil(10_000) {
            var reached = false
            // The monitor supports transitional stages and must be read on main.
            instrumentation.runOnMainSync {
                reached = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity) == expected
            }
            reached
        }
    }

    private fun verifyArtwork(scenario: ActivityScenario<InfoActivityKt>, tile: Rect) {
        val origin = IntArray(2)
        scenario.onActivity { it.findViewById<View>(android.R.id.content).getLocationOnScreen(origin) }
        // Semantics can settle before SurfaceFlinger presents a navigation/scroll frame.
        compose.waitUntil(5_000) {
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            try {
                // Both tiles need visible red artwork, not just a correctly sized text button.
                var redPixels = 0
                for (y in (tile.top.toInt() + origin[1]) until (tile.bottom.toInt() + origin[1])) {
                    for (x in tile.left.toInt() until tile.right.toInt()) {
                        val color = bitmap.getPixel(x, y)
                        if (Color.red(color) > 100 && Color.red(color) > 2 * Color.green(color)
                            && Color.red(color) > 2 * Color.blue(color)) redPixels++
                    }
                }
                // Sample the empty left margin: the published window is gray and radially shaded.
                val upper = bitmap.getPixel(2, bitmap.height / 4)
                val middle = bitmap.getPixel(2, bitmap.height / 2)
                redPixels > tile.width * tile.height * 0.01 && Color.red(upper) < 240 &&
                    kotlin.math.abs(Color.red(upper) - Color.blue(upper)) < 8 &&
                    kotlin.math.abs(Color.red(upper) - Color.red(middle)) > 5
            } finally { bitmap.recycle() }
        }
    }
}
