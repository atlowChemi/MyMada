package atlow.chemi.mymada.integrations

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.R
import atlow.chemi.mymada.codeC
import atlow.chemi.mymada.helpers.LocalHelper
import com.google.android.gms.tasks.Tasks
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class IntegrationErrorPresentationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun incompleteEntryAndIncorrectCompleteCodeHaveDistinctErrorsAndNeverGrantAccess() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val preferences = context.getSharedPreferences("Settings", 0)
        preferences.edit().putBoolean("realM", false)
            .putString(ActivationContract.REQUEST_KEY, "12345678-1234-4234-8234-123456789abc").commit()
        instrumentation.runOnMainSync { LocalHelper.setLocale(context, "en") }
        var calls = 0
        val backend = object : OfflineActivationBackend() {
            override fun token() = error("No token operation expected")
            override fun request(payload: Map<String, Any>) = error("No write expected")
            override fun activate(key: String, code: String) = Tasks.forResult(ActivationContract.Result.INVALID).also {
                calls++
                assertEquals("1234", code)
            }
        }
        ActivityScenario.launch(codeC::class.java).use { scenario ->
            scenario.onActivity { ViewModelProvider(it)[ActivationModel::class.java].backend = backend }
            compose.onNodeWithTag("activation-digit-0").performTextReplacement("1")
            compose.onNodeWithTag("activation-digit-1").performTextReplacement("2")
            compose.onNodeWithTag("activation-submit").performClick()
            compose.onNodeWithText(context.getString(R.string.err)).assertIsDisplayed()
            compose.onNodeWithTag("integration-error-message").assertTextEquals(context.getString(R.string.activationCodeIncomplete))
            assertEquals(0, calls)
            scenario.recreate()
            compose.onNodeWithTag("integration-error-message").assertTextEquals(context.getString(R.string.activationCodeIncomplete))
            // Espresso may select the unfocused activity root during dialog restoration.
            // Wait for the error in the active window, then send a real system Back.
            // Compose virtual nodes must be traversed; the provider's text-search API
            // does not enumerate them.
            fun containsError(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                if (node == null) return false
                if (node.isVisibleToUser && node.text?.toString() == context.getString(R.string.activationCodeIncomplete)) return true
                return (0 until node.childCount).any { containsError(node.getChild(it)) }
            }
            compose.waitUntil(5_000) {
                containsError(instrumentation.uiAutomation.rootInActiveWindow)
            }
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onNodeWithTag("integration-error-message").assertIsDisplayed()
            compose.onNodeWithTag("integration-error-confirm").performClick()
            compose.onNodeWithTag("activation-digit-2").performTextReplacement("3")
            compose.onNodeWithTag("activation-digit-3").performTextReplacement("4")
            compose.onNodeWithTag("activation-submit").performClick()
            compose.onNodeWithText(context.getString(R.string.err)).assertIsDisplayed()
            compose.onNodeWithTag("integration-error-message").assertTextEquals(context.getString(R.string.codeBad))
            assertEquals(1, calls)
            assertFalse(preferences.getBoolean("realM", false))
            compose.onNodeWithTag("integration-error-confirm").performClick()
        }
    }
}
