package atlow.chemi.mymada.dictionary

import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.Espresso.pressBackUnconditionally
import androidx.test.espresso.action.ViewActions.*
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.R
import atlow.chemi.mymada.UtillitiesAndTools
import atlow.chemi.mymada.waitForShellDrawer
import atlow.chemi.mymada.fragments.DictionaryAdmin
import atlow.chemi.mymada.helpers.LocalHelper
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class DictionaryScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun fixtureSearchEditAddRecoveryAndFailures() = verifyFixture(false)
    @Test fun validationCaptionMetrics() = verifyFixture(true)

    private fun verifyFixture(captionsOnly: Boolean) {
        val languages = InstrumentationRegistry.getArguments().getString("language")?.let { listOf(it) } ?: listOf("en", "he")
        for (language in languages) {
            instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
            context.getSharedPreferences("Settings", 0).edit().putBoolean("Mapp", false)
                .putStringSet("Tools", setOf("dict")).commit()
            val source = FixtureSource()
            val model = DictionaryModel(source)
            ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
                compose.waitForIdle()
                scenario.onActivity { activity ->
                    activity.supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                        override fun onFragmentPreCreated(fm: FragmentManager, fragment: Fragment, state: Bundle?) {
                            if (fragment is DictionaryAdmin) ViewModelProvider(fragment, object : ViewModelProvider.Factory {
                                @Suppress("UNCHECKED_CAST")
                                override fun <T : ViewModel> create(modelClass: Class<T>): T = model as T
                            })[DictionaryModel::class.java]
                        }
                    }, false)
                    activity.supportFragmentManager.beginTransaction().replace(R.id.frame, DictionaryAdmin()).commitNow()
                }
                compose.waitForIdle()
                assertTrue(model.loading)
                if (!captionsOnly) {
                    capture("loading-$language")
                    scenario.onActivity { source.emit(listOf(alpha)); source.error() }
                    capture("read-error-isolated-$language")
                    scenario.onActivity { model.retry() }
                }
                scenario.onActivity { source.emit(emptyList()) }
                if (!captionsOnly) capture("empty-$language")
                compose.onNodeWithTag("shell-action-${R.id.app_bar_word_add}").performClick()
                capture("add-$language")
                onView(withId(androidx.appcompat.R.id.alertTitle)).inRoot(isDialog())
                    .check(matches(withText(if (language == "en") "Add term" else "הוספת מילה")))
                onView(withId(android.R.id.button1)).inRoot(isDialog())
                    .check(matches(withText(if (language == "en") "Add" else "הוסף")))
                onView(withId(android.R.id.button2)).inRoot(isDialog())
                    .check(matches(withText(if (language == "en") "Cancel" else "ביטול")))
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                assertEquals(0, source.writes.size)
                onView(withId(R.id.nameTil)).inRoot(isDialog()).check { view, error ->
                    if (error != null) throw error
                    assertEquals(if (language == "en") "Enter a term" else "לא כתבת מונח",
                        (view as com.google.android.material.textfield.TextInputLayout).error.toString())
                }
                assertCaptionMetrics()
                capture("required-$language")
                if (captionsOnly) {
                    onView(withId(android.R.id.button2)).inRoot(isDialog()).perform(click())
                    scenario.onActivity { source.emit(listOf(alpha)) }
                    compose.onNodeWithText("Alpha").performClick()
                    compose.waitForIdle()
                    onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                    compose.waitForIdle()
                    onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                    assertEquals("Validation never submits", 0, source.writes.size)
                    assertCaptionMetrics()
                    capture("unchanged-edit-$language")
                    return@use
                }
                onView(withId(R.id.wordName)).inRoot(isDialog()).perform(replaceText("  New term  "))
                onView(withId(R.id.wordDefinition)).inRoot(isDialog()).perform(replaceText("  New meaning  "), closeSoftKeyboard())
                scenario.recreate()
                onView(withId(R.id.wordName)).inRoot(isDialog()).check(matches(withText("  New term  ")))
                onView(withId(R.id.wordDefinition)).inRoot(isDialog()).check(matches(withText("  New meaning  ")))
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                onView(withId(android.R.id.button1)).inRoot(isDialog()).check(matches(isNotEnabled()))
                assertEquals(1, source.writes.size)
                val addition = source.writes.single()
                assertFalse(addition.edit)
                assertEquals(mapOf("key" to addition.key, "name" to "New term", "definition" to "New meaning", "approved" to false), addition.fields)
                capture("pending-$language")
                scenario.recreate()
                onView(withId(android.R.id.button1)).inRoot(isDialog()).check(matches(isNotEnabled()))
                scenario.onActivity { source.complete(Exception("fixture permission denied")) }
                onView(withId(android.R.id.button1)).inRoot(isDialog()).check(matches(isEnabled()))
                onView(withId(R.id.wordName)).inRoot(isDialog()).check(matches(withText("  New term  ")))
                capture("write-error-$language")
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                assertEquals(addition, source.writes.last())
                scenario.onActivity { source.complete(null) }
                compose.waitForIdle()
                scenario.onActivity { source.emit(listOf(beta, alpha), true) }
                capture("cached-$language")
                scenario.onActivity { source.emit(listOf(beta, alpha)) }
                capture("list-$language")
                compose.onNodeWithTag("shell-action-${R.id.app_bar_search}").performClick()
                onView(withId(androidx.appcompat.R.id.search_src_text)).perform(replaceText("meaning"), pressImeActionButton())
                compose.onNodeWithText("Alpha").assertExists()
                compose.onNodeWithText("beta").assertDoesNotExist()
                scenario.recreate()
                onView(withId(androidx.appcompat.R.id.search_src_text)).check(matches(withText("meaning")))
                compose.onNodeWithText("Alpha").performClick()
                capture("details-$language")
                onView(withId(android.R.id.button3)).inRoot(isDialog())
                    .check(matches(withText(if (language == "en") "Close" else "סגור")))
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                capture("edit-$language")
                onView(withId(androidx.appcompat.R.id.alertTitle)).inRoot(isDialog())
                    .check(matches(withText(if (language == "en") "Edit term" else "עריכת מילה")))
                onView(withId(android.R.id.button1)).inRoot(isDialog())
                    .check(matches(withText(if (language == "en") "Save" else "שמור")))
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                assertEquals(2, source.writes.size) // unchanged edit is rejected
                onView(withId(R.id.definitionTil)).inRoot(isDialog()).check { view, error ->
                    if (error != null) throw error
                    assertEquals(if (language == "en") "The definition has not changed" else "לא שינית את ההגדרה למונח!",
                        (view as com.google.android.material.textfield.TextInputLayout).error.toString())
                }
                assertCaptionMetrics()
                capture("unchanged-edit-$language")
                onView(withId(R.id.wordName)).inRoot(isDialog()).perform(replaceText("Changed"), closeSoftKeyboard())
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                assertEquals(Write("a", true, mapOf("newName" to "Changed")), source.writes.last())
                scenario.onActivity { source.complete(null); source.emit(listOf(beta)) }
                compose.onNodeWithText("Alpha").assertDoesNotExist()
                scenario.onActivity { source.emit(emptyList()) }
                assertTrue(model.entries.isEmpty())
                scenario.onActivity { source.emit(listOf(alpha)); source.error() }
                assertTrue(model.readError)
                assertEquals(listOf(alpha), model.entries)
                capture("read-error-$language")
                scenario.onActivity { model.retry(); source.emit(listOf(beta)) }
                assertFalse(model.readError)
                assertTrue(source.removals > 0)
                androidx.test.espresso.Espresso.closeSoftKeyboard()
                compose.onNodeWithTag("shell-navigation").performClick() // Collapse native SearchView.
                compose.waitForIdle()
                onView(withId(androidx.appcompat.R.id.search_src_text))
                    .check(androidx.test.espresso.assertion.ViewAssertions.doesNotExist())
                compose.waitUntil(5_000) {
                    var focused = false
                    scenario.onActivity { focused = it.hasWindowFocus() }
                    focused
                }
                compose.onNodeWithTag("shell-navigation").performClick() // Open Compose drawer.
                compose.waitForShellDrawer(open = true)
                pressBack()
                compose.waitForShellDrawer(open = false)
                compose.onNodeWithTag("shell-destination-${R.id.dictionary}").assertIsNotDisplayed()
                pressBackUnconditionally()
                compose.waitUntil(5_000) { scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
            }
            assertTrue(source.removals > 0)
        }
    }

    @Test fun listenerCancellationRejectsLateSnapshots() {
        val source = FixtureSource()
        val model = DictionaryModel(source)
        instrumentation.runOnMainSync {
            model.start()
            val old = source.listener!!
            source.emit(listOf(alpha))
            model.stop()
            old(listOf(beta), false, null)
            assertEquals(listOf(alpha), model.entries)
            model.start()
            source.emit(emptyList())
            assertTrue(model.entries.isEmpty())
            model.stop()
        }
    }

    private fun assertCaptionMetrics() {
        compose.waitForIdle()
        for (id in listOf(R.id.nameTil, R.id.definitionTil)) onView(withId(id)).inRoot(isDialog()).check { view, error ->
            if (error != null) throw error
            val edit = (view as com.google.android.material.textfield.TextInputLayout).editText!!
            if (android.os.Build.VERSION.SDK_INT >= 35) {
                assertFalse("Native editor minimum metrics", edit.isLocalePreferredLineHeightForMinimumUsed)
                if (edit.text.isEmpty() && view.resources.configuration.fontScale == 1f &&
                    view.resources.displayMetrics.densityDpi == 420) {
                    assertEquals("Retained native empty-editor height", if (id == R.id.nameTil) 108 else 340, edit.height)
                }
                if (id == R.id.nameTil && edit.text.toString() == "Alpha" &&
                    view.resources.configuration.fontScale == 1f && view.resources.displayMetrics.densityDpi == 420)
                    assertEquals("Native populated editable text retains fallback height", 113, edit.height)
            }
            val caption = view.findViewById<android.widget.TextView>(com.google.android.material.R.id.textinput_error)
            val font = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
            assertEquals("Final error font must survive TextAppearance", font, caption.typeface)
            val area = caption.parent.parent as android.view.View
            assertEquals("Native indicator has no top inset", 0, area.paddingTop)
            val reference = android.widget.TextView(view.context).apply {
                text = caption.text
                typeface = font
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, caption.textSize)
                if (android.os.Build.VERSION.SDK_INT >= 35) setLocalePreferredLineHeightForMinimumUsed(false)
            }
            reference.measure(android.view.View.MeasureSpec.makeMeasureSpec(caption.width, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
            assertEquals("Native caption metrics ${caption.paint.fontMetricsInt}; min=${caption.minHeight}/${caption.minimumHeight}",
                reference.measuredHeight, caption.height)
            if (android.os.Build.VERSION.SDK_INT == 24 && view.resources.configuration.fontScale == 1f &&
                view.resources.displayMetrics.densityDpi == 420 &&
                view.resources.configuration.locales[0].language in listOf("he", "iw"))
                assertEquals("Retained native API24 required/unchanged caption reference", 43, caption.height)
        }
    }

    private fun capture(name: String) {
        // Dialog dim-layer transitions must settle before the next real tap, even without screenshots.
        compose.waitForIdle()
        instrumentation.uiAutomation.waitForIdle(400, 5_000)
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        val image = instrumentation.uiAutomation.takeScreenshot()
        File(context.filesDir, "dictionary-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private data class Write(val key: String, val edit: Boolean, val fields: Map<String, Any>)
    private class FixtureSource : DictionarySource {
        private var nextKey = 0
        override fun newKey(): String = "fixture-${nextKey++}"
        var listener: ((List<DictionaryEntry>?, Boolean, Exception?) -> Unit)? = null
        var completion: ((Exception?) -> Unit)? = null
        var removals = 0
        val writes = mutableListOf<Write>()
        override fun listen(result: (List<DictionaryEntry>?, Boolean, Exception?) -> Unit): () -> Unit {
            listener = result
            return { removals++ }
        }
        override fun submit(key: String, edit: Boolean, fields: Map<String, Any>, result: (Exception?) -> Unit) {
            writes += Write(key, edit, fields)
            completion = result
        }
        fun emit(entries: List<DictionaryEntry>, cached: Boolean = false) { listener!!(entries, cached, null) }
        fun error() { listener!!(null, false, Exception("fixture read denied")) }
        fun complete(error: Exception?) { completion!!(error) }
    }

    companion object {
        private val alpha = DictionaryEntry("a", "Alpha", "meaning עברית")
        private val beta = DictionaryEntry("b", "beta", "second")
    }
}
