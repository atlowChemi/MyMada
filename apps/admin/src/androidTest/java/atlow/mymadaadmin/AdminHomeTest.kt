package atlow.mymadaadmin

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import java.util.Locale
import java.io.File

class AdminHomeTest {
    private val events = mutableListOf<Pair<String, Bundle>>()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val trace = object : ExternalResource() {
        override fun before() {
            MainActivity.traceOverride = { event, parameters -> events += event to Bundle(parameters) }
        }
        override fun after() { MainActivity.traceOverride = null }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(trace).around(compose)

    @Test fun everyRecoveredTileTracesClickAndPlaceholderAndBack() {
        assertEquals(listOf("FakeCall", "AdminUsers", "AdminCodes", "VitalsAdmin", "ChatAdmin", "dicAdmin", "LogOut"),
            AdminDestination.entries.map { it.name })
        compose.waitForIdle()
        assertEquals(listOf("Home"), screens())
        AdminDestination.entries.forEachIndexed { index, destination ->
            compose.onNodeWithTag("home-grid").performScrollToIndex(index)
            compose.onNodeWithTag(destination.name).assertHasClickAction().performClick()
            compose.onNodeWithTag("placeholder").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(destination.name, screens().last())
                assertEquals(destination.name, clicks().last())
                assertEquals("admin_home", events.last { it.first == FirebaseAnalytics.Event.SELECT_CONTENT }
                    .second.getString(FirebaseAnalytics.Param.CONTENT_TYPE))
            }
            if (index % 2 == 0) compose.onNodeWithTag("back").performClick()
            else compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithTag("home-grid").assertExists()
            compose.runOnIdle {
                assertEquals("Home", screens().last())
                assertEquals("Back", clicks().last())
            }
        }
        compose.runOnIdle {
            assertEquals(15, screens().size)
            assertEquals(14, clicks().size)
            assertTrue("Debug must not initialize production Firebase", FirebaseApp.getApps(compose.activity).isEmpty())
        }
    }

    @Test fun recreatedPlaceholderRetainsDestinationWithoutReplayingClick() {
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("placeholder").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("placeholder").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf("AdminUsers"), clicks())
            assertEquals(listOf("Home", "AdminUsers", "AdminUsers"), screens())
        }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("home-grid").assertExists()
    }

    @Test fun nativeLocaleResourcesRemainReadableInBothDirectionsAtLargeFont() {
        for ((language, title, placeholder) in listOf(
            Triple("he", "נהל משתמשים", "עדיין לא מומש"),
            Triple("en", "Manage users", "Not implemented yet"),
        )) {
            compose.runOnUiThread {
                val context = compose.activity.createConfigurationContext(
                    Configuration(compose.activity.resources.configuration).apply {
                        setLocale(Locale(language))
                        fontScale = 2f
                    })
                compose.activity.setContent {
                    CompositionLocalProvider(LocalContext provides context,
                        LocalDensity provides Density(context.resources.displayMetrics.density, 2f),
                        LocalLayoutDirection provides if (language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        MaterialTheme { AdminHome(MainActivity.traceOverride!!) }
                    }
                }
            }
            compose.onNodeWithText(title).assertExists()
            compose.waitForIdle()
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
                File(compose.activity.filesDir, "admin-home-$language-font2.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
            }
            compose.onNodeWithTag("AdminUsers").performClick()
            compose.onNodeWithText(placeholder).assertIsDisplayed()
            compose.onNodeWithTag("back").performClick()
        }
    }

    private fun screens() = events.filter { it.first == FirebaseAnalytics.Event.SCREEN_VIEW }
        .map { it.second.getString(FirebaseAnalytics.Param.SCREEN_NAME) }
    private fun clicks() = events.filter { it.first == FirebaseAnalytics.Event.SELECT_CONTENT }
        .map { it.second.getString(FirebaseAnalytics.Param.ITEM_ID) }
}
