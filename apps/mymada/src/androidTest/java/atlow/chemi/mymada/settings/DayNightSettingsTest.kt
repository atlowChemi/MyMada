package atlow.chemi.mymada.settings

import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.R
import atlow.chemi.mymada.SettingsPage
import atlow.chemi.mymada.fragments.SettingsAmpm
import atlow.chemi.mymada.helpers.LocalHelper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import org.junit.Rule
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DayNightSettingsTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun hourDialogsOpenAndRestoreWithoutChangingPreferences() {
        val preferences = context.getSharedPreferences("Settings", 0)
        val before = preferences.all.filterKeys { it == "nightStart" || it == "nightEnd" }
        ActivityScenario.launch(SettingsPage::class.java).use { scenario ->
            scenario.onActivity { it.displayFragment(SettingsAmpm(), R.id.ampm) }
            for ((key, default) in listOf("nightStart" to 23, "nightEnd" to 7)) {
                compose.onNodeWithTag(key).performScrollTo().performClick()
                assertHour(preferences.getInt(key, default))
                assertHeadingAboveHour()
                scenario.recreate()
                compose.onNodeWithTag("hour-picker").assertIsDisplayed()
                assertHour(preferences.getInt(key, default))
                compose.onNodeWithTag("hour-cancel").performScrollTo().performClick()
                compose.onNodeWithTag("hour-picker").assertDoesNotExist()
                assertEquals(before, preferences.all.filterKeys { it == "nightStart" || it == "nightEnd" })
            }
        }
    }

    @Test fun hourClockTouchDragAccessibilityAndKeyboard() {
        val preferences = context.getSharedPreferences("Settings", 0)
        for (language in listOf("en", "he")) for (landscape in listOf(false, true)) {
            instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
            preferences.edit().putBoolean("Mapp", false).putInt("nightStart", 23).commit()
            ActivityScenario.launch(SettingsPage::class.java).use { scenario ->
                orient(scenario, landscape)
                scenario.onActivity { it.displayFragment(SettingsAmpm(), R.id.ampm) }
                compose.onNodeWithTag("nightStart").performScrollTo().performClick()
                compose.onNodeWithTag("hour-dial").assertIsDisplayed()
                assertDialSize(landscape)
                assertSharedClockPresentation()
                assertHeadingAboveHour()
                for (hour in 0..23) {
                    tapHour(hour)
                    assertHour(hour)
                    if (hour in listOf(0, 7, 12, 23)) capture("clock-compose-$language-$landscape-$hour")
                }
                for (hour in 0..23) {
                    compose.onNodeWithTag("hour-dial").performTouchInput {
                        swipe(hourPoint((hour + 6) % 24, width.toFloat(), height.toFloat()),
                            hourPoint(hour, width.toFloat(), height.toFloat()), 150)
                    }
                    assertHour(hour)
                }
                for (hour in 0..23) {
                    val node = clockAccessibilityNode()
                    val action = android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS
                    assertTrue("Clock must expose a real adjustable accessibility node", node.actionList.contains(action))
                    assertTrue(node.performAction(action.id, android.os.Bundle().apply {
                        putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, hour.toFloat())
                    }))
                    assertHour(hour)
                }
                compose.onNodeWithTag("hour-dial").performKeyInput { pressKey(Key.DirectionRight) }
                assertHour(0)
                compose.onNodeWithTag("hour-dial").performKeyInput { pressKey(Key.DirectionLeft) }
                assertHour(23)
                compose.onNodeWithTag("hour-dial").performKeyInput { pressKey(Key.One) }
                assertHour(1)
                scenario.recreate()
                compose.onNodeWithTag("hour-dial").performKeyInput { pressKey(Key.Nine) }
                assertHour(19)
                compose.onNodeWithTag("hour-dial").performKeyInput { pressKey(Key.Nine) }
                assertHour(19) // A third digit must not silently start a different hour.
                assertEquals("Draft must not persist", 23, preferences.getInt("nightStart", -1))
                androidx.test.espresso.Espresso.pressBack()
                assertEquals("Back must not save the draft", 23, preferences.getInt("nightStart", -1))
                compose.onNodeWithTag("nightStart").performScrollTo().performClick()
                assertHour(23)
                tapHour(12)
                compose.onNodeWithTag("hour-cancel").performScrollTo().performClick()
                assertEquals(23, preferences.getInt("nightStart", -1))
                compose.onNodeWithTag("nightStart").performScrollTo().performClick()
                tapHour(7)
                // Compose idle does not establish the native dialog's input focus or
                // screen position. Derive the outside tap from its actual window.
                val bounds = android.graphics.Rect()
                compose.waitUntil(5_000) {
                    var ready = false
                    scenario.onActivity { activity ->
                        val decor = activity.supportFragmentManager.fragments
                            .filterIsInstance<SettingsAmpm>().singleOrNull()
                            ?.childFragmentManager?.findFragmentByTag("nightStart")
                            .let { it as? HourPickerDialog }
                            ?.dialog?.window?.decorView
                        if (decor != null && decor.hasWindowFocus() && !decor.isLayoutRequested) {
                            val location = IntArray(2)
                            decor.getLocationOnScreen(location)
                            bounds.set(location[0], location[1],
                                location[0] + decor.width, location[1] + decor.height)
                            ready = bounds.left > 0 && bounds.height() > 0
                        }
                    }
                    ready
                }
                val downTime = android.os.SystemClock.uptimeMillis()
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                    val event = android.view.MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(),
                        action, bounds.left / 2f, bounds.exactCenterY(), 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    // API24 may lose the input target when this gesture dismisses the window.
                    // Assert the resulting dismissal and unchanged preference below.
                    try { instrumentation.uiAutomation.injectInputEvent(event, true) }
                    finally { event.recycle() }
                }
                compose.waitUntil(5_000) {
                    var dismissed = false
                    scenario.onActivity { activity ->
                        dismissed = activity.hasWindowFocus() &&
                            activity.supportFragmentManager.fragments.filterIsInstance<SettingsAmpm>()
                                .single().childFragmentManager.findFragmentByTag("nightStart") == null
                    }
                    dismissed
                }
                compose.onNodeWithTag("hour-picker").assertDoesNotExist()
                assertEquals("Outside dismissal must not save", 23, preferences.getInt("nightStart", -1))
                compose.onNodeWithTag("nightStart").performScrollTo().performClick()
                tapHour(0)
                compose.onNodeWithTag("hour-confirm").performScrollTo().performClick()
                assertEquals(0, preferences.getInt("nightStart", -1))
                compose.onNodeWithTag("nightStart").performScrollTo().performClick()
                compose.onNodeWithTag("hour-dial").performKeyInput {
                    pressKey(Key.One)
                    pressKey(Key.Nine)
                    pressKey(Key.Enter)
                }
                compose.onNodeWithTag("hour-picker").assertDoesNotExist()
                assertEquals(19, preferences.getInt("nightStart", -1))
            }
        }
    }

    private fun clockAccessibilityNode(): android.view.accessibility.AccessibilityNodeInfo {
        compose.waitForIdle()
        fun find(node: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
            if (node.rangeInfo?.max == 23f) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it)?.let { found -> return found } }
            return null
        }
        return requireNotNull(find(instrumentation.uiAutomation.rootInActiveWindow)) { "No accessible hour slider" }
    }

    @Test fun largeTextHourClockKeepsActionsAndDraftReachable() {
        val scale = context.resources.configuration.fontScale
        fun font(value: Float) {
            instrumentation.uiAutomation.executeShellCommand("settings put system font_scale $value").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
            compose.waitUntil(5_000) { context.resources.configuration.fontScale == value }
        }
        try {
            font(2f)
            for (language in listOf("en", "he")) for (landscape in listOf(false, true)) {
                instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
                val preferences = context.getSharedPreferences("Settings", 0)
                preferences.edit().putBoolean("Mapp", false).remove("nightEnd").commit()
                ActivityScenario.launch(SettingsPage::class.java).use { scenario ->
                    orient(scenario, landscape)
                    scenario.onActivity { it.displayFragment(SettingsAmpm(), R.id.ampm) }
                    compose.onNodeWithTag("nightEnd").performScrollTo().performClick()
                    assertHour(7)
                    compose.onNodeWithTag("hour-dial").performScrollTo()
                    assertDialSize(landscape)
                    tapHour(12)
                    scenario.recreate()
                    assertHour(12)
                    compose.onNodeWithTag("hour-confirm").performScrollTo().assertIsDisplayed()
                    assertSharedClockPresentation()
                    capture("clock-compose-large-$language-$landscape")
                    compose.onNodeWithTag("hour-confirm").performClick()
                    assertEquals(12, preferences.getInt("nightEnd", -1))
                    // Finish the stop transition before API24's finish-after-visible teardown.
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                }
            }
        } finally {
            font(scale)
        }
    }

    private fun hourPoint(hour: Int, width: Float, height: Float): Offset {
        // Independent VERSION_2 oracle: 1..12 outside, 00/13..23 inside.
        val radius = minOf(width, height) / 2f * .85f * if (hour == 0 || hour > 12) .60f else .83f
        val angle = hour % 12 * Math.PI / 6
        return Offset(width / 2f + radius * kotlin.math.sin(angle).toFloat(),
            height / 2f - radius * kotlin.math.cos(angle).toFloat())
    }

    private fun orient(scenario: ActivityScenario<SettingsPage>, landscape: Boolean) {
        scenario.onActivity {
            it.requestedOrientation = if (landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(5_000) {
            var ready = false
            scenario.onActivity {
                val decor = it.window.decorView
                ready = (decor.width > decor.height) == landscape &&
                    it.resources.configuration.orientation == if (landscape)
                        android.content.res.Configuration.ORIENTATION_LANDSCAPE else android.content.res.Configuration.ORIENTATION_PORTRAIT
            }
            ready
        }
    }

    private fun tapHour(hour: Int) = compose.onNodeWithTag("hour-dial").performTouchInput {
        click(hourPoint(hour, width.toFloat(), height.toFloat()))
    }

    private fun assertDialSize(landscape: Boolean) {
        val size = (if (landscape) 220 else 270).dp
        compose.onNodeWithTag("hour-dial").assertWidthIsEqualTo(size).assertHeightIsEqualTo(size)
    }

    private fun assertHour(hour: Int) {
        compose.onNodeWithTag("hour-dial").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.ProgressBarRangeInfo, androidx.compose.ui.semantics.ProgressBarRangeInfo(hour.toFloat(), 0f..23f, 22)))
        compose.onNodeWithTag("hour-value").assertTextEquals("%02d".format(hour))
    }

    private fun assertHeadingAboveHour() {
        val heading = compose.onNodeWithTag("hour-title").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val value = compose.onNodeWithTag("hour-value").fetchSemanticsNode().boundsInRoot
        assertTrue("Title must sit above the hour display in both orientations", heading.bottom <= value.top)
    }

    private fun assertSharedClockPresentation() {
        for (tag in listOf("hour-title", "hour-value", "hour-cancel", "hour-confirm")) {
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithTag(tag).performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(atlow.chemi.mymada.ui.AppFont, layouts.single().layoutInput.style.fontFamily)
        }
        for (tag in listOf("hour-cancel", "hour-confirm")) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp).assertHasClickAction()
        }
    }

    @Test fun modeTitleUsesSharedPresentationInBothLanguages() {
        instrumentation.uiAutomation.executeShellCommand("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        for (language in listOf("en", "he")) {
            instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
            context.getSharedPreferences("Settings", 0).edit().putBoolean("Mapp", false)
                .putInt("sleepDay", 0).putInt("sleepNight", 0).putInt("sleep", 0).commit()
            ActivityScenario.launch(SettingsPage::class.java).use { scenario ->
                scenario.onActivity { it.displayFragment(SettingsAmpm(), R.id.ampm) }
                compose.onNodeWithTag("sleepDay").performScrollTo().performClick()
                compose.onNodeWithTag("mode-0").assertIsDisplayed()
                assertModeTitle(scenario, language)
                capture("mode-native-title-$language")
                compose.onNodeWithTag("dialog-cancel").assertIsDisplayed().performClick()
            }
        }
    }

    private fun assertModeTitle(scenario: ActivityScenario<SettingsPage>, language: String) {
        var title = ""
        scenario.onActivity { title = it.getString(R.string.notifDay) }
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("settings-dialog"))).assertIsDisplayed()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(1, results.size)
        with(results.single()) {
            assertEquals(atlow.chemi.mymada.ui.AppFont, layoutInput.style.fontFamily)
            assertEquals(20f, layoutInput.style.fontSize.value, 0f)
            assertEquals(22f, layoutInput.style.lineHeight.value, 0f)
            assertFalse("Shared title must not clip in $language: size=$size " +
                "paragraph=${multiParagraph.width}x${multiParagraph.height} " +
                "constraints=${layoutInput.constraints} lines=$lineCount", hasVisualOverflow)
        }
    }

    @Test fun allNineModeCombinationsPreserveReceiverEncodingInEitherEditOrder() {
        val preferences = context.getSharedPreferences("day-night-test", 0)
        for (day in 0..2) for (night in 0..2) {
            preferences.edit().clear().commit()
            DayNightSettings.setMode(preferences, false, day)
            DayNightSettings.setMode(preferences, true, night)
            assertEquals(day * 3 + night, preferences.getInt("sleep", -1))
            preferences.edit().clear().commit()
            DayNightSettings.setMode(preferences, true, night)
            DayNightSettings.setMode(preferences, false, day)
            assertEquals(day * 3 + night, preferences.getInt("sleep", -1))
            assertEquals(day, preferences.getInt("sleepDay", -1))
            assertEquals(night, preferences.getInt("sleepNight", -1))
        }
    }

    @Test fun bilingualModeAndHourDialogsRestoreTheirDestinationAndSelection() {
        val preferences = context.getSharedPreferences("Settings", 0)
        instrumentation.uiAutomation.executeShellCommand("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        val rounds = InstrumentationRegistry.getArguments().getString("rounds")?.toInt() ?: 1
        for (round in 1..rounds) for (language in listOf("en", "he")) {
            android.util.Log.i("DayNightDiagnosis", "round=$round language=$language")
            instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
            preferences.edit().putInt("sleepDay", 0).putInt("sleepNight", 0).putInt("sleep", 0)
                .putInt("nightStart", 23).putInt("nightEnd", 7).putBoolean("Mapp", false).commit()
            ActivityScenario.launch(SettingsPage::class.java).use { scenario ->
                var choices = emptyArray<String>()
                scenario.onActivity {
                    choices = it.resources.getStringArray(R.array.ampm)
                    it.displayFragment(SettingsAmpm(), R.id.ampm)
                }
                compose.onNodeWithTag("sleepDay").assertIsDisplayed()
                capture("settings-day-night-$language")
                compose.onNodeWithTag("sleepDay").performScrollTo().performClick()
                compose.onNodeWithTag("mode-0").assertIsDisplayed()
                capture("settings-day-mode-$language")
                assertModeTitle(scenario, language)
                compose.onNodeWithTag("dialog-cancel").assertIsDisplayed()
                scenario.recreate()
                compose.onNodeWithTag("mode-1").performScrollTo().performClick()
                compose.onNodeWithTag("sleepDay").assertTextContains(choices[1])
                assertEquals(3, preferences.getInt("sleep", -1))
                // API37's disappearing system Dim Layer can drop this injected tap as
                // "untrusted". Run instrumentation with --no-window-animation; keep
                // click→recreate adjacent so this still checks dialog restoration.
                compose.onNodeWithTag("sleepNight").performScrollTo().performClick()
                scenario.recreate()
                compose.onNodeWithTag("mode-2").performScrollTo().performClick()
                compose.onNodeWithTag("sleepNight").assertTextContains(choices[2])
                assertEquals(5, preferences.getInt("sleep", -1))
                for (key in listOf("nightStart", "nightEnd")) {
                    compose.onNodeWithTag(key).performScrollTo().performClick()
                    compose.onNodeWithTag("hour-confirm").assertIsDisplayed()
                    if (key == "nightStart") capture("settings-time-picker-$language")
                    tapHour(19)
                    scenario.recreate()
                    assertHour(19)
                    // Use the actual picker confirmation callback after recreation, not the parent method.
                    compose.onNodeWithTag("hour-confirm").performClick()
                    assertEquals(19, preferences.getInt(key, -1))
                }
                scenario.recreate()
                compose.onNodeWithTag("sleepNight").assertTextContains(choices[2])
            }
        }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(context.filesDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
