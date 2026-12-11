package atlow.chemi.mymada.settings

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.HomePage
import atlow.chemi.mymada.R
import atlow.chemi.mymada.SettingsPage
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.selectShellDestination
import atlow.chemi.mymada.waitForShellDrawer
import atlow.chemi.mymada.waitForShellCondition
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class SettingsChoiceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun nativeChoiceFontAndCancelSurviveRecreation() {
        // This fixture exercises choices, not the separate overlay-permission prompt.
        instrumentation.uiAutomation.executeShellCommand("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        val preferences = context.getSharedPreferences("Settings", 0)
        preferences.edit().putBoolean("Mapp", false).putInt("merhav", 4).commit()
        val language = preferences.getString("lng", null)
        ActivityScenario.launch(SettingsPage::class.java).use { scenario ->
            for (region in listOf(true, false)) {
                scenario.onActivity { SettingsChoiceDialog.show(it, region) }
                scenario.recreate()
                if (region) {
                    val labels = if (LocalHelper.onAttach(context).resources.configuration.locales[0].language == "en")
                        listOf("Jerusalem", "Ayalon", "Asher", "Gilboa", "Dan", "Jordan",
                            "Yarkon", "Carmel", "Lachish", "Negev", "Sharon", "Moked 4")
                    else listOf("ירושלים", "איילון", "אשר", "גלבוע", "דן", "ירדן",
                        "ירקון", "כרמל", "לכיש", "נגב", "שרון", "מוקד 4")
                    labels.forEachIndexed { index, label ->
                        compose.onNodeWithTag("choice-$index").performScrollTo().assertTextContains(label)
                    }
                    compose.onNodeWithTag("choice-4").performScrollTo().assertIsSelected()
                }
                if (!region) compose.onNodeWithText("English").assertIsDisplayed()
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                compose.onNodeWithTag("dialog-title").assertIsDisplayed()
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertEquals(atlow.chemi.mymada.ui.AppFont, layouts.single().layoutInput.style.fontFamily)
                compose.onNodeWithTag("dialog-negative").assertHeightIsAtLeast(48.dp).assertIsDisplayed().performClick()
                assertEquals(4, preferences.getInt("merhav", -1))
                assertEquals(language, preferences.getString("lng", null))
            }
        }
    }

    @Test fun regionMigrationPreservesIndicesAndArchivesInvalidValues() {
        val preferences = context.getSharedPreferences("region-migration-test", 0)
        try {
            for (index in 0..11) {
                preferences.edit().clear().putString("merhav", index.toString()).commit()
                assertTrue(PreferenceMigration.migrateFile(preferences, "Settings"))
                assertEquals(index, preferences.getInt("merhav", -1))
                assertEquals(index.toString(), preferences.getString("migration.original.merhav", null))
                assertTrue(PreferenceMigration.migrateFile(preferences, "Settings"))
                assertEquals(index, preferences.getInt("merhav", -1))
            }
            for (invalid in listOf("-1", "12", Int.MAX_VALUE.toString(), "invalid")) {
                preferences.edit().clear().putString("merhav", invalid).commit()
                assertTrue(PreferenceMigration.migrateFile(preferences, "Settings"))
                assertFalse(preferences.contains("merhav"))
                assertEquals(0, preferences.getInt("merhav", 0))
                assertEquals(invalid, preferences.getString("migration.original.merhav", null))
            }
        } finally { preferences.edit().clear().commit() }
    }

    @Test fun frameworkLanguageAndSystemDefaultRemainAuthoritative() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 33)
        val manager = context.getSystemService(android.app.LocaleManager::class.java)
        val previousLocales = manager.applicationLocales
        val preferences = context.getSharedPreferences("Settings", 0)
        val previousLanguage = preferences.getString("lng", null)
        val supported = android.app.LocaleConfig(context).supportedLocales!!
        assertEquals(setOf("he", "en"), (0 until supported.size()).map {
            supported[it].toLanguageTag()
        }.toSet())
        preferences.edit().putBoolean("Mapp", false).commit()
        try {
            // A native-only upgrade imports its saved choice once.
            instrumentation.runOnMainSync {
                manager.applicationLocales = android.os.LocaleList.getEmptyLocaleList()
                preferences.edit().putString("lng", "en").remove("frameworkLocaleImported").commit()
                LocalHelper.onAttachApplication(context)
            }
            assertEquals("en", manager.applicationLocales.toLanguageTags())
            ActivityScenario.launch(SettingsPage::class.java).use { scenario ->
                // Android Settings changes the framework choice without updating our old key.
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                instrumentation.runOnMainSync {
                    manager.applicationLocales = android.os.LocaleList.forLanguageTags("he")
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                compose.waitUntil(5_000) {
                    var ready = false
                    scenario.onActivity { ready = it.hasWindowFocus() &&
                        it.resources.configuration.locales[0].language == java.util.Locale.forLanguageTag("he").language }
                    ready
                }
                scenario.onActivity { SettingsChoiceDialog.show(it, false) }
                compose.onNodeWithTag("choice-0").assertIsSelected()
                compose.onNodeWithText("English").performClick()
                compose.waitUntil(5_000) { manager.applicationLocales.toLanguageTags() == "en" }

                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                instrumentation.runOnMainSync {
                    manager.applicationLocales = android.os.LocaleList.getEmptyLocaleList()
                    // Repeat the startup attachment path: it must not re-import stale "lng".
                    LocalHelper.onAttachApplication(context)
                    LocalHelper.onAttachApplication(context)
                }
                assertTrue(manager.applicationLocales.isEmpty)
                assertEquals(manager.systemLocales[0].toLanguageTag(), LocalHelper.getLanguage(context))
                assertEquals(manager.systemLocales, LocalHelper.onAttach(context).resources.configuration.locales)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                compose.waitUntil(5_000) {
                    var ready = false
                    scenario.onActivity { ready = it.hasWindowFocus() &&
                        it.resources.configuration.locales[0].language == manager.systemLocales[0].language }
                    ready
                }
                scenario.onActivity { SettingsChoiceDialog.show(it, false) }
                compose.onNodeWithTag("choice-0").assertIsNotSelected()
                compose.onNodeWithTag("choice-1").assertIsNotSelected()
                // Even when the system language is English, choosing English pins it explicitly.
                compose.onNodeWithText("English").performClick()
                compose.waitUntil(5_000) { manager.applicationLocales.toLanguageTags() == "en" }
                assertEquals("en", preferences.getString("lng", null))
            }
        } finally {
            instrumentation.runOnMainSync {
                manager.applicationLocales = previousLocales
                preferences.edit().putString("lng", previousLanguage).commit()
            }
        }
    }

    @Test fun offlineLocaleSelectionRefreshesSettingsAndHomeAndRestoresRegionDialog() {
        val previousLocales = androidx.core.app.LocaleManagerCompat.getApplicationLocales(context).toLanguageTags()
        instrumentation.uiAutomation.executeShellCommand("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        context.getSharedPreferences("Settings", 0).edit().putBoolean("Mapp", false)
            .putBoolean("privacy", true).putBoolean("oldU", true).putBoolean("WasLangChanged", false).commit()
        context.getSharedPreferences("rate_app", 0).edit().putBoolean("dontshowagain", true).commit()
        instrumentation.runOnMainSync { LocalHelper.setLocale(context, "en") }
        try {
            ActivityScenario.launch(HomePage::class.java).use { home ->
                for ((before, target) in listOf("en" to "he", "he" to "en")) {
                    home.onActivity { it.startActivity(android.content.Intent(it, SettingsPage::class.java)) }
                    compose.waitUntil(5_000) { withSettings { } }
                    open(R.id.language)
                    awaitDialog()
                    capture("settings-language-$before")
                    compose.onNodeWithText(if (target == "he") "עברית" else "English").performClick()
                    compose.waitUntil(5_000) {
                        var language = ""
                        withSettings { language = it.resources.configuration.locales[0].language }
                        language == target || target == "he" && language == "iw"
                    }
                    assertEquals(target, context.getSharedPreferences("Settings", 0).getString("lng", null))
                    assertEquals(java.util.Locale.forLanguageTag(target).language,
                        context.applicationContext.resources.configuration.locales[0].language)
                    assertEquals(java.util.Locale.forLanguageTag(target).language, java.util.Locale.getDefault().language)
                    // A fresh themed dialog must work without a per-screen button-direction patch.
                    // Dictionary and other Tools dialogs use this same AppCompat button panel.
                    withSettings {
                        LocaleProbeDialog().show(it.supportFragmentManager, "locale-probe")
                    }
                    compose.waitForShellCondition("locale-probe-ready") {
                        var ready = false
                        withSettings {
                            val dialog = (it.supportFragmentManager.findFragmentByTag("locale-probe")
                                as? LocaleProbeDialog)?.dialog
                            val decor = dialog?.window?.decorView
                            ready = decor?.hasWindowFocus() == true && !decor.isLayoutRequested
                        }
                        ready
                    }
                    onView(androidx.test.espresso.matcher.ViewMatchers.withId(android.R.id.button1))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).check { button, error ->
                        if (error != null) throw error
                        assertEquals(button.resources.configuration.layoutDirection,
                            (button.parent as android.view.View).layoutDirection)
                    }
                    // This synthetic dialog probes locale layout, not Android's OK-button input.
                    // Dispose it directly; CI captured it still open after an injected OK tap.
                    withSettings {
                        (it.supportFragmentManager.findFragmentByTag("locale-probe") as LocaleProbeDialog).dismiss()
                    }
                    compose.waitForShellCondition("locale-probe-dismissed") {
                        var dismissed = false
                        withSettings {
                            dismissed = it.supportFragmentManager.findFragmentByTag("locale-probe") == null &&
                                it.hasWindowFocus()
                        }
                        dismissed
                    }
                    context.getSharedPreferences("Settings", 0).edit().putInt("merhav", 0).commit()
                    open(R.id.mokedPick)
                    awaitDialog()
                    withSettings { it.recreate() }
                    awaitDialog()
                    capture("settings-region-$target")
                    compose.onNodeWithTag("choice-4").performScrollTo().assertTextContains(if (target == "en") "Dan" else "דן").performClick()
                    assertEquals(4, context.getSharedPreferences("Settings", 0).getInt("merhav", -1))
                    assertTrue(context.getSharedPreferences("Settings", 0).getBoolean("pickedMoked", false))
                    // Language/region actions retain the drawer, unlike the old direct menu callback fixture.
                    compose.waitForShellDrawer(true)
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    compose.waitForShellDrawer(false)
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    compose.waitUntil(5_000) { !withSettings { } }
                    compose.waitUntil(5_000) {
                        var language = ""
                        home.onActivity { language = it.resources.configuration.locales[0].language }
                        language == target || target == "he" && language == "iw"
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    context.getSystemService(android.app.LocaleManager::class.java).applicationLocales =
                        android.os.LocaleList.forLanguageTags(previousLocales)
                }
            }
        }
    }

    private fun withSettings(action: (SettingsPage) -> Unit): Boolean {
        var found = false
        instrumentation.runOnMainSync {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                .filterIsInstance<SettingsPage>().singleOrNull()?.let {
                    action(it)
                    found = true
                }
        }
        return found
    }

    class LocaleProbeDialog : androidx.fragment.app.DialogFragment() {
        override fun onCreateDialog(state: android.os.Bundle?): android.app.Dialog =
            androidx.appcompat.app.AlertDialog.Builder(requireContext(), R.style.AlertDialogStyle)
                .setMessage("Locale regression").setPositiveButton(android.R.string.ok, null).create()
    }

    private fun open(item: Int) {
        assertTrue(withSettings { })
        compose.selectShellDestination(item)
    }

    private fun awaitDialog() {
        compose.waitUntil(5_000) {
            var focused = false
            withSettings {
                focused = it.supportFragmentManager.fragments.filterIsInstance<SettingsChoiceDialog>()
                    .singleOrNull()?.dialog?.window?.decorView?.hasWindowFocus() == true
            }
            focused
        }
        val bounds = compose.onNodeWithTag("dialog-negative").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        withSettings { assertEquals(it.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL,
            bounds.center.x < it.resources.displayMetrics.widthPixels / 2) }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(context.filesDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
