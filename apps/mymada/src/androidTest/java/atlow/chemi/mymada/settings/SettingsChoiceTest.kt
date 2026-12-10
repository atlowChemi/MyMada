package atlow.chemi.mymada.settings

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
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
        val preferences = context.getSharedPreferences("Settings", 0)
        preferences.edit().putBoolean("Mapp", false).putInt("merhav", 4).commit()
        val language = preferences.getString("lng", null)
        ActivityScenario.launch(SettingsPage::class.java).use { scenario ->
            for (region in listOf(true, false)) {
                scenario.onActivity { SettingsChoiceDialog.show(it, region) }
                scenario.recreate()
                if (region) scenario.onActivity {
                    val dialog = (it.supportFragmentManager.findFragmentByTag("settings-choice") as SettingsChoiceDialog)
                        .requireDialog() as androidx.appcompat.app.AlertDialog
                    val labels = if (it.resources.configuration.locales[0].language == "en")
                        listOf("Jerusalem", "Ayalon", "Asher", "Gilboa", "Dan", "Jordan",
                            "Yarkon", "Carmel", "Lachish", "Negev", "Sharon", "Moked 4")
                    else listOf("ירושלים", "איילון", "אשר", "גלבוע", "דן", "ירדן",
                        "ירקון", "כרמל", "לכיש", "נגב", "שרון", "מוקד 4")
                    assertEquals(labels, (0 until dialog.listView.adapter.count).map { index ->
                        dialog.listView.adapter.getItem(index).toString()
                    })
                    assertEquals(4, dialog.listView.checkedItemPosition)
                }
                if (!region && android.os.Build.VERSION.SDK_INT >= 33) onView(withText("English"))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).check { view, error ->
                        if (error != null) throw error
                        assertFalse((view as android.widget.TextView).isFallbackLineSpacing)
                    }
                onView(androidx.test.espresso.matcher.ViewMatchers.withId(androidx.appcompat.R.id.alertTitle))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).check { view, error ->
                        if (error != null) throw error
                        val title = view as android.widget.TextView
                        assertEquals(androidx.core.content.res.ResourcesCompat.getFont(title.context, R.font.opensans_hebrew), title.typeface)
                        if (android.os.Build.VERSION.SDK_INT >= 35) assertFalse(title.isLocalePreferredLineHeightForMinimumUsed)
                        if (android.os.Build.VERSION.SDK_INT >= 33) assertEquals(
                            android.text.BoringLayout.isBoring(title.text, title.paint) == null || title.lineCount > 1,
                            title.isFallbackLineSpacing)
                    }
                onView(androidx.test.espresso.matcher.ViewMatchers.withId(android.R.id.button2))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog()).check { view, error ->
                        if (error != null) throw error
                        // Independently inflate the button in the activity's content viewport.
                        // This negative-only dialog must keep its themed minimum after recreation.
                        val button = view as android.widget.Button
                        scenario.onActivity { activity ->
                            val config = android.content.res.Configuration(activity.resources.configuration)
                            if (android.os.Build.VERSION.SDK_INT >= 35) {
                                val decor = activity.window.decorView
                                val bars = androidx.core.view.ViewCompat.getRootWindowInsets(decor)!!
                                    .getInsetsIgnoringVisibility(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                                        androidx.core.view.WindowInsetsCompat.Type.displayCutout())
                                config.screenHeightDp = ((decor.height - bars.top - bars.bottom) /
                                    activity.resources.displayMetrics.density).toInt()
                            }
                            val theme = androidx.appcompat.view.ContextThemeWrapper(
                                activity.createConfigurationContext(config), R.style.SettingsNativeAlertTheme)
                            val reference = androidx.appcompat.widget.AppCompatButton(theme, null,
                                androidx.appcompat.R.attr.buttonBarButtonStyle)
                            assertEquals(reference.minHeight, button.minHeight)
                            assertEquals(reference.minimumHeight, button.minimumHeight)
                        }
                        if (android.os.Build.VERSION.SDK_INT == 37 && view.resources.displayMetrics.density == 2.625f &&
                            view.resources.configuration.fontScale == 1f) assertEquals(126, view.height)
                    }.perform(click())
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
                    onView(withText(if (target == "he") "עברית" else "English")).perform(click())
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
                    onView(withText(if (target == "en") "Dan" else "דן")).perform(click())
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
        withSettings {
            val dialog = it.supportFragmentManager.fragments.filterIsInstance<SettingsChoiceDialog>().single()
                .requireDialog() as androidx.appcompat.app.AlertDialog
            val bounds = android.graphics.Rect()
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).getGlobalVisibleRect(bounds)
            assertEquals(it.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL,
                bounds.centerX() < it.resources.displayMetrics.widthPixels / 2)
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
