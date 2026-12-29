package dev.mymada.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AppControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rtlNavigationKeepsControlsAndContentSeparateAtLargeText() {
        var selected by mutableIntStateOf(0)
        var back = false
        compose.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
            ) {
                MyMadaTheme(AppBrand.Responder, darkTheme = true) {
                    Scaffold(
                        modifier = Modifier.width(320.dp),
                        topBar = {
                            AppTopBar("כלים", navigationIcon = { AppBackButton("חזרה") { back = true } }) {
                                TextButton(onClick = {}) { Text("זיהוי") }
                            }
                        },
                        bottomBar = {
                            AppNavigationBar(
                                listOf("בית", "כלים", "דיווחים", "עוד"), selected, { selected = it },
                                persistentControls = { Text("עצירה") },
                            ) { Spacer(Modifier.size(24.dp)) }
                        },
                    ) { padding ->
                        Box(Modifier.padding(padding).fillMaxSize().testTag("body"))
                    }
                }
            }
        }
        val body = compose.onNodeWithTag("body").fetchSemanticsNode().boundsInRoot
        val backButton = compose.onNodeWithContentDescription("חזרה")
        val toggle = compose.onNodeWithText("זיהוי").fetchSemanticsNode().boundsInRoot
        assertTrue(backButton.fetchSemanticsNode().boundsInRoot.left > toggle.right)
        assertTrue(toggle.bottom <= body.top)
        assertTrue(compose.onNodeWithText("עצירה").fetchSemanticsNode().boundsInRoot.top >= body.bottom)
        compose.onNodeWithText("דיווחים").assertIsDisplayed().performClick().assertIsSelected()
        // Material expands the hit area beyond the painted icon button.
        backButton.assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp).performClick()
        compose.runOnIdle { assertTrue(back) }
    }

    @Test fun refreshFailureRetainsFocusedQueryFilterAndRows() {
        var query by mutableStateOf("")
        var failed by mutableStateOf(false)
        var authorized by mutableStateOf(true)
        val refresh = SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)
        compose.setContent {
            MyMadaTheme(AppBrand.Admin, darkTheme = false) {
                Column {
                    AppTextField(query, { query = it }, "Search")
                    Text("Unread")
                    if (failed) AppStatus("Offline", isError = true)
                    AppRefreshList(
                        refreshing = false, refreshLabel = "Update",
                        onRefresh = if (authorized) ({ failed = true }) else null,
                    ) {
                        item { AppActionCard("Dana", onClick = {}) }
                    }
                }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("Dan")
        val action = compose.onNode(refresh).fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals("Update", action.label)
        compose.runOnIdle { assertTrue(action.action()) }
        field.assertIsFocused().assertTextContains("Dan")
        compose.onNodeWithText("Unread").assertExists()
        compose.onNodeWithText("Dana").assertExists()
        compose.onNodeWithText("Offline").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        compose.runOnIdle { authorized = false }
        compose.onNode(refresh).assertDoesNotExist()
        compose.runOnIdle { assertFalse(action.action()) }
    }

    @Test fun emptyListPullRequiresAccess() {
        var authorized by mutableStateOf(true)
        var calls = 0
        compose.setContent {
            MyMadaTheme(AppBrand.Admin) {
                AppRefreshList(
                    refreshing = false, refreshLabel = "Update",
                    onRefresh = if (authorized) ({ calls++ }) else null,
                    modifier = Modifier.fillMaxSize().testTag("pull"),
                ) {}
            }
        }
        val list = compose.onNodeWithTag("pull")
        list.performTouchInput { swipeDown() }
        compose.runOnIdle {
            assertEquals(1, calls)
            authorized = false
        }
        list.performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(1, calls) }
    }

    @Test fun confirmationOnlyCommitsOnExplicitApproval() {
        var open by mutableStateOf(false)
        var count = 0
        compose.setContent {
            MyMadaTheme(AppBrand.Admin) {
                AppActionCard("Review", onClick = { open = true })
                if (open) AppConfirmation("Decision", "Details", "Approve", "Cancel",
                    onConfirm = { count++; open = false }, onDismiss = { open = false })
            }
        }
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, count) }
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Approve").performClick()
        compose.runOnIdle { assertEquals(1, count) }
    }
}
