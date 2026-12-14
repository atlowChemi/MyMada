package atlow.chemi.mymada.integrations

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import atlow.chemi.mymada.LocalizedComposeTestActivity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals

class ChatDialogGeometryTest {
    @get:Rule val compose = createAndroidComposeRule<LocalizedComposeTestActivity>()

    @Test fun buttonlessLoadingDialogHasBalancedPadding() {
        compose.setContent {
            atlow.chemi.mymada.ui.AppAlertDialog(onDismissRequest = {}, text = {
                Text("Loading", Modifier.testTag("loading-text"),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            })
        }
        val dialog = compose.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        val text = compose.onNodeWithTag("loading-text").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val padding = 24 * compose.activity.resources.displayMetrics.density
        assertEquals("Top padding", padding, text.top - dialog.top, 1f)
        assertEquals("Bottom padding", padding, dialog.bottom - text.bottom, 1f)
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    private fun chat(direction: LayoutDirection, editing: Boolean) {
        compose.setContent {
            val context = androidx.appcompat.view.ContextThemeWrapper(LocalContext.current, atlow.chemi.mymada.R.style.AppTheme)
            CompositionLocalProvider(LocalLayoutDirection provides direction, LocalContext provides context) {
                MaterialTheme { ChatDialogScreen(editing, "Fixture", {}, false, true, {}) }
            }
        }
        val dialog = compose.onNodeWithTag(if (editing) "chat-name-dialog" else "chat-disclaimer-dialog")
            .fetchSemanticsNode().boundsInRoot
        val action = compose.onNodeWithTag("chat-dialog-confirm").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Native chat action stays physically right", action.center.x > dialog.center.x)
    }

    @Test fun rtlDisclaimerActionIsRight() = chat(LayoutDirection.Rtl, false)
    @Test fun rtlRenameActionIsRight() = chat(LayoutDirection.Rtl, true)
    @Test fun ltrDisclaimerActionIsRight() = chat(LayoutDirection.Ltr, false)
    @Test fun ltrRenameActionIsRight() = chat(LayoutDirection.Ltr, true)

    @Test fun otherRtlDialogsKeepLogicalEnd() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    atlow.chemi.mymada.ui.AppDialogContent("Fixture", Modifier.width(320.dp).testTag("dialog"), buttons = {
                        TextButton({}, Modifier.testTag("action")) { Text("OK") }
                    }) { Text("Unchanged body direction") }
                }
            }
        }
        val dialog = compose.onNodeWithTag("dialog").fetchSemanticsNode().boundsInRoot
        val action = compose.onNodeWithTag("action").fetchSemanticsNode().boundsInRoot
        assertTrue("Default End must remain left in RTL", action.center.x < dialog.center.x)
    }

    @Test fun sharedDialogKeepsLongActionsReachableWithScrollableBody() {
        val clicks = mutableListOf<Int>()
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 2f),
            ) {
                atlow.chemi.mymada.ui.AppDialogContent("כותרת", Modifier.width(280.dp).heightIn(max = 400.dp),
                    buttons = {
                        repeat(3) { index ->
                            TextButton({ clicks += index }, Modifier.testTag("action-$index")) {
                                Text("אפשרות ארוכה $index", onTextLayout = {
                                    assertTrue("Action must wrap without clipping", !it.hasVisualOverflow)
                                    assertEquals(atlow.chemi.mymada.ui.AppFont, it.layoutInput.style.fontFamily)
                                })
                            }
                        }
                    }) { Text("תוכן ארוך\n".repeat(40), Modifier.testTag("body")) }
            }
        }
        repeat(3) { compose.onNodeWithTag("action-$it").assertIsDisplayed().assertHasClickAction().performClick() }
        compose.runOnIdle { assertEquals(listOf(0, 1, 2), clicks) }
        compose.onNodeWithTag("body").performTouchInput { swipeUp() }
        compose.onNodeWithTag("action-2").assertIsDisplayed()
    }
}
