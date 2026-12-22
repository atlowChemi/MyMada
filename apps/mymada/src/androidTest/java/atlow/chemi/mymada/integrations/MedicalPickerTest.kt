package atlow.chemi.mymada.integrations

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule

class MedicalPickerTest {
    @get:org.junit.Rule val configuration = DispatchConfigFixture()
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun realFormOpensCatalogAndRetainsSelectionAcrossSearch() {
        configuration.recordDispatch()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val language = InstrumentationRegistry.getArguments().getString("captureLanguage", "en")
        context.getSharedPreferences("Settings", 0).edit().putBoolean("realM", true)
            .putBoolean("pickedMoked", true).putBoolean("Mapp", false).commit()
        instrumentation.runOnMainSync { atlow.chemi.mymada.helpers.LocalHelper.setLocale(context, language) }
        androidx.test.core.app.ActivityScenario.launch(atlow.chemi.mymada.MokedPage::class.java).use { scenario ->
            scenario.onActivity {
                it.selectPage(0)
            }
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            val codes = compose.onNodeWithTag("form-codes").performScrollTo().assertIsDisplayed()
            val fullBounds = codes.getUnclippedBoundsInRoot()
            val sendBounds = compose.onNodeWithTag("form-send").getUnclippedBoundsInRoot()
            assertTrue("Scrolled picker must be wholly above Send", fullBounds.bottom <= sendBounds.top)
            val clipped = codes.fetchSemanticsNode().boundsInRoot
            var density = 1f
            scenario.onActivity { density = it.resources.displayMetrics.density }
            assertEquals("Picker must not be clipped after scrolling", (fullBounds.bottom - fullBounds.top).value * density, clipped.height, 1f)
            val scrolled = instrumentation.uiAutomation.takeScreenshot()
            val evidence = java.io.File(context.getExternalFilesDir(null), "medical-picker").apply { mkdirs() }
            java.io.File(evidence, "scrolled-$language.png").outputStream().use {
                scrolled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            scrolled.recycle()
            codes.performTouchInput { click() }
            scenario.onActivity {
                it.supportFragmentManager.fragments.filterIsInstance<atlow.chemi.mymada.fragments.MainActivity1>()
                    .single().childFragmentManager.executePendingTransactions()
            }
            compose.onNodeWithTag("medical-catalog").assertExists()
            compose.onNodeWithTag("medical-done").assertIsDisplayed()
            val rowBounds = compose.onNodeWithTag("medical-code-2000").getUnclippedBoundsInRoot()
            assertTrue("Native row retains at least 42dp of content", (rowBounds.bottom - rowBounds.top).value >= 42f)
            assertTrue("Catalog and action must not overlap", compose.onNodeWithTag("medical-catalog")
                .getUnclippedBoundsInRoot().bottom <= compose.onNodeWithTag("medical-done").getUnclippedBoundsInRoot().top)
            instrumentation.uiAutomation.waitForIdle(500, 5000)
            val image = instrumentation.uiAutomation.takeScreenshot()
            val directory = java.io.File(context.getExternalFilesDir(null), "medical-picker").apply { mkdirs() }
            java.io.File(directory, "catalog-$language.png").outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            image.recycle()
            fun finishSearch() {
                androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(
                    com.google.android.material.textfield.TextInputEditText::class.java))
                    .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                    .perform(androidx.test.espresso.action.ViewActions.pressImeActionButton())
            }
            fun capture(state: String) {
                instrumentation.uiAutomation.waitForIdle(500, 5000)
                val screenshot = instrumentation.uiAutomation.takeScreenshot()
                java.io.File(directory, "$state-$language.png").outputStream().use {
                    screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                screenshot.recycle()
            }
            compose.onNodeWithTag("medical-query").performTextReplacement("2000")
            finishSearch()
            capture("search-2000")
            compose.onNodeWithTag("medical-code-2000").performClick().assertIsOn()
            capture("selected-2000")
            compose.onNodeWithTag("medical-query").performTextClearance()
            finishSearch()
            compose.onNodeWithTag("medical-code-2000").assertIsOn()
            capture("cleared-selected")
            compose.onNodeWithTag("medical-query").performTextReplacement("no-such-medical-code")
            finishSearch()
            compose.onNodeWithTag("medical-code-2000").assertDoesNotExist()
            compose.onNodeWithTag("medical-done").assertIsDisplayed()
            capture("no-match")
            compose.onNodeWithTag("medical-done").performClick()
            compose.onNodeWithTag("form-codes").assertTextContains("2000")
            capture("returned-selection")
            assertEquals(listOf("form:first_edit"), configuration.progress)
            compose.onNodeWithTag("form-codes").performScrollTo().performClick()
            compose.onNodeWithTag("medical-query").performTextReplacement("2000")
            compose.onNodeWithTag("medical-code-2000").performClick().assertIsOff()
            compose.onNodeWithTag("medical-query").performTextReplacement("5000")
            finishSearch()
            compose.onNodeWithTag("medical-code-5000").performScrollTo().performClick().assertIsOn()
            // Reverse selection order must still produce the native catalog order.
            compose.onNodeWithTag("medical-query").performTextReplacement("2000")
            finishSearch()
            compose.onNodeWithTag("medical-code-2000").performScrollTo().performClick().assertIsOn()
            compose.onNodeWithTag("medical-query").performTextReplacement("5000")
            lateinit var oldHost: androidx.compose.ui.platform.ComposeView
            scenario.onActivity {
                val form = it.supportFragmentManager.fragments.filterIsInstance<atlow.chemi.mymada.fragments.MainActivity1>().single()
                oldHost = form.childFragmentManager.findFragmentByTag("medical-picker")!!.requireView() as androidx.compose.ui.platform.ComposeView
                assertEquals(atlow.chemi.mymada.R.id.userListView, oldHost.id)
                assertTrue(oldHost.hasComposition)
            }
            scenario.recreate()
            scenario.onActivity {
                assertFalse("Destroyed picker view must dispose its composition", oldHost.hasComposition)
                val form = it.supportFragmentManager.fragments.filterIsInstance<atlow.chemi.mymada.fragments.MainActivity1>().single()
                val restoredHost = form.childFragmentManager.findFragmentByTag("medical-picker")!!.requireView()
                assertNotSame(oldHost, restoredHost)
                assertEquals(atlow.chemi.mymada.R.id.userListView, restoredHost.id)
            }
            compose.onNodeWithTag("medical-query").assertTextContains("5000")
            compose.onNodeWithTag("medical-code-5000").assertIsOn()
            compose.onNodeWithTag("medical-query").performTextReplacement("לבבי")
            compose.onAllNodesWithTag("medical-code-5000").assertCountEquals(1)
            compose.onNodeWithTag("medical-done").performClick()
            scenario.recreate()
            compose.onNodeWithTag("form-codes").assertTextContains("2000, 5000")
            repeat(2) { compose.onNodeWithTag("form-send").performClick() }
            for ((index, value) in listOf(0 to "1234", 3 to "56", 6 to "First", 7 to "Last", 4 to "78", 5 to "90")) {
                compose.onNodeWithTag("form-field-$index").performScrollTo().performTextReplacement(value)
            }
            scenario.recreate()
            compose.onNodeWithTag("form-field-0").assertTextContains("1234")
            compose.onNodeWithTag("form-field-6").assertTextContains("First")
            compose.onNodeWithTag("form-send").performClick()
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val confirmation = it.supportFragmentManager.findFragmentByTag("dispatch-confirmation") as DispatchConfirmation
                assertEquals("אמב: 1234\nחולה נפגע: 56\nהתחייבות: 78\nסכום: 90\nקוד: 2000, 5000\nשם: First Last", confirmation.requireArguments().getString("body"))
            }
            compose.onNodeWithTag("dispatch-cancel").performClick()
            assertEquals(listOf("form:cancelled"), configuration.handoffs)
            instrumentation.waitForIdleSync()
            compose.onNodeWithTag("form-field-4").performScrollTo().performTextReplacement("")
            compose.onNodeWithTag("form-field-5").performScrollTo().performTextReplacement("")
            compose.onNodeWithTag("form-send").performClick()
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val confirmation = it.supportFragmentManager.findFragmentByTag("dispatch-confirmation") as DispatchConfirmation
                assertEquals("אמב: 1234\nחולה נפגע: 56\nקוד: 2000, 5000\nשם: First Last", confirmation.requireArguments().getString("body"))
            }
            compose.onNodeWithTag("dispatch-cancel").performClick()
            assertEquals(listOf("form:first_edit", "form:invalid_submission", "form:preview_reached"),
                configuration.progress)
            assertEquals(listOf("form:cancelled", "form:cancelled"), configuration.handoffs)
        }
    }
}
