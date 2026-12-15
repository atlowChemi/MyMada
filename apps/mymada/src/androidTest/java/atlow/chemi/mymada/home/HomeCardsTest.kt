package atlow.chemi.mymada.home

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.R
import atlow.chemi.mymada.UtillitiesAndTools
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.ui.AppFont
import atlow.chemi.mymada.ui.AppTheme
import dev.mymada.ui.HomeLayout
import dev.mymada.ui.HomeTile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Render the real Home content without initializing Home's ad client. */
class HomeCardsTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun sharedHomeAcceptsDifferentDestinationsAndTrailingFullWidthTile() {
        context.getSharedPreferences("Settings", 0).edit().putBoolean("Mapp", false)
            .putStringSet("Tools", setOf("oxy")).commit()
        val tapped = mutableListOf<String>()
        ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AppTheme {
                        HomeLayout(
                            gridModifier = Modifier.testTag("alternate-home"),
                            topBar = { Text("Alternate home") },
                            banner = { Text("Local footer") },
                        ) {
                            for (destination in listOf("Requests", "Users", "Logout")) {
                                item(key = destination, span = {
                                    GridItemSpan(if (destination == "Logout") maxLineSpan else 1)
                                }) {
                                    HomeTile(destination, ColorPainter(Color.Blue),
                                        iconTint = Color.Blue, containerColor = Color.LightGray) {
                                        tapped += destination
                                    }
                                }
                            }
                        }
                    }
                }
            }
            compose.onNodeWithText("Alternate home").assertIsDisplayed()
            compose.onNodeWithText("Local footer").assertIsDisplayed()
            val grid = compose.onNodeWithTag("alternate-home")
            val first = compose.onNodeWithText("Requests").fetchSemanticsNode().boundsInRoot
            val second = compose.onNodeWithText("Users").fetchSemanticsNode().boundsInRoot
            assertEquals(first.top, second.top, 1f)
            grid.performScrollToIndex(2)
            val last = compose.onNodeWithText("Logout").fetchSemanticsNode().boundsInRoot
            assertTrue("Trailing tile spans both columns", last.width > first.width * 2)
            for ((index, destination) in listOf("Requests", "Users", "Logout").withIndex()) {
                grid.performScrollToIndex(index)
                compose.onNodeWithText(destination).assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                    .performClick()
            }
            compose.runOnIdle { assertEquals(listOf("Requests", "Users", "Logout"), tapped) }
        }
    }

    @Test fun localizedCardsWrapAndRemainSingleButtonsAtNarrowAndLargeSizes() {
        context.getSharedPreferences("Settings", 0).edit().putBoolean("Mapp", false)
            .putStringSet("Tools", setOf("oxy")).commit()
        for (language in listOf("en", "he")) {
            instrumentation.runOnMainSync { LocalHelper.setLocale(context, language) }
            for ((width, scale) in listOf(320 to 1f, 320 to 2f, 600 to 1f, 600 to 2f)) {
                val tapped = mutableListOf<String>()
                val labels = mutableListOf<String>()
                ActivityScenario.launch(UtillitiesAndTools::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        labels += listOf(R.string.home_tools, R.string.home_reports, R.string.home_test_call,
                            R.string.home_contact, R.string.home_about).map(activity::getString)
                        activity.setContent {
                            BoxWithConstraints {
                                // Exercise logical viewport widths on any CI device without changing OS density.
                                val density = LocalDensity.current.density * maxWidth.value / width
                                CompositionLocalProvider(LocalDensity provides Density(density, scale),
                                    LocalLayoutDirection provides if (language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                    AppTheme { HomeScreen(false, {}, {}, { tapped += it }) }
                                }
                            }
                        }
                    }
                    val grid = compose.onNodeWithTag("homeCards")
                    val tools = compose.homeDestination(labels[0]).fetchSemanticsNode().boundsInRoot
                    val reports = compose.homeDestination(labels[1]).fetchSemanticsNode().boundsInRoot
                    val testCall = compose.homeDestination(labels[2]).fetchSemanticsNode().boundsInRoot
                    assertTrue("Tools spans both columns", tools.width > reports.width * 2)
                    assertEquals("Reports and Test Call share a row", reports.top, testCall.top, 1f)
                    assertEquals(language == "en", reports.left < testCall.left)
                    for ((index, label) in labels.withIndex()) {
                        val button = compose.homeDestination(label)
                        button.assertIsDisplayed().assertHasClickAction()
                            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                        compose.onAllNodesWithText(label).assertCountEquals(1)
                        val text = mutableListOf<TextLayoutResult>()
                        button.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(text) }
                        val layout = text.single()
                        assertFalse("$language/$width/$scale: $label clipped", layout.hasVisualOverflow)
                        if (language == "he" && scale == 1f) {
                            assertEquals("$width: $label should fit on one line", 1, layout.lineCount)
                        }
                        assertEquals(AppFont, layout.layoutInput.style.fontFamily)
                        assertEquals(label, layout.layoutInput.text.text)
                        val bounds = button.fetchSemanticsNode().boundsInRoot
                        val viewport = grid.fetchSemanticsNode().boundsInRoot
                        assertTrue(bounds.left >= viewport.left && bounds.right <= viewport.right)
                        button.performClick()
                        compose.runOnIdle {
                            assertEquals(listOf("tol", "mok", "tes", "con", "inf").take(index + 1), tapped)
                        }
                    }
                    capture("$language-${width}dp-${scale}x-bottom")
                    grid.performScrollToIndex(0)
                    capture("$language-${width}dp-${scale}x-top")
                }
            }
        }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") != "true") return
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            File(context.filesDir, "home-cards-$name.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally { bitmap.recycle() }
    }
}
