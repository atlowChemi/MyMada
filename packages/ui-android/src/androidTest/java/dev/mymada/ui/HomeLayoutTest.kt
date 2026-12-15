package dev.mymada.ui

import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Standalone library host: no MyMada application, resources or SDK initialization. */
class HomeLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun customDestinationsAndTrailingFullWidthTile() {
        val tapped = mutableListOf<String>()
        compose.setContent {
            MaterialTheme(typography = AppTypography) {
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
