package atlow.mymadaadmin

import androidx.compose.ui.test.*
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.mymada.ui.AppBrand
import dev.mymada.ui.MyMadaTheme
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.font.FontWeight
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import java.io.Closeable

internal fun SemanticsNodeInteraction.captureAccess(name: String) {
    val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    val bitmap = captureToImage().asAndroidBitmap()
    java.io.File(files, "access-$name.png").outputStream().use {
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
    }
}

internal fun MainActivity.expectedEmail(address: String) =
    if (resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
        "\u2066$address\u2069" else address

internal fun AndroidComposeTestRule<*, MainActivity>.accessContent(language: String, scale: Float,
    content: @androidx.compose.runtime.Composable () -> Unit) {
    runOnUiThread {
        val config = android.content.res.Configuration(activity.resources.configuration).apply {
            setLocale(java.util.Locale(language))
            fontScale = scale
        }
        val context = activity.createConfigurationContext(config)
        activity.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides config,
                LocalDensity provides Density(context.resources.displayMetrics.density, scale),
                LocalLayoutDirection provides if (language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                MyMadaTheme(AppBrand.Admin, darkTheme = (language == "he") == (scale == 2f)) {
                    androidx.compose.material3.Surface(content = content)
                }
            }
        }
    }
}

internal class RequestsFixture : ActivationRequestsBackend {
    val calls = mutableListOf<Pair<RequestFilter, String?>>()
    val decisions = mutableListOf<Pair<String, String>>()
    var changed: ((Long?, Boolean) -> Unit)? = null
    var canApprove = true
    var details: (String) -> Task<ActivationRequest> = { Tasks.forResult(row(it)) }
    var fetch: (RequestFilter, String?) -> Task<RequestPage> = { filter, after ->
        val start = after?.toInt() ?: 0
        Tasks.forResult(RequestPage((start until minOf(start + 50, 105)).map {
            row("$it", filter.wire.takeUnless { it == "all" } ?: "pending")
        }, if (start < 100) "${start + 50}" else null, 1))
    }
    fun row(id: String, state: String = "pending") = ActivationRequest(id, "Requester $id",
        "$id@example.test", "Full request reason $id", state, 1700000000000, canApprove = canApprove)
    override fun page(filter: RequestFilter, after: String?): Task<RequestPage> {
        calls += filter to after
        return fetch(filter, after)
    }
    override fun detail(id: String) = details(id)
    override fun review(id: String, decision: String, reason: String): Task<ActivationRequest> {
        decisions += decision to reason
        return Tasks.forResult(row(id, decision).copy(canApprove = false))
    }
    override fun observe(changed: (Long?, Boolean) -> Unit): Closeable {
        assertNull("Overlapping request observers", this.changed)
        this.changed = changed
        return Closeable { this.changed = null }
    }
}

class ActivationRequestsTest {
    private lateinit var backend: RequestsFixture
    private lateinit var auth: AdminSessionFixture
    private val compose = createAndroidComposeRule<MainActivity>()
    private val fixture = object : ExternalResource() {
        override fun before() {
            backend = RequestsFixture()
            auth = AdminSessionFixture()
            MainActivity.sessionOverride = auth.session
            MainActivity.traceOverride = { _, _ -> }
            MainActivity.requestsOverride = { backend }
        }
        override fun after() {
            MainActivity.requestsOverride = null
            MainActivity.sessionOverride = null
            MainActivity.traceOverride = null
        }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(fixture).around(compose)

    @Test fun reviewActionsStayAccessibleAndRejectionRequiresConfirmation() {
        for (language in listOf("he", "en")) for (scale in listOf(1f, 2f)) {
            val fake = RequestsFixture()
            val store = ActivationRequests(fake)
            compose.accessContent(language, scale) { ActivationRequestsScreen(store) }
            compose.onNodeWithTag("request-0").assertIsDisplayed()
            compose.onRoot().captureAccess("requests-$language-$scale")
            compose.onNodeWithTag("request-0").performClick()
            compose.onNodeWithTag("approve").assertIsDisplayed()
            compose.onNodeWithTag("reject").assertIsDisplayed()
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithTag("access-contact")
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            val start = layout.layoutInput.text.text.indexOf("0@example.test")
            assertTrue(layout.getBoundingBox(start).left < layout.getBoundingBox(start + 1).left)
            assertTrue(layout.getBoundingBox(start + 1).left < layout.getBoundingBox(start + 2).left)
            compose.onRoot().captureAccess("review-$language-$scale")
            compose.onNodeWithTag("reject").performClick()
            compose.onNode(isDialog()).captureAccess("reject-$language-$scale")
            compose.runOnIdle { assertTrue(fake.decisions.isEmpty()) }
            compose.onNodeWithTag("confirm-review").performScrollTo().performClick()
            compose.onNodeWithTag("reject").assertDoesNotExist()
            compose.runOnIdle { assertEquals(listOf("rejected" to ""), fake.decisions) }
        }
    }

    @Test fun pendingDefaultLoadsOnlyNearEndAndFiltersResetTheCursor() {
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("filter-pending").assertIsSelected()
        compose.onNodeWithTag("request-0").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(RequestFilter.Pending to null), backend.calls) }
        compose.onNodeWithTag("requests-list").performScrollToIndex(47)
        compose.waitUntil { backend.calls.any { it.second == "50" } }
        compose.onNodeWithTag("requests-list").performScrollToIndex(99)
        compose.waitUntil { backend.calls.any { it.second == "100" } }
        compose.onNodeWithTag("requests-list").performScrollToIndex(104)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(3, backend.calls.size) }
        compose.onNodeWithTag("filter-rejected").performScrollTo().performClick()
        compose.onNodeWithTag("filter-rejected").assertIsSelected()
        compose.onNodeWithTag("request-0").assertIsDisplayed()
        compose.runOnIdle { assertEquals(RequestFilter.Rejected to null, backend.calls.last()) }
    }

    @Test fun detailsReviewConfirmationAndReadOnlyPermissions() {
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("request-0").performClick()
        compose.onNodeWithText("Full request reason 0", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("review-reason").performScrollTo().performTextInput("Checked")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("approve").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(backend.decisions.isEmpty()) }
        compose.onNodeWithTag("confirm-review").performClick()
        compose.waitUntil { backend.decisions.size == 1 }
        compose.onNodeWithTag("approve").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("approved" to "Checked", backend.decisions.single())
            backend.canApprove = false
        }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("request-0").performClick()
        compose.onNodeWithTag("approve").assertDoesNotExist()
        compose.onNodeWithTag("reject").assertDoesNotExist()
    }

    @Test fun offlineSignalKeepsDetailAndNewRevisionPreservesOnlyTheSelectedDraft() {
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("request-0").performClick()
        compose.onNodeWithTag("review-reason").performScrollTo().performTextInput("Checked")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        val reload = TaskCompletionSource<ActivationRequest>()
        compose.runOnIdle {
            backend.details = { reload.task }
            backend.changed!!(null, false)
            assertEquals(1, backend.calls.size)
        }
        compose.onNodeWithTag("review-reason").assertTextContains("Checked")
        compose.runOnIdle { backend.changed!!(2, true) }
        compose.onNodeWithTag("approve").assertDoesNotExist()
        compose.runOnIdle {
            reload.setResult(backend.row("0"))
            backend.details = { Tasks.forResult(backend.row(it)) }
        }
        compose.onNodeWithTag("review-reason").assertTextContains("Checked")
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("request-1").performClick()
        compose.onNodeWithTag("review-reason").assert(hasText("Checked").not())
    }

    @Test fun toolbarAndSystemBackRestoreFilteredScrollBeforeHome() {
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("filter-rejected").performScrollTo().performClick()
        compose.onNodeWithTag("requests-list").performScrollToIndex(20)
        val top = compose.onNodeWithTag("request-20").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("request-20").performClick()
        compose.onNodeWithTag("requests-list-back").assertDoesNotExist()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("filter-rejected").assertIsSelected()
        assertEquals(top, compose.onNodeWithTag("request-20").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithTag("request-20").performClick()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("filter-rejected").assertIsSelected()
        compose.onNodeWithTag("request-20").assertIsDisplayed()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
        compose.runOnIdle { assertNull(backend.changed) }
    }

    @Test fun recreationRetainsFilterScrollAndSelectedDetailForSameSession() {
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("filter-rejected").performScrollTo().performClick()
        compose.onNodeWithTag("requests-list").performScrollToIndex(20)
        compose.onNodeWithTag("request-20").performClick()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Full request reason 20", substring = true).assertIsDisplayed()
        for ((orientation, expected) in listOf(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to android.content.res.Configuration.ORIENTATION_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to android.content.res.Configuration.ORIENTATION_PORTRAIT)) {
            compose.runOnUiThread { compose.activity.requestedOrientation = orientation }
            compose.waitUntil(5_000) { compose.activity.resources.configuration.orientation == expected }
            compose.onNodeWithText("Full request reason 20", substring = true).assertExists()
        }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("filter-rejected").assertIsSelected()
        compose.onNodeWithTag("request-20").assertIsDisplayed()
        compose.runOnIdle {
            auth.account = AdminAccount("another") { Tasks.forResult("another") }
            auth.session.refresh()
        }
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
        compose.onNodeWithTag("request-20").assertDoesNotExist()
    }

    @Test fun detailsLabelFieldsAndDatesAndShowReviewerNameOrLocalizedFallback() {
        backend.details = { Tasks.forResult(backend.row(it, "approved").copy(reviewedAt = 1700000001000,
            reviewerName = "Reviewer Name", decisionReason = "Verified", expiresAt = 1700259201000)) }
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("request-0").performClick()
        compose.onNodeWithTag("request-status").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.requests_approved)).assertIsDisplayed()
        compose.onNodeWithTag("access-contact").assertTextEquals(compose.activity.expectedEmail("0@example.test"))
        compose.onNodeWithTag("request-field-${R.string.requests_request_reason}")
            .assertTextEquals("${compose.activity.getString(R.string.requests_request_reason)} Full request reason 0")
        val date = compose.onNodeWithTag("request-field-${R.string.requests_created}")
            .fetchSemanticsNode().config[SemanticsProperties.Text].single()
        val label = compose.activity.getString(R.string.requests_created)
        assertEquals(label.length, date.spanStyles.single { it.item.fontWeight == FontWeight.Bold }.end)
        assertTrue(date.length > label.length)
        compose.onNodeWithTag("request-field-${R.string.requests_reviewer}").performScrollTo()
            .assertTextEquals("${compose.activity.getString(R.string.requests_reviewer)} Reviewer Name")
        compose.onNodeWithTag("request-field-${R.string.requests_expires}").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Verified", substring = true).assertIsDisplayed()
        compose.onRoot().captureAccess("history")
        compose.onNodeWithTag("back").performClick()
        compose.runOnIdle {
            backend.details = { Tasks.forResult(backend.row(it, "rejected").copy(reviewedAt = 1700000001000)) }
        }
        compose.onNodeWithTag("request-0").performClick()
        compose.onNodeWithTag("request-field-${R.string.requests_reviewer}").performScrollTo()
            .assertTextEquals("${compose.activity.getString(R.string.requests_reviewer)} ${compose.activity.getString(R.string.requests_unknown_reviewer)}")
    }

    @Test fun sameUserForegroundRevalidationRetainsDetailFilterAndScrollButDenialClearsThem() {
        compose.onNodeWithTag("AdminCodes").performClick()
        val observer = compose.runOnIdle { requireNotNull(backend.changed) }
        compose.onNodeWithTag("filter-rejected").performScrollTo().performClick()
        compose.onNodeWithTag("requests-list").performScrollToIndex(20)
        compose.onNodeWithTag("request-20").performClick()
        val check = TaskCompletionSource<Unit>()
        compose.runOnIdle {
            assertSame(observer, backend.changed)
            auth.authorize = { check.task }
        }
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.runOnUiThread { assertNull(backend.changed) }
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        compose.onNodeWithTag("session-rechecking").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(LoginState.Rechecking, auth.session.state)
            assertNull(backend.changed)
            assertNull(auth.session.account())
            assertTrue(backend.decisions.isEmpty())
            check.setResult(Unit)
        }
        compose.onNodeWithTag("request-detail").assertIsDisplayed()
        compose.runOnIdle { assertNotNull(backend.changed) }
        compose.onNodeWithText("Full request reason 20", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("filter-rejected").assertIsSelected()
        compose.onNodeWithTag("request-20").assertIsDisplayed()
        compose.onNodeWithTag("request-20").performClick()
        compose.runOnIdle {
            auth.authorize = { Tasks.forException(AdminApiException(403)) }
            auth.session.refresh()
        }
        compose.onNodeWithTag("request-detail").assertDoesNotExist()
        compose.runOnIdle {
            auth.account = AdminAccount("b") { Tasks.forResult("b-bearer") }
            auth.authorize = { Tasks.forResult(Unit) }
            auth.session.refresh()
        }
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("filter-pending").assertIsSelected()
        compose.onNodeWithTag("request-0").assertIsDisplayed()
        compose.onNodeWithTag("request-detail").assertDoesNotExist()
        compose.onNodeWithTag("request-0").performClick()
        val otherAccount = TaskCompletionSource<Unit>()
        compose.runOnIdle {
            auth.account = AdminAccount("c") { Tasks.forResult("c-bearer") }
            auth.authorize = { otherAccount.task }
            auth.session.refresh()
        }
        compose.onNodeWithTag("requests-screen").assertDoesNotExist()
        compose.runOnIdle { otherAccount.setResult(Unit) }
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
    }

    @Test fun pullAtTopRefreshesCurrentFilterInsteadOfAppending() {
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("filter-rejected").performScrollTo().performClick()
        compose.onNodeWithTag("requests-refresh").assertDoesNotExist()
        compose.onNodeWithTag("requests-list").performScrollToIndex(47)
        compose.waitUntil { backend.calls.any { it == RequestFilter.Rejected to "50" } }
        val paged = backend.calls.size
        pullDown()
        compose.runOnIdle { assertEquals("Dragging within the list must only scroll", paged, backend.calls.size) }
        compose.onNodeWithTag("requests-list").performScrollToIndex(0)
        val refreshed = TaskCompletionSource<RequestPage>()
        compose.runOnIdle { backend.fetch = { _, _ -> refreshed.task } }
        val before = backend.calls.size
        val list = compose.onNodeWithTag("requests-list")
        list.performTouchInput {
            down(percentOffset(.5f, .1f))
            for (step in 2..9) moveTo(percentOffset(.5f, step / 10f), delayMillis = 40)
        }
        compose.onNodeWithText(compose.activity.getString(dev.mymada.ui.R.string.update_release)).assertIsDisplayed()
        compose.onRoot().captureAccess("requests-release")
        list.performTouchInput { up() }
        compose.waitUntil { backend.calls.size == before + 1 }
        compose.onNodeWithTag("request-0").assertIsDisplayed()
        compose.onNodeWithTag("requests-loading").assertDoesNotExist()
        val status = compose.onNodeWithText(compose.activity.getString(dev.mymada.ui.R.string.update_running))
        assertTrue(status.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.bottom <=
            compose.onNodeWithTag("filter-rejected").fetchSemanticsNode().boundsInRoot.top)
        compose.onRoot().captureAccess("requests-updating")
        compose.runOnIdle {
            assertEquals(RequestFilter.Rejected to null, backend.calls.last())
            refreshed.setResult(RequestPage(listOf(backend.row("replacement", "rejected")), null, 2))
        }
        compose.onNodeWithTag("filter-rejected").assertIsSelected()
        compose.onNodeWithTag("request-replacement").assertIsDisplayed()
        compose.onNodeWithTag("request-0").assertDoesNotExist()
        compose.onNodeWithTag("request-50").assertDoesNotExist()
        compose.runOnIdle { assertEquals(before + 1, backend.calls.size) }
    }

    @Test fun emptyAndFailedListsCanBePulledAndHaveNamedAccessibleRefresh() {
        backend.fetch = { _, _ -> Tasks.forResult(RequestPage(emptyList(), null, 1)) }
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.requests_empty)).assertIsDisplayed()
        compose.onRoot().captureAccess("requests-empty")
        compose.runOnIdle { backend.fetch = { _, _ -> Tasks.forException(IllegalStateException("offline")) } }
        pullDown()
        compose.onNodeWithTag("requests-retry").assertIsDisplayed()
        compose.runOnIdle {
            backend.fetch = { _, _ -> Tasks.forResult(RequestPage(listOf(backend.row("recovered")), null, 2)) }
        }
        pullDown()
        compose.onNodeWithTag("request-recovered").assertIsDisplayed()
        val before = backend.calls.size
        val actions = compose.onNodeWithTag("requests-list").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle {
            assertTrue(actions.single { it.label == compose.activity.getString(R.string.requests_refresh) }.action())
        }
        compose.runOnIdle { assertEquals(before + 1, backend.calls.size) }
        compose.onNodeWithTag("filter-pending").assertIsSelected()
    }

    @Test fun refreshRetainsRowsAndInvalidatesInFlightAppendUntilReplacementArrives() {
        val fake = RequestsFixture()
        val store = ActivationRequests(fake)
        val append = TaskCompletionSource<RequestPage>()
        val first = TaskCompletionSource<RequestPage>()
        main { store.refresh() }
        main {
            fake.fetch = { _, _ -> append.task }
            store.loadMore()
            assertTrue(store.loading)
            assertFalse(store.refreshing)
            fake.fetch = { _, _ -> first.task }
            store.refresh()
            assertTrue(store.refreshing)
        }
        main { append.setResult(RequestPage(listOf(fake.row("stale")), null, 1)) }
        main {
            assertTrue(store.refreshing)
            assertEquals((0 until 50).map { it.toString() }, store.rows.map { it.id })
            first.setResult(RequestPage(listOf(fake.row("fresh")), null, 2))
        }
        main {
            assertFalse(store.refreshing)
            assertEquals(listOf("fresh"), store.rows.map { it.id })
            assertEquals(RequestFilter.Pending, store.filter)
            fake.fetch = { _, _ -> Tasks.forException(java.io.IOException()) }
            store.refresh()
        }
        main {
            assertEquals(listOf("fresh"), store.rows.map { it.id })
            fake.fetch = { _, _ -> Tasks.forException(AdminApiException(403)) }
            store.refresh()
        }
        main { assertTrue(store.rows.isEmpty()) }
    }

    private fun pullDown() {
        compose.onNodeWithTag("requests-list").performTouchInput {
            swipe(start = androidx.compose.ui.geometry.Offset(centerX, height * .1f),
                end = androidx.compose.ui.geometry.Offset(centerX, height * .9f), durationMillis = 600)
        }
        compose.waitForIdle()
    }

    @Test fun pageErrorsRetryAndLiveChangesRefreshWithoutDownloadingHistory() {
        backend.fetch = { _, _ -> Tasks.forException(IllegalStateException("offline")) }
        compose.onNodeWithTag("AdminCodes").performClick()
        compose.onNodeWithTag("requests-retry").assertIsDisplayed()
        compose.runOnIdle {
            backend.fetch = { _, _ -> Tasks.forResult(RequestPage(listOf(backend.row("only")), null, 4)) }
        }
        compose.onNodeWithTag("requests-retry").performClick()
        compose.onNodeWithTag("request-only").assertIsDisplayed()
        compose.runOnIdle {
            backend.fetch = { _, _ -> Tasks.forResult(RequestPage(listOf(backend.row("new")), null, 5)) }
            backend.changed!!(5, true)
        }
        compose.onNodeWithTag("request-new").assertIsDisplayed()
        compose.onNodeWithTag("request-only").assertDoesNotExist()
    }

    @Test fun oldFilterCallbacksAreIgnoredAndStaleCursorsRestart() {
        val pending = TaskCompletionSource<RequestPage>()
        val fake = RequestsFixture()
        val store = ActivationRequests(fake)
        main {
            fake.fetch = { _, _ -> pending.task }
            store.refresh()
            fake.fetch = { _, _ -> Tasks.forResult(RequestPage(listOf(fake.row("rejected", "rejected")), null, 3)) }
            store.selectFilter(RequestFilter.Rejected)
        }
        main { pending.setResult(RequestPage(listOf(fake.row("stale")), "50", 1)) }
        main {
            assertEquals(listOf("rejected"), store.rows.map { it.id })
            fake.fetch = { _, after ->
                if (after != null) Tasks.forException(AdminApiException(409))
                else Tasks.forResult(RequestPage(listOf(fake.row("fresh")), "next", 4))
            }
            store.selectFilter(RequestFilter.All)
        }
        main { store.loadMore() }
        main {
            assertEquals(listOf("fresh"), store.rows.map { it.id })
            assertEquals(RequestFilter.All to null, fake.calls.last())
            fake.canApprove = false
            store.openDetail("fresh")
        }
        main { store.review("approved", ""); assertTrue(fake.decisions.isEmpty()) }
    }
    private fun main(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
}
