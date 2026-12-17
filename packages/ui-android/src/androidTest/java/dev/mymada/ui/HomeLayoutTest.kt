package dev.mymada.ui

import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.dp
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

    @Test fun recoveredHomeBackdropsPaintCurvedGradientAndUpdateBetweenAppVariants() {
        val admin = mutableStateOf(false)
        compose.setContent {
            Box(Modifier.width(300.dp).background(Color.White).testTag("backdrop")) {
                HomeBackdrop(primaryColor = if (admin.value) Color(0xffbf1616) else Color(0xff10133b),
                    startColor = if (admin.value) Color(0xffd59e9e) else Color(0xff1f425f),
                    horizontalOverflow = if (admin.value) 100.dp else 130.dp,
                    topOverflow = if (admin.value) 90.dp else 80.dp)
            }
        }
        fun lowerColor(): Color {
            val node = compose.onNodeWithTag("backdrop").assertHeightIsEqualTo(130.dp)
            val pixels = node.captureToImage().toPixelMap()
            assertEquals("Oval corners reveal the underlying page", Color.White, pixels[0, pixels.height - 2])
            assertEquals(Color.White, pixels[pixels.width - 1, pixels.height - 2])
            val top = pixels[pixels.width / 2, 2]
            val primary = if (admin.value) Color(0xffbf1616) else Color(0xff10133b)
            assertEquals("The backdrop connects to each app toolbar", primary.red, top.red, .02f)
            assertEquals(primary.green, top.green, .02f)
            assertEquals(primary.blue, top.blue, .02f)
            return pixels[pixels.width / 2, pixels.height * 3 / 4]
        }
        val mymada = lowerColor()
        compose.runOnIdle { admin.value = true }
        val administrator = lowerColor()
        assertNotEquals("Apps retain their original gradient colors", mymada, administrator)
        assertTrue(administrator.red > mymada.red)
    }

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
