package atlow.mymadaadmin

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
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
import dev.mymada.ui.AppBrand
import dev.mymada.ui.MyMadaTheme
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import java.io.Closeable
import java.util.Locale

internal class ChatsFixture : AdminChatsBackend {
    var unreadCount = 0
    var unreadCalls = 0
    var count: () -> Task<UnreadCount> = { Tasks.forResult(UnreadCount(unreadCount, revision)) }
    val searches = mutableListOf<String>()
    val deletions = mutableListOf<Pair<String, String>>()
    override fun unread(): Task<UnreadCount> {
        unreadCalls++
        return count()
    }
    override fun delete(room: String, id: String): Task<String> {
        deletions += room to id
        thread = thread.copy(messages = emptyList(), next = null)
        return Tasks.forResult("accepted")
    }
    val reads = mutableListOf<Pair<String, Long>>()
    val replies = mutableListOf<Triple<String, String, String>>()
    var thread = ThreadPage("Person 0", listOf(ThreadMessage("latest", "Hello", "installation", 123)),
        "latest", 1, canReply = true, seen = false)
    var read: (String?) -> Task<ThreadPage> = { before ->
        Tasks.forResult(if (before == null) thread else thread.copy(
            messages = listOf(ThreadMessage("old", "Earlier", "admin", null, "Dana")), next = null))
    }
    var respond: () -> Task<String> = { Tasks.forResult("accepted") }
    override fun messages(room: String, before: String?) = read(before)
    override fun seen(room: String, revision: Long): Task<Boolean> {
        reads += room to revision
        thread = thread.copy(seen = true)
        return Tasks.forResult(true)
    }
    override fun reply(room: String, id: String, text: String): Task<String> {
        replies += Triple(room, id, text)
        return respond()
    }
    val calls = mutableListOf<Pair<ChatFilter, String?>>()
    var changed: ((Long?, Boolean) -> Unit)? = null
    var revision = 1L
    var fetch: (ChatFilter, String?) -> Task<ChatPage> = { _, after ->
        val start = after?.toInt() ?: 0
        Tasks.forResult(ChatPage((start until minOf(start + 50, 105)).map {
            AdminChat("$it", "Person $it", "Latest message $it", 1700000000000, "installation", false)
        }, if (start < 100) "${start + 50}" else null, revision))
    }
    override fun page(filter: ChatFilter, after: String?, search: String): Task<ChatPage> {
        searches += search
        calls += filter to after
        return fetch(filter, after)
    }
    override fun observe(changed: (Long?, Boolean) -> Unit): Closeable {
        assertNull("Overlapping chat observers", this.changed)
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
            auth = AdminSessionFixture().apply { grants = setOf("chat:view_all") }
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
        compose.onNodeWithTag("home-grid").performScrollToKey("ChatAdmin")
        compose.onNodeWithTag("ChatAdmin").performClick()
        compose.onNodeWithTag("chats-screen").assertIsDisplayed()
    }

    @Test fun chatObserverFollowsAuthorizationThroughConversationAndBack() {
        open()
        val observer = compose.runOnIdle { requireNotNull(backend.changed) }
        compose.onNodeWithTag("chat-0").performClick()
        val check = TaskCompletionSource<Unit>()
        compose.runOnIdle {
            assertSame(observer, backend.changed)
            auth.authorize = { check.task }
            auth.session.refresh()
        }
        compose.onNodeWithTag("session-rechecking").assertIsDisplayed()
        compose.runOnIdle {
            assertNull(backend.changed)
            check.setResult(Unit)
        }
        compose.onNodeWithTag("conversation-messages").assertIsDisplayed()
        compose.runOnIdle { assertNotNull(backend.changed) }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("back").performClick()
        compose.runOnIdle { assertNull(backend.changed) }
    }

    @Test fun searchClearAndConfirmedDeleteOnlyWithGrant() {
        backend.thread = backend.thread.copy(canDelete = true)
        open()
        val query = compose.onNodeWithTag("search-query")
        val clear = compose.onNodeWithTag("search-clear")
        query.assertDoesNotExist()
        compose.onNodeWithTag("chat-search").performClick()
        query.assertIsFocused().performTextInput(" hello ")
        compose.waitUntil { backend.searches.lastOrNull() == "hello" }
        clear.performClick()
        query.assertIsFocused()
        compose.waitUntil { backend.searches.lastOrNull() == "" }
        clear.performClick()
        query.assertDoesNotExist()
        compose.onNodeWithTag("chat-search").performClick()
        query.performTextInput("pending")
        compose.onNodeWithTag("back").assertDoesNotExist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("chat-search").assertIsDisplayed()
        compose.runOnIdle { assertEquals("", backend.searches.last()) }
        compose.onNodeWithTag("chat-0").performClick()
        compose.onNodeWithTag("chat-delete").performClick()
        compose.onNodeWithTag("chat-delete-confirm").assertTextEquals(compose.activity.getString(R.string.chat_delete_both))
        capture("admin-delete", compose.onNode(isDialog()))
        compose.onNodeWithTag("chat-delete-cancel").performClick()
        compose.runOnIdle { assertTrue(backend.deletions.isEmpty()) }
        compose.onNodeWithTag("chat-delete").performClick()
        compose.onNodeWithTag("chat-delete-confirm").performClick()
        compose.runOnIdle { assertEquals("0", backend.deletions.single().first) }
        compose.onNodeWithText("Hello").assertDoesNotExist()
        compose.onNodeWithTag("chat-delete").assertDoesNotExist()
    }

    @Test fun genericHintRefreshesHomeAndIgnoresSignedOutOrRevokingSessions() {
        val data = mapOf("event" to "admin_chat")
        assertNull(AdminAlert.resolve(data, null, null))
        assertNull(AdminAlert.resolve(data, "admin", "admin"))
        assertNull(AdminAlert.resolve(mapOf("event" to "other"), "admin", null))
        assertEquals(AdminAlert.Chat, AdminAlert.resolve(data, "admin", null))
        compose.onNodeWithTag("home-grid").performScrollToKey("ChatAdmin")
        compose.runOnIdle {
            backend.unreadCount = 53
            AdminMessagingService.incoming.value++
        }
        compose.onNodeWithText(compose.activity.getString(R.string.chat_unread_count, 53),
            useUnmergedTree = true).assertIsDisplayed()
        val chats = compose.onNodeWithTag("ChatAdmin").fetchSemanticsNode().boundsInRoot
        val requests = compose.onNodeWithTag("AdminCodes").fetchSemanticsNode().boundsInRoot
        val users = compose.onNodeWithTag("AdminUsers").fetchSemanticsNode().boundsInRoot
        assertTrue(chats.bottom <= requests.top)
        assertTrue(chats.width > requests.width)
        assertEquals(requests.top, users.top, 1f)
        assertEquals(requests.bottom, users.bottom, 1f)
    }

    @Test fun homeRetainsUnreadAcrossNavigationAndRecheckUntilANewerRevision() {
        val title = compose.activity.getString(R.string.chat_unread_count, 53)
        compose.onNodeWithTag("home-grid").performScrollToKey("ChatAdmin")
        compose.runOnIdle {
            backend.unreadCount = 53
            AdminMessagingService.incoming.value++
        }
        compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
        val calls = compose.runOnIdle { backend.unreadCalls }
        open()
        compose.runOnIdle { backend.changed!!(backend.revision, true) }
        compose.onNodeWithTag("back").performClick()
        compose.runOnIdle { auth.session.refresh() }
        compose.onNodeWithTag("home-grid").performScrollToKey("ChatAdmin")
        compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(calls, backend.unreadCalls) }
        open()
        val refresh = TaskCompletionSource<UnreadCount>()
        compose.runOnIdle {
            backend.count = { refresh.task }
            backend.changed!!(++backend.revision, true)
        }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("home-grid").performScrollToKey("ChatAdmin")
        compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(calls + 1, backend.unreadCalls)
            refresh.setException(java.io.IOException())
        }
        compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle {
            auth.grants = setOf("codes:view")
            auth.session.refresh()
        }
        compose.onNodeWithText(title, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun openReadOlderLiveReplyRetryAndBackPreserveFilter() {
        open()
        compose.onNodeWithTag("chat-filter-unread").performScrollTo().performClick()
        compose.onNodeWithTag("chat-0").performClick()
        compose.onNodeWithText("Hello").assertIsDisplayed()
        compose.waitUntil { backend.reads.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf("0" to 1L), backend.reads) }
        compose.onNodeWithText("Earlier").assertIsDisplayed()
        compose.onNodeWithText("Dana").assertIsDisplayed()
        compose.runOnIdle {
            backend.thread = backend.thread.copy(revision = 2, seen = false,
                messages = listOf(ThreadMessage("second", "שלום", "installation", 124)) + backend.thread.messages)
            backend.changed!!(2, true)
            backend.respond = { Tasks.forException(java.io.IOException()) }
        }
        compose.onNodeWithText("שלום").assertIsDisplayed()
        compose.waitUntil { backend.reads.contains("0" to 2L) }
        compose.onNodeWithTag("conversation-draft").performTextInput("Reply")
        compose.onNodeWithTag("conversation-send").performClick()
        compose.onNodeWithTag("conversation-draft").assertTextContains("Reply")
        compose.runOnIdle { backend.respond = { Tasks.forResult("accepted") } }
        compose.onNodeWithTag("conversation-send").performClick()
        compose.runOnIdle {
            assertEquals(2, backend.replies.size)
            assertEquals(backend.replies.first(), backend.replies.last())
            assertEquals("0", backend.replies.first().first)
            assertEquals("Reply", backend.replies.first().third)
        }
        compose.onNodeWithText("Reply").assertDoesNotExist()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("chat-filter-unread").assertIsSelected()
    }

    private fun capture(screen: String, node: SemanticsNodeInteraction = compose.onRoot()) {
        val image = node.captureToImage().asAndroidBitmap()
        java.io.File(compose.activity.filesDir, "$screen.png").outputStream().use {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun conversationRefreshKeepsHistoryAndDraftWhenOffline() {
        open()
        compose.onNodeWithTag("chat-0").assertIsDisplayed()
        capture("admin-inbox")
        compose.onNodeWithTag("chat-0").performClick()
        compose.onNodeWithText("Earlier").assertIsDisplayed()
        capture("admin-conversation")
        val label = compose.activity.getString(R.string.requests_refresh)
        compose.onNodeWithText(label).assertDoesNotExist()
        val draft = compose.onNodeWithTag("conversation-draft")
        val field = draft.fetchSemanticsNode().boundsInRoot
        val send = compose.onNodeWithTag("conversation-send").fetchSemanticsNode().boundsInRoot
        assertEquals(field.center.y, send.center.y, 1f)
        assertEquals(field.height, send.height, 1f)
        draft.performTextInput("Unsent")
        val action = compose.onNodeWithTag("conversation-messages")
            .fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals(label, action.label)
        compose.runOnIdle {
            backend.read = { Tasks.forException(java.io.IOException()) }
            assertTrue(action.action())
        }
        compose.onNodeWithText(compose.activity.getString(R.string.chats_failed)).assertExists()
        compose.onNodeWithText("Hello").assertExists()
        draft.assertTextContains("Unsent")
        compose.runOnIdle { assertTrue(backend.replies.isEmpty()) }
    }

    @Test fun scrollingLoadsHistoryAndHeldReadsNeverGateAnOutgoingReply() {
        val older = TaskCompletionSource<ThreadPage>()
        val receipt = TaskCompletionSource<String>()
        val reads = mutableListOf<String?>()
        val first = backend.thread.copy(messages = (1..20).map {
            ThreadMessage("m$it", "Message $it", "installation", 123)
        }, next = "m20", seen = true, viewerName = "Alex")
        val refresh = TaskCompletionSource<ThreadPage>()
        backend.read = { cursor ->
            reads += cursor
            when {
                cursor != null -> older.task
                reads.size == 1 -> Tasks.forResult(first)
                else -> refresh.task
            }
        }
        backend.respond = { receipt.task }
        open()
        compose.onNodeWithTag("chat-0").performClick()
        compose.onNodeWithText("Message 1").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf<String?>(null), reads) }
        compose.onNodeWithTag("conversation-messages").performScrollToIndex(19)
        compose.waitUntil { reads.contains("m20") }
        compose.onNodeWithTag("conversation-draft").performTextInput("Fast reply")
        compose.onNodeWithTag("conversation-send").performClick()
        val id = compose.runOnIdle {
            assertEquals(listOf(null, "m20"), reads)
            backend.replies.single().second
        }
        // The IME can still be resizing the window after Compose idles. Both requests stay held.
        val bubble = compose.onNodeWithTag("message-$id")
        compose.waitUntil(timeoutMillis = 2_000) { bubble.isDisplayed() }
        bubble.assertIsDisplayed()
        compose.onNodeWithText("Alex").assertIsDisplayed()
        compose.runOnIdle { receipt.setResult("accepted") }
        compose.waitUntil { reads.size == 3 }
        compose.runOnIdle {
            older.setResult(first.copy(messages = listOf(ThreadMessage("old", "Stale", "admin", null)), next = null))
        }
        bubble.assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.chat_sent)).assertIsDisplayed()
        compose.runOnIdle {
            refresh.setResult(first.copy(revision = 2, messages =
                listOf(ThreadMessage(id, "Fast reply", "admin", 124)) + first.messages))
        }
        compose.onAllNodesWithText("Fast reply").assertCountEquals(1)
        compose.onNodeWithText("Stale").assertDoesNotExist()
    }

    @Test fun readerCannotReplyAndRevocationClearsHistory() {
        backend.thread = backend.thread.copy(canReply = false)
        open()
        compose.onNodeWithTag("chat-0").performClick()
        compose.onNodeWithText("Hello").assertIsDisplayed()
        compose.onNodeWithTag("conversation-draft").assertDoesNotExist()
        compose.onNodeWithTag("chat-delete").assertDoesNotExist()
        compose.runOnIdle {
            backend.read = { Tasks.forException(AdminApiException(403)) }
            backend.changed!!(3, true)
        }
        compose.onNodeWithText("Hello").assertDoesNotExist()
        compose.onNodeWithTag("conversation-send").assertDoesNotExist()
    }

    @Test fun rootListIsBoundedAndFiltersResetPagination() {
        open()
        compose.onNodeWithTag("chat-filter-all").assertIsSelected()
        compose.onNodeWithTag("chat-0").assertIsDisplayed().assertHasClickAction()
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
        val pending = TaskCompletionSource<ChatPage>()
        val fetch = backend.fetch
        compose.runOnIdle { backend.fetch = { _, _ -> pending.task } }
        compose.onNodeWithTag("chats-list").performTouchInput { swipeDown() }
        compose.waitUntil { backend.calls.size >= 2 }
        compose.onNodeWithText(compose.activity.getString(dev.mymada.ui.R.string.update_running)).assertIsDisplayed()
        capture("admin-refresh")
        compose.runOnIdle {
            backend.fetch = fetch
            pending.setResult(fetch(ChatFilter.All, null).result)
        }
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
        compose.runOnUiThread { assertNull(backend.changed) }
        val beforeResume = backend.calls.size
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        compose.waitUntil { backend.calls.size > beforeResume }
        compose.onNodeWithTag("chat-60").assertIsDisplayed()
        compose.runOnIdle {
            assertNotNull(backend.changed)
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
        compose.onNodeWithTag("chat-search").performClick()
        compose.onNodeWithTag("search-query").performTextInput("no match")
        compose.onNodeWithTag("search-query").performImeAction()
        compose.waitUntil { backend.searches.lastOrNull() == "no match" }
        compose.onNodeWithText(compose.activity.getString(R.string.chat_no_results)).assertIsDisplayed()
        capture("admin-search-empty")
        for (language in listOf("en", "he")) for (scale in listOf(1f, 2f)) {
            compose.runOnUiThread {
                backend.fetch = { _, _ -> Tasks.forResult(ChatPage(
                    listOf(AdminChat("visible", "שם ארוך / Long name", "Latest message / הודעה אחרונה",
                        1700000000000, "installation", false)), null, 1)) }
                val activity = compose.activity
                val context = activity.createConfigurationContext(
                    Configuration(compose.activity.resources.configuration).apply { setLocale(Locale(language)); fontScale = scale })
                backend.thread = backend.thread.copy(canDelete = true)
                val store = AdminChats(backend)
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context,
                        LocalDensity provides Density(context.resources.displayMetrics.density, scale),
                        LocalLayoutDirection provides if (language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        MyMadaTheme(AppBrand.Admin, darkTheme = (language == "he") == (scale == 2f)) {
                            AdminChatScaffold(store, authorized = true, back = store::closeConversation, select = {})
                        }
                    }
                }
            }
            compose.onNodeWithTag("chat-visible").assertIsDisplayed()
            compose.onNodeWithText("visible", useUnmergedTree = true).assertDoesNotExist()
            compose.onNode(hasText(if (language == "en") "Awaiting reply" else "ממתינה למענה") and
                hasAnyAncestor(hasTestTag("chat-visible")), useUnmergedTree = true).assertIsDisplayed()
            if (scale == 1f) {
                capture("admin-inbox-$language")
                compose.onNodeWithTag("chat-visible").performClick()
                compose.onNodeWithTag("chat-delete").assertIsDisplayed()
                val reply = compose.onNodeWithTag("message-old").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val incoming = compose.onNodeWithTag("message-latest").fetchSemanticsNode().boundsInRoot
                assertEquals(language == "he", reply.left > incoming.left)
                capture("admin-conversation-$language")
                continue
            }
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            val directory = java.io.File(compose.activity.getExternalFilesDir(null), "admin-chats").apply { mkdirs() }
            java.io.File(directory, "$language-font2.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }
}
