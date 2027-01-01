package atlow.chemi.mymada.home

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog as composeDialog
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import atlow.chemi.mymada.Experience
import atlow.chemi.mymada.HomePage
import atlow.chemi.mymada.InfoActivityKt
import atlow.chemi.mymada.PrivacyActivity
import atlow.chemi.mymada.R
import atlow.chemi.mymada.SettingsPage
import atlow.chemi.mymada.TestShell.shell
import atlow.chemi.mymada.UtillitiesAndTools
import atlow.chemi.mymada.helpers.rateUs
import atlow.chemi.mymada.integrations.SdkAnalytics
import atlow.chemi.mymada.lockPage
import atlow.chemi.mymada.waitForShellDrawer
import atlow.chemi.mymada.waitForShellCondition
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Requires a disposable emulator with IPv4/IPv6 OUTPUT blocked before app startup. */
class HomeScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val preferences = context.getSharedPreferences("Settings", 0)

    @Test fun splashKeepsLauncherAndShowsFinishedStencilWithoutAnimation() {
        assertEquals(R.mipmap.ic_launcher, context.applicationInfo.icon)
        for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val config = Configuration(context.resources.configuration)
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            val themed = context.createConfigurationContext(config)
            val ink = themed.getColor(R.color.launch_ink)
            val surface = themed.getColor(R.color.launch_surface)
            assertNotEquals(ink, surface)
            for (id in listOf(R.drawable.launch_mark, R.drawable.launch_pulse)) {
                val mark = requireNotNull(themed.getDrawable(id))
                val bitmap = Bitmap.createBitmap(348, 348, Bitmap.Config.ARGB_8888)
                mark.setBounds(0, 0, bitmap.width, bitmap.height)
                mark.draw(android.graphics.Canvas(bitmap))
                java.io.File(context.filesDir, "responder-launch-$night-$id.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                fun pixel(x: Int, y: Int) = bitmap.getPixel(2 * (37 + x), 2 * (37 + y))
                assertEquals(ink, pixel(50, 12))
                assertEquals(ink, pixel(50, 36))
                assertEquals(surface, pixel(30, 51))
                assertEquals(surface, pixel(50, 22))
                assertEquals(surface, pixel(50, 78))
                for (x in listOf(25, 75)) for (y in listOf(36, 64)) assertEquals(surface, pixel(x, y))
            }
        }
    }

    @Test fun ratingActionsRestoreAndPreserveOptOutPolicy() {
        val prefs = context.getSharedPreferences("rate_app", 0)
        val original = prefs.all
        val originalLog = SdkAnalytics.eventSink
        val events = mutableListOf<Pair<String, String?>>()
        val monitor = instrumentation.addMonitor(
            android.content.IntentFilter(android.content.Intent.ACTION_VIEW).apply { addDataScheme("market") },
            android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null), true)
        try {
            SdkAnalytics.eventSink = { _, name, params ->
                val action = params.getString("action")
                assertEquals(if (action == null) emptySet<String>() else setOf("action"), params.keySet())
                events += name to action
                error("Simulate analytics failure after recording")
            }
            ActivityScenario.launch(InfoActivityKt::class.java).use { scenario ->
                prefs.edit().putBoolean("dontshowagain", false).putLong("launch_count", 4)
                    .putLong("date_first_launch", System.currentTimeMillis()).commit()
                scenario.onActivity {
                    rateUs.app_launched(it)
                    it.supportFragmentManager.executePendingTransactions()
                    assertNull(it.supportFragmentManager.findFragmentByTag("rate-app"))
                }
                assertTrue(events.isEmpty())
                for ((action, outcome) in listOf("dialog-neutral" to "later", "dialog-negative" to "never",
                    "dialog-positive" to "store_opened", "dialog-positive" to "store_unavailable")) {
                    prefs.edit().putBoolean("dontshowagain", false).putLong("date_first_launch", 1L).commit()
                    scenario.onActivity {
                        rateUs.app_launched(it)
                        it.supportFragmentManager.executePendingTransactions()
                    }
                    assertEquals(listOf("rating_prompt_shown" to null), events)
                    scenario.recreate()
                    scenario.onActivity {
                        val dialog = it.supportFragmentManager.findFragmentByTag("rate-app") as rateUs.RatingDialog
                        if (outcome == "store_unavailable") {
                            dialog.openStore = { throw android.content.ActivityNotFoundException() }
                        }
                    }
                    atlow.chemi.mymada.awaitDialogAction(action)
                    instrumentation.waitForIdleSync()
                    assertEquals(listOf("rating_prompt_shown" to null, "rating_prompt_action" to outcome), events)
                    events.clear()
                    assertEquals(action != "dialog-neutral", prefs.getBoolean("dontshowagain", false))
                }
                assertEquals("Only Rate opens the market", 1, monitor.hits)
            }
        } finally {
            SdkAnalytics.eventSink = originalLog
            instrumentation.removeMonitor(monitor)
            prefs.edit().apply {
                for (key in listOf("dontshowagain", "launch_count", "date_first_launch")) {
                    when (val value = original[key]) {
                        is Boolean -> putBoolean(key, value)
                        is Long -> putLong(key, value)
                        else -> remove(key)
                    }
                }
            }.commit()
        }
    }

    private fun withHomeScenario(block: (ActivityScenario<HomePage>) -> Unit) {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        var owner: HomePage? = null
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is HomePage && stage == Stage.PRE_ON_CREATE) owner = activity
        }
        instrumentation.runOnMainSync { monitor.addLifecycleCallback(callback) }
        var scenario: ActivityScenario<HomePage>? = null
        try {
            val launched = ActivityScenario.launch(HomePage::class.java)
            scenario = launched
            block(launched)
        } finally {
            try {
                // Finish the current owner before close() launches AndroidX's EmptyActivity.
                instrumentation.runOnMainSync { owner?.takeUnless { it.isDestroyed }?.finish() }
                compose.waitUntil(10_000) {
                    var destroyed = false
                    instrumentation.runOnMainSync {
                        destroyed = owner?.let { monitor.getLifecycleStageOf(it) == Stage.DESTROYED } ?: true
                    }
                    destroyed
                }
                scenario?.close()
            } finally {
                instrumentation.runOnMainSync { monitor.removeLifecycleCallback(callback) }
            }
        }
    }

    private fun prepare(language: String, scale: Float = 1f) {
        shell("settings put system font_scale $scale")
        // API 24 restarts its launcher on font changes; let that transition finish before launching Home.
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
        shell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        }
        instrumentation.runOnMainSync {
            atlow.chemi.mymada.helpers.LocalHelper.setLocale(context, language)
        }
        preferences.edit().putString("lng", language).putBoolean("oldU", true)
            .putBoolean("privacy", true).putBoolean("Mapp", false)
            .putBoolean("WasLangChanged", false).putBoolean("realM", false)
            .putStringSet("Tools", setOf("metro", "oxy")).commit()
        context.getSharedPreferences("rate_app", 0).edit().putBoolean("dontshowagain", true).commit()
        instrumentation.waitForIdleSync()
    }

    private val originalFontScale = android.provider.Settings.System.getFloat(
        context.contentResolver, android.provider.Settings.System.FONT_SCALE, 1f)

    @After fun restoreFontScale() {
        shell("settings put system font_scale $originalFontScale")
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
    }

    @Test fun englishNavigationBackAndRecreation() = verifyHome("en", 1f)

    @Test fun debugTitlePickerSwitchesAndClearsLocalOverride() {
        prepare("en")
        val prefs = context.getSharedPreferences("responder_rollout", 0)
        val original = prefs.all
        try {
            prefs.edit().clear().apply()
            withHomeScenario { scenario ->
                fun select(label: Int, expected: Experience) {
                    waitForHomeFocus(scenario)
                    lateinit var choice: String
                    scenario.onActivity {
                        choice = it.getString(label)
                    }
                    compose.onNodeWithTag("homeTitle").performClick()
                    onView(withText(choice)).inRoot(isDialog()).perform(click())
                    scenario.onActivity { assertEquals(expected, it.assignment) }
                    if (expected == Experience.Legacy) compose.onNodeWithTag("homeCards").assertIsDisplayed()
                    else compose.onNodeWithTag("fixedAd").assertIsDisplayed()
                }
                select(R.string.debug_redesign, Experience.Redesign)
                scenario.recreate()
                scenario.onActivity { assertEquals(Experience.Redesign, it.assignment) }
                select(R.string.debug_existing, Experience.Legacy)
                select(R.string.debug_emergency, Experience.RedesignWithEmergency)
                select(R.string.debug_auto, Experience.Legacy)
                assertFalse(prefs.contains("debug_override"))
            }
        } finally {
            val editor = prefs.edit().clear()
            original.forEach { (key, value) -> editor.putString(key, value as String) }
            editor.apply()
        }
    }

    @Test fun redesignedHomeKeepsShortcutsSeparateFromLegacyToolsAndOpensOxygenDirectly() {
        prepare("he", 1.3f)
        val rollout = context.getSharedPreferences("responder_rollout", 0)
        val original = rollout.all
        val saved = preferences.getString("home_shortcuts", null)
        try {
            rollout.edit().clear().putString("debug_override", "Redesign").apply()
            preferences.edit().remove("home_shortcuts").apply()
            withHomeScenario { scenario ->
                val strings = atlow.chemi.mymada.helpers.LocalHelper.onAttach(context)
                fun text(id: Int) = compose.onNodeWithText(strings.getString(id))
                fun capture(name: String) {
                    compose.waitForIdle()
                    val image = instrumentation.uiAutomation.takeScreenshot()
                    java.io.File(context.filesDir, "responder-$name.png").outputStream().use {
                        image.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                    image.recycle()
                }
                waitForHomeFocus(scenario)
                capture("home")
                val ad = compose.onNodeWithTag("fixedAd").fetchSemanticsNode().boundsInRoot
                text(R.string.home_simulate).performScrollTo().assertIsNotEnabled()
                val simulator = compose.onNodeWithTag("homeSimulator").fetchSemanticsNode().boundsInRoot
                for (tag in listOf("simulator-icon", "simulator-label")) {
                    val child = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                    assertEquals(tag, simulator.center.y, child.center.y, 1f)
                }
                assertEquals(ad, compose.onNodeWithTag("fixedAd").fetchSemanticsNode().boundsInRoot)
                visit(UtillitiesAndTools::class.java, { text(R.string.button_g).performScrollTo().performClick() }) {
                    assertEquals(R.id.oxygenCalc, it.intent.getIntExtra("homeTool", 0))
                    compose.waitUntil(5_000) {
                        var opened = false
                        instrumentation.runOnMainSync {
                            val host = it as UtillitiesAndTools
                            opened = host.supportFragmentManager.findFragmentById(R.id.frame) is atlow.chemi.mymada.fragments.OxyCalc
                        }
                        opened
                    }
                }
                waitForHomeFocus(scenario)
                text(R.string.edit).performScrollTo().performClick()
                capture("shortcuts")
                val save = text(R.string.save).assertHeightIsAtLeast(54.dp).fetchSemanticsNode().boundsInRoot
                val cancel = text(R.string.ret).fetchSemanticsNode().boundsInRoot
                assertEquals(save.width, cancel.width, 1f)
                assertTrue(save.bottom <= cancel.top)
                compose.onNode(hasText(strings.getString(R.string.button_c)) and hasAnyAncestor(composeDialog()))
                    .performScrollTo().performClick()
                text(R.string.save).assertIsNotEnabled()
                text(R.string.button_e).performScrollTo().performClick()
                text(R.string.save).performClick()
                scenario.recreate()
                waitForHomeFocus(scenario)
                text(R.string.button_e).performScrollTo().assertIsDisplayed()
                assertEquals(setOf("metro", "oxy"), preferences.getStringSet("Tools", null))
                text(R.string.tools_tab).performClick()
                capture("tools")
                text(R.string.button_dict).performScrollTo().assertHasClickAction()
                text(R.string.more_tab).performClick()
                text(R.string.home_contact).assertHasClickAction()
                text(R.string.home_tab).performClick()
                compose.onNodeWithTag("fixedAd").assertIsDisplayed()
            }
        } finally {
            preferences.edit().putString("home_shortcuts", saved).apply()
            val editor = rollout.edit().clear()
            original.forEach { (key, value) -> editor.putString(key, value as String) }
            editor.apply()
        }
    }

    @Test fun killSwitchAppliesOnFreshHomeWithoutReplacingRestoredFlow() {
        prepare("en")
        val prefs = context.getSharedPreferences("responder_rollout", 0)
        val original = prefs.all
        try {
            prefs.edit().clear().putString("responder_redesign_enabled", "true").apply()
            withHomeScenario { scenario ->
                scenario.onActivity { assertEquals(Experience.Redesign, it.assignment) }
                prefs.edit().putString("responder_redesign_kill_switch", "true").apply()
                scenario.recreate()
                scenario.onActivity { assertEquals(Experience.Redesign, it.assignment) }
            }
            withHomeScenario { scenario ->
                scenario.onActivity { assertEquals(Experience.Legacy, it.assignment) }
            }
        } finally {
            val editor = prefs.edit().clear()
            original.forEach { (key, value) -> editor.putString(key, value as String) }
            editor.apply()
        }
    }

    @Test fun detectionIconTracksAsynchronousPreferenceChangesWithoutNavigation() {
        prepare("en")
        withHomeScenario { scenario ->
            var label = ""
            scenario.onActivity { label = it.getString(R.string.pref_title_enable) }
            val detection = compose.onNodeWithContentDescription(label)
            detection.assertIsOff()
            // The permission fragment completes after the click handler has returned.
            // Update its persisted result while Home stays resumed, without a menu click.
            scenario.onActivity { preferences.edit().putBoolean("Mapp", true).apply() }
            detection.assertIsOn()
            scenario.onActivity { preferences.edit().putBoolean("Mapp", false).apply() }
            detection.assertIsOff()
            scenario.moveToState(Lifecycle.State.CREATED)
            preferences.edit().putBoolean("Mapp", true).commit()
            scenario.moveToState(Lifecycle.State.RESUMED)
            detection.assertIsOn()
            scenario.recreate()
            detection.assertIsOn()
            scenario.onActivity { preferences.edit().putBoolean("Mapp", false).apply() }
            detection.assertIsOff()
        }
    }

    @Test fun homePromptActionsKeepSharedMinimumAfterRecreationAndFontScaling() {
        for ((language, scale) in listOf("en" to 1f, "he" to 1.5f)) {
            prepare(language, scale)
            withHomeScenario { scenario ->
                for (kind in listOf("privacy", "test", "contact")) {
                    scenario.onActivity { activity ->
                        if (kind == "privacy") HomePrompt.show(activity, R.string.privacyMsg, 0,
                            R.string.title_activity_privacy, android.content.Intent(activity, PrivacyActivity::class.java), false, 0)
                        else HomeActions.ActionPrompt.show(activity, kind)
                        activity.supportFragmentManager.executePendingTransactions()
                    }
                    repeat(2) { pass ->
                        if (pass == 1) scenario.recreate()
                        waitForPromptFocus(scenario)
                        scenario.onActivity { activity ->
                            val alert = activity.supportFragmentManager.fragments
                                .filterIsInstance<androidx.fragment.app.DialogFragment>().single()
                                .requireDialog()
                            assertEquals(scale, alert.context.resources.configuration.fontScale, .01f)
                        }
                        for (tag in listOf("dialog-positive", "dialog-negative")) {
                            compose.onNodeWithTag(tag).assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
                        }
                    }
                    // Dismiss without navigating or emitting a test call; callbacks/order remain covered above.
                    scenario.onActivity { activity ->
                        activity.supportFragmentManager.fragments
                            .filterIsInstance<androidx.fragment.app.DialogFragment>().single().dismiss()
                        activity.supportFragmentManager.executePendingTransactions()
                    }
                    waitForHomeFocus(scenario)
                }
            }
        }
    }
    @Test fun hebrewRtlLargeTextNavigationBackAndRecreation() = verifyHome("he", 1.5f)

    @Test fun testAndContactPromptsRestoreTheirActionsAcrossRecreation() {
        for (language in listOf("en", "he")) {
            prepare(language)
            withHomeScenario { scenario ->
                val labels = mutableMapOf<Int, String>()
                scenario.onActivity { activity ->
                    listOf(R.string.home_test_call, R.string.TestCallMsg, R.string.home_contact,
                        R.string.plsNoteCon).forEach { labels[it] = activity.getString(it) }
                }
                for ((action, message) in listOf(R.string.home_test_call to R.string.TestCallMsg,
                    R.string.home_contact to R.string.plsNoteCon)) {
                    compose.homeDestination(labels.getValue(action)).performClick()
                    scenario.recreate()
                    compose.onNodeWithText(labels.getValue(message)).assertIsDisplayed()
                    waitForPromptFocus(scenario)
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    waitForHomeFocus(scenario)
                }
            }
        }
    }

    @Test fun repeatedTestCallThenContactDialogTargetsFocusedWindow() {
        for (language in listOf("en", "he")) {
            prepare(language)
            withHomeScenario { scenario ->
                val labels = mutableMapOf<Int, String>()
                scenario.onActivity { activity ->
                    listOf(R.string.home_test_call, R.string.TestCallMsg, R.string.home_contact,
                        R.string.plsNoteCon).forEach { labels[it] = activity.getString(it) }
                }
                repeat(20) { round ->
                    for ((action, message) in listOf(R.string.home_test_call to R.string.TestCallMsg,
                        R.string.home_contact to R.string.plsNoteCon)) {
                        compose.homeDestination(labels.getValue(action)).performClick()
                        compose.onNodeWithText(labels.getValue(message)).assertIsDisplayed()
                        waitForPromptFocus(scenario)
                        scenario.onActivity { activity ->
                            val view = activity.supportFragmentManager.fragments.filterIsInstance<HomeActions.ActionPrompt>()
                                .single().requireDialog().window!!.decorView
                            val params = view.layoutParams as android.view.WindowManager.LayoutParams
                            assertTrue(view.hasWindowFocus())
                            assertEquals(android.view.WindowManager.LayoutParams.TYPE_APPLICATION, params.type)
                        }
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                        waitForHomeFocus(scenario)
                    }
                    if (round % 5 == 4) scenario.recreate()
                }
            }
        }
    }

    private fun verifyHome(language: String, scale: Float) {
        prepare(language, scale)
        withHomeScenario { scenario ->
            compose.waitForIdle()
            val labels = mutableMapOf<Int, String>()
            var topInset = 0
            var bottomLimit = 0
            scenario.onActivity { activity ->
                assertEquals("atlow.chemi.mymada.HomePage", activity.componentName.className)
                assertEquals(if (language == "he") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR,
                    activity.resources.configuration.layoutDirection)
                assertEquals(scale, activity.resources.configuration.fontScale, 0.01f)
                listOf(R.string.app_name, R.string.home_tools,
                    R.string.home_reports, R.string.home_test_call, R.string.home_contact,
                    R.string.home_about, R.string.action_settings, R.string.pref_title_enable,
                    R.string.TestCallMsg, R.string.plsNoteCon).forEach { labels[it] = activity.getString(it) }
                val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)!!
                    .getInsets(WindowInsetsCompat.Type.systemBars())
                topInset = insets.top
                bottomLimit = activity.window.decorView.height - insets.bottom
            }
            val settings = compose.onNodeWithContentDescription(labels.getValue(R.string.action_settings))
            val detection = compose.onNodeWithContentDescription(labels.getValue(R.string.pref_title_enable))
            compose.onNodeWithTag("homeBanner").assertIsDisplayed().assertHeightIsEqualTo(50.dp)
            val banner = compose.onNodeWithTag("homeBanner").fetchSemanticsNode().boundsInWindow
            // Approved offline policy, intentionally different from production12822 on API24.
            // Run with external IPv4/IPv6 traffic rejected; never accept navy based on ad height.
            compose.waitUntil(5_000) {
                val bitmap = instrumentation.uiAutomation.takeScreenshot()
                try {
                    listOf(0.1f, 0.5f, 0.9f).all { fraction ->
                        val color = bitmap.getPixel((banner.left + banner.width * fraction).toInt(), banner.center.y.toInt())
                        android.graphics.Color.red(color) > 100 &&
                            kotlin.math.abs(android.graphics.Color.blue(color) - android.graphics.Color.red(color)) < 5
                    }
                } finally { bitmap.recycle() }
            }
            detection.assertIsOff()
            assertEquals(language == "en", detection.fetchSemanticsNode().boundsInRoot.center.x <
                settings.fetchSemanticsNode().boundsInRoot.center.x)
            assertTrue(settings.fetchSemanticsNode().boundsInRoot.top >= topInset)

            // A stale enabled preference without listener access requests permission;
            // decline that request here instead of leaving it beneath later dialogs.
            scenario.moveToState(Lifecycle.State.CREATED)
            preferences.edit().putBoolean("Mapp", true).commit()
            scenario.moveToState(Lifecycle.State.RESUMED)
            detection.assertIsOn().performClick().assertIsOff()
            if (atlow.chemi.mymada.calls.ListenerAccess.selected(context) == null) {
                waitForPromptFocus(scenario)
                compose.onNodeWithTag("dialog-negative").assertTextEquals(
                    atlow.chemi.mymada.helpers.LocalHelper.onAttach(context).getString(R.string.dialog_no)).performClick()
                waitForHomeFocus(scenario)
            }
            assertFalse(preferences.getBoolean("Mapp", true))

            for (id in listOf(R.string.home_tools, R.string.home_reports,
                R.string.home_test_call, R.string.home_contact, R.string.home_about)) {
                val node = compose.homeDestination(labels.getValue(id))
                try {
                    node.assertIsDisplayed()
                } catch (failure: AssertionError) {
                    var window = ""
                    instrumentation.runOnMainSync {
                        val resumed = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                        window = resumed.joinToString { "${it.javaClass.simpleName}:focus=${it.hasWindowFocus()}" }
                    }
                    throw AssertionError("Home scroll $language/$scale id=$id: " +
                        "bounds=${node.fetchSemanticsNode().boundsInWindow}, bottomLimit=$bottomLimit, " +
                        "scenario=${scenario.state}, resumed=[$window]", failure)
                }
                assertTrue(node.fetchSemanticsNode().boundsInRoot.bottom <= bottomLimit)
            }
            scenario.recreate()
            compose.onNodeWithText(labels.getValue(R.string.home_about)).assertIsDisplayed()
            detection.assertIsOff()

            visit(UtillitiesAndTools::class.java, {
                compose.homeDestination(labels.getValue(R.string.home_tools)).performClick()
            }) {
                compose.onNodeWithTag("shell-navigation").performClick()
                compose.waitForShellDrawer(open = true)
                compose.onNodeWithTag("shell-destination-${R.id.oxygenCalc}").assertExists()
                compose.onNodeWithTag("shell-destination-${R.id.apgarCalc}").assertDoesNotExist()
                compose.onNodeWithTag("shell-destination-${R.id.metronome}").assertIsSelected()
                compose.onNodeWithTag("shell-navigation").performClick()
                compose.waitForShellDrawer(open = false)
            }
            visit(SettingsPage::class.java, { settings.performClick() })
            if (InstrumentationRegistry.getArguments().getString("dumpHeap") == "true") {
                android.os.Debug.dumpHprofData(java.io.File(context.filesDir, "home-$language-before-about.hprof").path)
            }
            visit(InfoActivityKt::class.java, {
                compose.homeDestination(labels.getValue(R.string.home_about)).performClick()
            })
            compose.homeDestination(labels.getValue(R.string.home_reports)).performClick()
            visit(lockPage::class.java, {
                // A native destination can pause the Compose owner before Espresso's
                // post-click idle wait completes. Invoke the real dialog button on main.
                waitForPromptFocus(scenario)
                compose.onNodeWithTag("dialog-positive").assertTextEquals(
                    atlow.chemi.mymada.helpers.LocalHelper.onAttach(context).getString(R.string.debug_lock))
                atlow.chemi.mymada.awaitDialogAction("dialog-positive")
            })
            assertFalse(preferences.getBoolean("realM", true))
            compose.homeDestination(labels.getValue(R.string.home_test_call)).performClick()
            compose.onNodeWithText(labels.getValue(R.string.TestCallMsg)).assertIsDisplayed()
            waitForPromptFocus(scenario)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitForHomeFocus(scenario)
            compose.homeDestination(labels.getValue(R.string.home_contact)).performClick()
            compose.onNodeWithText(labels.getValue(R.string.plsNoteCon)).assertIsDisplayed()
            waitForPromptFocus(scenario)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithText(labels.getValue(R.string.app_name)).assertIsDisplayed()
            assertEquals(setOf("metro", "oxy"), preferences.getStringSet("Tools", emptySet()))
            waitForHomeFocus(scenario)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(5_000) { scenario.state != Lifecycle.State.RESUMED }
        }
    }

    private fun waitForHomeFocus(scenario: ActivityScenario<HomePage>) {
        compose.waitForShellCondition("home-focus") {
            var focused = false
            scenario.onActivity { focused = it.hasWindowFocus() }
            focused
        }
    }

    private fun waitForPromptFocus(scenario: ActivityScenario<HomePage>) {
        compose.waitForShellCondition("home-prompt-focus") {
            var focused = false
            scenario.onActivity { activity ->
                focused = activity.supportFragmentManager.fragments
                    .filterIsInstance<androidx.fragment.app.DialogFragment>()
                    .any { it.dialog?.window?.decorView?.hasWindowFocus() == true }
            }
            focused
        }
    }

    private fun visit(destination: Class<out Activity>, click: () -> Unit, verify: (Activity) -> Unit = {}) {
        val monitor = instrumentation.addMonitor(destination.name, null, false)
        try {
            click()
            val activity = instrumentation.waitForMonitorWithTimeout(monitor, 5_000)
            assertNotNull("Navigation to ${destination.simpleName}", activity)
            compose.waitUntil(5_000) {
                var focused = false
                instrumentation.runOnMainSync { focused = activity!!.hasWindowFocus() }
                focused
            }
            verify(activity!!)
            compose.waitUntil(5_000) {
                var focused = false
                instrumentation.runOnMainSync { focused = activity.hasWindowFocus() }
                focused
            }
            // Use the destination's actual back behavior, rather than finishing it from the test.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            // API24 can spend five seconds resuming Home before destroying About.
            // Match withHomeScenario's cleanup bound and read lifecycle state on main.
            compose.waitUntil(10_000) {
                var destroyed = false
                instrumentation.runOnMainSync { destroyed = activity.isDestroyed }
                destroyed
            }
            compose.waitForIdle()
        } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test fun onboardingPromptRestoresOnceAndStaysDismissedAcrossRecreation() {
        for (language in listOf("en", "he")) {
            prepare(language)
            preferences.edit().putBoolean("oldU", false).commit()
            withHomeScenario { scenario ->
                var message = ""
                var cancel = ""
                scenario.onActivity {
                    message = it.getString(R.string.newSettings)
                    cancel = it.getString(R.string.dialog_no)
                }
                scenario.recreate()
                compose.waitUntil(5_000) {
                    var focused = false
                    scenario.onActivity {
                        focused = it.supportFragmentManager.fragments.filterIsInstance<HomePrompt>()
                            .singleOrNull()?.dialog?.window?.decorView?.hasWindowFocus() == true
                    }
                    focused
                }
                compose.onNodeWithText(message).assertIsDisplayed()
                scenario.onActivity {
                    assertEquals(1, it.supportFragmentManager.fragments.filterIsInstance<HomePrompt>().size)
                }
                compose.onNodeWithTag("dialog-negative").assertTextEquals(cancel).performClick()
                scenario.recreate()
                compose.onNodeWithText(message).assertDoesNotExist()
            }
        }
    }

    @Test fun multiplePromptsRestoreInOrderUsingTheNewLocale() {
        prepare("en")
        preferences.edit().putBoolean("oldU", false).commit()
        withHomeScenario { scenario ->
            // Home can show onboarding and channel-importance prompts in one creation.
            // Exercise both saved dialogs without enabling a detection service or modifying OS channels.
            scenario.onActivity {
                HomePrompt.show(it, R.string.importanceMsg, 0, R.string.importance,
                    android.content.Intent(it, SettingsPage::class.java), false, 0)
                it.supportFragmentManager.executePendingTransactions()
            }
            preferences.edit().putString("lng", "he").commit()
            scenario.recreate()
            var importance = ""
            var onboarding = ""
            var cancel = ""
            scenario.onActivity {
                importance = it.getString(R.string.importanceMsg)
                onboarding = it.getString(R.string.newSettings)
                cancel = it.getString(R.string.dialog_no)
                val prompts = it.supportFragmentManager.fragments.filterIsInstance<HomePrompt>()
                assertEquals(2, prompts.size)
                assertEquals(listOf(onboarding, importance), prompts.map { prompt ->
                    prompt.getString(prompt.requireArguments().getInt("message"))
                })
            }
            compose.waitUntil(5_000) {
                var focused = false
                scenario.onActivity {
                    focused = it.supportFragmentManager.fragments.filterIsInstance<HomePrompt>().last()
                        .requireDialog().window!!.decorView.hasWindowFocus()
                }
                focused
            }
            compose.onNodeWithText(importance).assertIsDisplayed()
            atlow.chemi.mymada.awaitDialogAction("dialog-negative")
            compose.onNodeWithText(onboarding).assertIsDisplayed()
            atlow.chemi.mymada.awaitDialogAction("dialog-negative")
        }
    }

    @Test fun onboardingDestinationsAndLocaleReturn() {
        prepare("en")
        preferences.edit().putBoolean("oldU", false).commit()
        withHomeScenario { scenario ->
            compose.onNodeWithText(context.getString(R.string.newSettings)).assertIsDisplayed()
            visit(SettingsPage::class.java, { atlow.chemi.mymada.awaitDialogAction("dialog-positive") })
            // Settings' locale contract: Home recreates on return using the persisted selection.
            scenario.moveToState(Lifecycle.State.CREATED)
            instrumentation.runOnMainSync { atlow.chemi.mymada.helpers.LocalHelper.setLocale(context, "he") }
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithText("ניסוי דיווחי מד\"א").assertIsDisplayed()
            assertEquals("he", preferences.getString("lng", null))
        }
        prepare("en")
        preferences.edit().putBoolean("privacy", false).commit()
        withHomeScenario {
            compose.onNodeWithText(context.getString(R.string.privacyMsg)).assertIsDisplayed()
            visit(PrivacyActivity::class.java, { atlow.chemi.mymada.awaitDialogAction("dialog-positive") })
        }
    }
}
