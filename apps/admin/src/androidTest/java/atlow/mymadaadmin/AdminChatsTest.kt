package atlow.mymadaadmin

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import dev.mymada.ui.AppTypography
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import java.io.Closeable
import java.util.Locale

internal class ChatsFixture : AdminChatsBackend {
    val calls = mutableListOf<Pair<ChatFilter, String?>>()
    var changed: ((Long?, Boolean) -> Unit)? = null
    var revision = 1L
    var fetch: (ChatFilter, String?) -> Task<ChatPage> = { _, after ->
        val start = after?.toInt() ?: 0
        Tasks.forResult(ChatPage((start until minOf(start + 50, 105)).map {
            AdminChat("$it", "Person $it", "Latest message $it", 1700000000000, "installation", false)
        }, if (start < 100) "${start + 50}" else null, revision))
    }
    override fun page(filter: ChatFilter, after: String?): Task<ChatPage> {
        calls += filter to after
        return fetch(filter, after)
    }
    override fun observe(changed: (Long?, Boolean) -> Unit): Closeable {
        this.changed = changed
        return Closeable { this.changed = null }
    }
}

class AdminChatsTest {
    private lateinit var backend: ChatsFixture
    private lateinit var auth: AdminSessionFixture
    private val compose = createAndroidComposeRule<MainActivity>()
    private val fixture = object : ExternalResource() {
        override fun before() {
            backend = ChatsFixture()
            auth = AdminSessionFixture()
            MainActivity.sessionOverride = auth.session
            MainActivity.traceOverride = { _, _ -> }
            MainActivity.chatsOverride = { backend }
        }
        override fun after() {
            MainActivity.chatsOverride = null
            MainActivity.sessionOverride = null
            MainActivity.traceOverride = null
        }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(fixture).around(compose)
    private fun open() {
        compose.onNodeWithTag("home-grid").performScrollToIndex(4)
        compose.onNodeWithTag("ChatAdmin").performClick()
        compose.onNodeWithTag("chats-screen").assertIsDisplayed()
    }

    @Test fun rootListIsReadOnlyBoundedAndFiltersResetPagination() {
        open()
        compose.onNodeWithTag("chat-filter-all").assertIsSelected()
        compose.onNodeWithTag("chat-0").assertIsDisplayed().assertHasNoClickAction()
        compose.runOnIdle { assertEquals(listOf(ChatFilter.All to null), backend.calls) }
        compose.onNodeWithTag("chats-list").performScrollToIndex(47)
        compose.waitUntil { backend.calls.any { it.second == "50" } }
        compose.onNodeWithTag("chats-list").performScrollToIndex(99)
        compose.waitUntil { backend.calls.any { it.second == "100" } }
        compose.onNodeWithTag("chats-list").performScrollToIndex(104)
        compose.runOnIdle { assertEquals(3, backend.calls.size) }
        for (filter in ChatFilter.entries.drop(1)) {
            compose.onNodeWithTag("chat-filter-${filter.wire}").performScrollTo().performClick()
            compose.onNodeWithTag("chat-0").assertIsDisplayed()
            compose.runOnIdle { assertEquals(filter to null, backend.calls.last()) }
        }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
    }

    @Test fun pullRefreshLiveUpdatesAndRecreationPreserveLoadedWindow() {
        open()
        compose.onNodeWithTag("chats-list").performTouchInput { swipeDown() }
        compose.waitUntil { backend.calls.size >= 2 }
        compose.onNodeWithTag("chats-list").performScrollToIndex(47)
        compose.waitUntil { backend.calls.any { it.second == "50" } }
        compose.onNodeWithTag("chats-list").performScrollToIndex(60)
        val store = auth.session.navigation.chats!!
        compose.runOnIdle { backend.revision = 2; backend.changed!!(2, true) }
        compose.waitUntil { !store.loading }
        compose.onNodeWithTag("chat-60").assertIsDisplayed()
        compose.runOnIdle { assertEquals(100, store.rows.size) }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("chat-60").assertIsDisplayed()
        compose.runOnIdle { assertSame(store, auth.session.navigation.chats) }
        val calls = backend.calls.size
        compose.runOnIdle { backend.changed!!(2, true) }
        compose.runOnIdle { assertEquals(calls, backend.calls.size) }
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        val beforeResume = backend.calls.size
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        compose.waitUntil { backend.calls.size > beforeResume }
        compose.onNodeWithTag("chat-60").assertIsDisplayed()
        compose.runOnIdle {
            auth.account = AdminAccount("another") { Tasks.forResult("another") }
            auth.session.refresh()
        }
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
        compose.onNodeWithTag("chat-60").assertDoesNotExist()
    }

    @Test fun oldFilterCallbacksAreDiscardedAndLiveChangeDuringLoadIsNotLost() {
        val delayed = TaskCompletionSource<ChatPage>()
        backend.fetch = { _, _ -> delayed.task }
        open()
        compose.onNodeWithTag("chat-filter-unread").performScrollTo().performClick()
        val current = TaskCompletionSource<ChatPage>()
        compose.runOnIdle {
            backend.fetch = { _, _ -> current.task }
            auth.session.navigation.chats!!.refresh()
            delayed.setResult(ChatPage(listOf(AdminChat("stale", null, null, null, null, null)), null, 1))
            backend.changed!!(3, true)
        }
        compose.onNodeWithTag("chat-stale").assertDoesNotExist()
        compose.runOnIdle {
            backend.fetch = { _, _ -> Tasks.forResult(ChatPage(
                listOf(AdminChat("new", "Updated", "new message", null, "installation", false)), null, 3)) }
            current.setResult(ChatPage(emptyList(), null, 2))
        }
        compose.onNodeWithTag("chat-new").assertIsDisplayed()
        compose.onNodeWithTag("chat-filter-unread").assertIsSelected()
    }

    @Test fun offlineRefreshKeepsRowsButPermissionDenialClearsThem() {
        open()
        val store = auth.session.navigation.chats!!
        compose.runOnIdle {
            backend.changed!!(null, false)
            backend.fetch = { _, _ -> Tasks.forException(IllegalStateException("offline")) }
            store.refresh()
        }
        compose.onNodeWithTag("chats-offline").assertIsDisplayed()
        compose.onNodeWithTag("chat-0").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(R.string.chats_failed, store.error)
            backend.fetch = { _, _ -> Tasks.forException(AdminApiException(403)) }
            store.retry()
        }
        compose.onNodeWithTag("chat-0").assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.requests_denied)).assertIsDisplayed()
    }

    @Test fun emptyListHasAccessibleRefreshAndBilingualLargeFontCards() {
        backend.fetch = { _, _ -> Tasks.forResult(ChatPage(emptyList(), null, 1)) }
        open()
        compose.onNodeWithText(compose.activity.getString(R.string.chats_empty)).assertIsDisplayed()
        val calls = backend.calls.size
        val actions = compose.onNodeWithTag("chats-list").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { assertTrue(actions.single().action()) }
        compose.waitUntil { backend.calls.size > calls }
        for (language in listOf("en", "he")) {
            compose.runOnUiThread {
                backend.fetch = { _, _ -> Tasks.forResult(ChatPage(
                    listOf(AdminChat("visible", "שם ארוך / Long name", "Latest message / הודעה אחרונה",
                        1700000000000, "installation", false)), null, 1)) }
                val context = compose.activity.createConfigurationContext(
                    Configuration(compose.activity.resources.configuration).apply { setLocale(Locale(language)); fontScale = 2f })
                val store = AdminChats(backend)
                compose.activity.setContent {
                    CompositionLocalProvider(LocalContext provides context,
                        LocalDensity provides Density(context.resources.displayMetrics.density, 2f),
                        LocalLayoutDirection provides if (language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        MaterialTheme(typography = AppTypography) { AdminChatsScreen(store) }
                    }
                }
            }
            compose.onNodeWithTag("chat-visible").assertIsDisplayed()
            compose.onNode(hasText(if (language == "en") "Waiting response" else "ממתינות לתגובה") and
                hasAnyAncestor(hasTestTag("chat-visible")), useUnmergedTree = true).assertIsDisplayed()
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            val directory = java.io.File(compose.activity.getExternalFilesDir(null), "admin-chats").apply { mkdirs() }
            java.io.File(directory, "$language-font2.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }
}
