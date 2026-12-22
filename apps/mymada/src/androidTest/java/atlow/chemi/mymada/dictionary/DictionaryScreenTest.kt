package atlow.chemi.mymada.dictionary

import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
    @get:Rule val analytics = atlow.chemi.mymada.ToolAnalyticsFixture()
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun fixtureSearchEditAddRecoveryAndFailures() = verifyFixture(false)
    @Test fun validationCaptionMetrics() = verifyFixture(true)

    @Test fun onlySettledEditsReportTheVisibleCatalog() {
        val source = FixtureSource()
        val model = DictionaryModel(source)
        launchDictionary(model).use { scenario ->
            fun edit(value: String) {
                scenario.onActivity {
                    (it.supportFragmentManager.findFragmentById(R.id.frame) as DictionaryAdmin).query = value
                }
                compose.waitForIdle()
            }
            fun settle() {
                compose.mainClock.advanceTimeBy(2_100)
                compose.waitForIdle()
            }
            fun searches() = analytics.events.filter { it.startsWith("dictionary_search ") }
            edit("  ")
            settle()
            edit("private")
            compose.mainClock.advanceTimeBy(1_000)
            edit("private query")
            compose.mainClock.advanceTimeBy(1_200)
            assertTrue(searches().isEmpty())
            settle()
            scenario.onActivity { source.error() }
            edit("missing")
            settle()
            scenario.onActivity { source.emit(emptyList()) }
            edit("nothing")
            settle()
            scenario.onActivity { source.emit(listOf(alpha), cached = true); source.error() }
            edit("meaning")
            settle()
            edit("MEANING")
            settle()
            scenario.onActivity { source.emit(List(6) { alpha.copy(key = "id$it") }) }
            edit("Al")
            settle()
            scenario.recreate()
            compose.waitForIdle()
            settle()
            scenario.onActivity { source.emit(listOf(alpha)) }
            edit("Alpha")
            compose.onNode(hasText("Alpha") and !hasSetTextAction()).performClick()
            compose.onNodeWithTag("dialog-neutral").performClick()
            settle()
            assertEquals(listOf(
                "dictionary_search reason=loading result=unavailable",
                "dictionary_search reason=failed result=unavailable",
                "dictionary_search reason=fresh result=none",
                "dictionary_search reason=cached result=few",
                "dictionary_search reason=fresh result=many"
            ), searches())
            assertTrue(analytics.events.contains("dictionary_entry_opened entry_id=a open_source=search"))
        }
    }

    private fun launchDictionary(model: DictionaryModel): ActivityScenario<UtillitiesAndTools> {
        context.getSharedPreferences("Settings", 0).edit().putBoolean("Mapp", false)
            .putStringSet("Tools", setOf("dict")).commit()
        val scenario = ActivityScenario.launch(UtillitiesAndTools::class.java)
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
        return scenario
    }

    private fun verifyFixture(captionsOnly: Boolean) {
        val languages = InstrumentationRegistry.getArguments().getString("language")?.let { listOf(it) } ?: listOf("en", "he")
        for (language in languages) {
            analytics.reset()
            instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
            val source = FixtureSource()
            val model = DictionaryModel(source)
            launchDictionary(model).use { scenario ->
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
                compose.onNodeWithTag("dialog-title").assertTextEquals(if (language == "en") "Add term" else "הוספת מילה")
                compose.onNodeWithTag("dialog-positive").assertTextEquals(if (language == "en") "Add" else "הוסף")
                compose.onNodeWithTag("dialog-negative").assertTextEquals(if (language == "en") "Cancel" else "ביטול")
                compose.onNodeWithTag("dialog-positive").performClick()
                assertEquals(0, source.writes.size)
                onView(withId(R.id.nameTil)).inRoot(isDialog()).check { view, error ->
                    if (error != null) throw error
                    assertEquals(if (language == "en") "Enter a term" else "לא כתבת מונח",
                        (view as com.google.android.material.textfield.TextInputLayout).error.toString())
                }
                assertCaptionMetrics()
                capture("required-$language")
                if (captionsOnly) {
                    compose.onNodeWithTag("dialog-negative").performClick()
                    scenario.onActivity { source.emit(listOf(alpha)) }
                    compose.onNodeWithText("Alpha").performClick()
                    compose.waitForIdle()
                    assertEquals(listOf("tool_used tool_name=dictionary usage_type=open",
                        "dictionary_entry_opened entry_id=a open_source=browse"), analytics.events)
                    compose.onNodeWithTag("dialog-positive").performClick()
                    compose.waitForIdle()
                    compose.onNodeWithTag("dialog-positive").performClick()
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
                compose.onNodeWithTag("dialog-positive").performClick()
                compose.onNodeWithTag("dialog-positive").assertIsNotEnabled()
                assertEquals(1, source.writes.size)
                val addition = source.writes.single()
                assertFalse(addition.edit)
                assertEquals(mapOf("name" to "New term", "definition" to "New meaning"), addition.fields)
                capture("pending-$language")
                scenario.recreate()
                compose.onNodeWithTag("dialog-positive").assertIsNotEnabled()
                scenario.onActivity { source.complete(Exception("fixture permission denied")) }
                compose.onNodeWithTag("dialog-positive").assertIsEnabled()
                onView(withId(R.id.wordName)).inRoot(isDialog()).check(matches(withText("  New term  ")))
                capture("write-error-$language")
                compose.onNodeWithTag("dialog-positive").performClick()
                assertEquals(addition, source.writes.last())
                scenario.onActivity { source.complete(null) }
                compose.waitForIdle()
                scenario.onActivity { source.emit(listOf(beta, alpha), true) }
                capture("cached-$language")
                scenario.onActivity { source.emit(listOf(beta, alpha)) }
                capture("list-$language")
                compose.onNodeWithTag("shell-action-${R.id.app_bar_search}").performClick()
                val input = compose.onNodeWithTag("search-query")
                val close = compose.onNodeWithTag("search-clear")
                input.assertIsFocused().performTextInput("meaning")
                compose.onNodeWithText("beta").assertDoesNotExist()
                close.performClick()
                input.assertIsFocused()
                compose.onNodeWithText("beta").assertExists()
                close.performClick()
                compose.onNodeWithTag("shell-action-${R.id.app_bar_word_add}").assertExists()
                input.assertDoesNotExist()
                compose.onNodeWithTag("shell-action-${R.id.app_bar_search}").performClick()
                input.performTextInput("meaning")
                input.performImeAction()
                compose.onNodeWithText("Alpha").assertExists()
                compose.onNodeWithText("beta").assertDoesNotExist()
                scenario.recreate()
                input.assertTextEquals("meaning")
                compose.onNodeWithText("Alpha").performClick()
                capture("details-$language")
                assertEquals(listOf("dictionary_entry_opened entry_id=a open_source=search"),
                    analytics.events.filter { it.startsWith("dictionary_entry_opened") })
                compose.onNodeWithTag("dialog-neutral").assertTextEquals(if (language == "en") "Close" else "סגור")
                compose.onNodeWithTag("dialog-positive").performClick()
                capture("edit-$language")
                compose.onNodeWithTag("dialog-title").assertTextEquals(if (language == "en") "Edit term" else "עריכת מילה")
                compose.onNodeWithTag("dialog-positive").assertTextEquals(if (language == "en") "Save" else "שמור")
                compose.onNodeWithTag("dialog-positive").performClick()
                assertEquals(2, source.writes.size) // unchanged edit is rejected
                onView(withId(R.id.definitionTil)).inRoot(isDialog()).check { view, error ->
                    if (error != null) throw error
                    assertEquals(if (language == "en") "The definition has not changed" else "לא שינית את ההגדרה למונח!",
                        (view as com.google.android.material.textfield.TextInputLayout).error.toString())
                }
                assertCaptionMetrics()
                capture("unchanged-edit-$language")
                onView(withId(R.id.wordName)).inRoot(isDialog()).perform(replaceText("Changed"), closeSoftKeyboard())
                compose.onNodeWithTag("dialog-positive").performClick()
                assertEquals(Write("a", true, mapOf("name" to "Changed", "definition" to alpha.definition)), source.writes.last())
                scenario.onActivity {
                    source.complete(null)
                    source.proposed = DictionaryProposal("Own pending", "Whole pending definition",
                        "73506985-d5e1-4abc-a3d7-d7091fb8030e")
                }
                compose.onNodeWithText("Alpha").performClick()
                compose.onNodeWithTag("dialog-positive").performClick()
                onView(withId(R.id.wordName)).inRoot(isDialog()).check(matches(withText("Own pending")))
                onView(withId(R.id.wordDefinition)).inRoot(isDialog()).check(matches(withText("Whole pending definition")))
                scenario.recreate()
                onView(withId(R.id.wordDefinition)).inRoot(isDialog()).check(matches(withText("Whole pending definition")))
                onView(withId(R.id.wordName)).inRoot(isDialog()).perform(replaceText("Revised pending"), closeSoftKeyboard())
                compose.onNodeWithTag("dialog-positive").performClick()
                assertEquals("73506985-d5e1-4abc-a3d7-d7091fb8030e", source.proposals.last()?.suggestionId)
                assertEquals(mapOf("name" to "Revised pending", "definition" to "Whole pending definition"), source.writes.last().fields)
                scenario.onActivity { source.complete(null) }
                compose.onNodeWithTag("dialog-positive").assertDoesNotExist()
                scenario.onActivity { source.rejected!!(DictionaryRejected("Revised pending", "suggestion_conflict")) }
                compose.onNodeWithText("Revised pending", substring = true).assertExists()
                compose.onNodeWithTag("dialog-positive").assertDoesNotExist()
                compose.onNodeWithText("Alpha").assertExists() // Pending values never replace publication.
                scenario.onActivity { source.delayPending = true }
                compose.onNodeWithText("Alpha").performClick()
                compose.onNodeWithTag("dialog-positive").performClick()
                compose.onNodeWithTag("dialog-negative").performClick()
                scenario.onActivity { source.pendingCompletion!!(source.proposed, null) }
                compose.onNodeWithTag("dialog-positive").assertDoesNotExist()
                scenario.onActivity { source.emit(listOf(beta)) }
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
                compose.onNodeWithTag("shell-navigation").performClick()
                input.assertDoesNotExist()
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
            assertEquals("Field spans the dialog content width", (view.parent as android.view.View).width, view.width)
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
            val font = androidx.core.content.res.ResourcesCompat.getFont(view.context, dev.mymada.ui.R.font.opensans_hebrew)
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
            // The approved app font replaces the old 43px system-font caption baseline.
            // The independent measured reference above still requires the full text height.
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
        var rejected: ((DictionaryRejected) -> Unit)? = null
        override fun errors(changed: (DictionaryRejected) -> Unit): () -> Unit {
            rejected = changed
            return { rejected = null }
        }
        var removals = 0
        val writes = mutableListOf<Write>()
        val proposals = mutableListOf<DictionaryProposal?>()
        var proposed: DictionaryProposal? = null
        var delayPending = false
        var pendingCompletion: ((DictionaryProposal?, Exception?) -> Unit)? = null
        override fun pending(key: String, result: (DictionaryProposal?, Exception?) -> Unit) {
            pendingCompletion = result
            if (!delayPending) result(proposed, null)
        }
        override fun listen(result: (List<DictionaryEntry>?, Boolean, Exception?) -> Unit): () -> Unit {
            listener = result
            return { removals++ }
        }
        override fun submit(key: String, edit: Boolean, fields: Map<String, Any>, proposal: DictionaryProposal?, result: (Exception?) -> Unit): () -> Unit {
            writes += Write(key, edit, fields)
            proposals += proposal
            completion = result
            return {}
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
