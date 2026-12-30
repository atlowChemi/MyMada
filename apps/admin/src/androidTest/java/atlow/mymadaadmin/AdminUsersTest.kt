package atlow.mymadaadmin

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.tasks.TaskCompletionSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain

class AdminUsersTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var auth: AdminSessionFixture
    private val calls = mutableListOf<String?>()
    private val writes = mutableListOf<Pair<AdminUser, Set<String>>>()
    private var grants = setOf("admin_permissions:view", "admin_permissions:add", "admin_permissions:delete", "codes:view")
    private var saved = setOf("codes:view")
    private var writeError: Exception? = null
    private var actor = "actor"
    private var email: String? = "admin@example.test"
    private var displayName: (String) -> String = { "Admin $it" }
    private val names = mutableListOf<String>()
    private var fetch: ((String?) -> Task<AdminUserPage>)? = null
    private val backend = object : AdminUsersBackend {
        override fun page(filter: UserFilter, after: String?): Task<AdminUserPage> {
            calls += after
            fetch?.let { return it(after) }
            val start = after?.toInt() ?: 0
            return Tasks.forResult(AdminUserPage((start until minOf(start + 50, 105)).map {
                AdminDirectoryEntry(user = AdminUser("$it", displayName("$it"), saved, "revision", email))
            }, if (start < 100) "${start + 50}" else null))
        }
        override fun detail(uid: String) = Tasks.forResult(AdminUserDetail(
            AdminUser(uid, displayName(uid), saved, "revision", email), actor, grants))
        override fun rename(name: String): Task<Unit> {
            names += name
            return Tasks.forResult(Unit)
        }
        override fun save(user: AdminUser, grants: Set<String>): Task<Unit> {
            writes += user to grants
            writeError?.let { return Tasks.forException(it) }
            saved = grants
            return Tasks.forResult(Unit)
        }
    }
    private val fixture = object : ExternalResource() {
        override fun before() {
            auth = AdminSessionFixture()
            MainActivity.sessionOverride = auth.session
            MainActivity.traceOverride = { _, _ -> }
            MainActivity.usersOverride = { backend }
        }
        override fun after() {
            MainActivity.usersOverride = null
            MainActivity.sessionOverride = null
            MainActivity.traceOverride = null
        }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(fixture).around(compose)

    @Test fun boundedPagesAndDetailBackRetainScroll() {
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("user-0").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf<String?>(null), calls) }
        compose.onNodeWithTag("users-list").performScrollToIndex(49)
        compose.waitUntil { "50" in calls }
        compose.onNodeWithTag("users-list").performScrollToIndex(70)
        compose.onNodeWithTag("user-70").performClick()
        compose.onNodeWithText("Admin 70").assertIsDisplayed()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("user-70").assertIsDisplayed()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
    }

    @Test fun dictionaryApprovalRequiresViewingAndVitalsCanBeGrantedIndependently() {
        val additions = setOf("dictionary:view", "dictionary:approve", "vitals:write")
        grants += additions
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("user-0").performClick()
        detailNode("grant-dictionary:approve").assertIsNotEnabled()
        detailNode("grant-vitals:write").performClick()
        detailNode("grant-dictionary:view").performClick()
        detailNode("grant-dictionary:approve").performClick()
        detailNode("grant-dictionary:view").assertIsOn().assertIsNotEnabled()
        compose.onNodeWithTag("users-save").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(writes.isEmpty()) }
        compose.onNode(isDialog()).captureAccess("permission-changes")
        compose.onNodeWithTag("users-confirm").performScrollTo().performClick()
        compose.waitUntil { writes.isNotEmpty() }
        compose.runOnIdle { assertEquals(additions + "codes:view", writes.single().second) }
    }

    @Test fun permissionsAreGatedAndConflictRequiresReload() {
        writeError = AdminApiException(409)
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("user-0").performClick()
        detailNode("grant-chat:reply").assertIsNotEnabled()
        detailNode("grant-codes:view").performClick()
        compose.onNodeWithTag("users-save").assertIsDisplayed().performClick()
        compose.onNodeWithTag("users-confirm").performScrollTo().performClick()
        compose.waitUntil { writes.size == 1 }
        compose.onNodeWithText(compose.activity.getString(R.string.requests_conflict)).assertIsDisplayed()
        compose.onNodeWithTag("users-save").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("revision", writes.single().first.revision)
            assertTrue(writes.single().second.isEmpty())
        }
    }

    @Test fun staleCallbacksAndSelfEditsCannotChangeCurrentState() {
        val pending = mutableListOf<TaskCompletionSource<AdminUserPage>>()
        lateinit var store: AdminUsers
        compose.runOnIdle {
            store = AdminUsers(object : AdminUsersBackend {
                override fun page(filter: UserFilter, after: String?): Task<AdminUserPage> =
                    TaskCompletionSource<AdminUserPage>().also { pending += it }.task
                override fun detail(uid: String) = Tasks.forResult(AdminUserDetail(
                    AdminUser(uid, null, setOf("codes:view"), "revision"), uid, grants))
                override fun save(user: AdminUser, grants: Set<String>): Task<Unit> = error("Self write")
            })
            store.refresh()
            store.refresh()
            pending[1].setResult(AdminUserPage(listOf(AdminDirectoryEntry(user = AdminUser("new", null, emptySet(), ""))), null))
        }
        compose.waitUntil { store.rows.singleOrNull()?.uid == "new" }
        compose.runOnIdle {
            pending[0].setResult(AdminUserPage(listOf(AdminDirectoryEntry(user = AdminUser("old", null, emptySet(), ""))), null))
            store.open("self")
        }
        compose.waitUntil { store.detail != null }
        compose.runOnIdle {
            assertEquals("new", store.rows.single().uid)
            assertFalse(store.canChange("codes:view"))
            store.toggle("codes:view")
            store.save()
            assertEquals(setOf("codes:view"), store.draft)
        }
    }

    @Test fun pullRefreshReplacesPagesAndSeparatesAppendLoading() {
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("user-0").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.requests_refresh)).assertDoesNotExist()
        val append = TaskCompletionSource<AdminUserPage>()
        compose.runOnIdle { fetch = { append.task } }
        compose.onNodeWithTag("users-list").performScrollToIndex(49)
        compose.waitUntil { "50" in calls }
        compose.onNodeWithTag("users-list").performScrollToNode(hasTestTag("users-loading"))
        compose.onNodeWithTag("users-loading").assertIsDisplayed()
        val paged = calls.size
        pullDown()
        compose.runOnIdle { assertEquals("A drag within the list only scrolls", paged, calls.size) }
        compose.onNodeWithTag("users-list").performScrollToIndex(0)
        val first = TaskCompletionSource<AdminUserPage>()
        compose.runOnIdle { fetch = { first.task } }
        pullDown()
        compose.waitUntil { calls.size == paged + 1 }
        compose.onNodeWithTag("users-loading").assertDoesNotExist()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assertCountEquals(1)
        compose.runOnIdle {
            assertNull(calls.last())
            append.setResult(AdminUserPage(listOf(AdminDirectoryEntry(user = AdminUser("stale", null, emptySet(), ""))), null))
        }
        compose.onNodeWithTag("user-stale").assertDoesNotExist()
        compose.runOnIdle {
            first.setResult(AdminUserPage(listOf(AdminDirectoryEntry(user = AdminUser("fresh", "Fresh", emptySet(), ""))), null))
        }
        compose.onNodeWithTag("user-fresh").assertIsDisplayed()
        compose.onNodeWithTag("user-0").assertDoesNotExist()
        compose.runOnIdle { assertEquals(paged + 1, calls.size) }
    }

    @Test fun emptyAndFailedListsSupportPullAndNamedAccessibleRefresh() {
        fetch = { Tasks.forResult(AdminUserPage(emptyList(), null)) }
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.users_empty)).assertIsDisplayed()
        compose.runOnIdle { fetch = { Tasks.forException(IllegalStateException("offline")) } }
        pullDown()
        compose.onNodeWithText(compose.activity.getString(R.string.requests_failed)).assertIsDisplayed()
        compose.runOnIdle {
            fetch = { Tasks.forResult(AdminUserPage(listOf(AdminDirectoryEntry(user = AdminUser("recovered", null, emptySet(), ""))), null)) }
        }
        pullDown()
        compose.onNodeWithTag("user-recovered").assertIsDisplayed()
        val before = calls.size
        val actions = compose.onNodeWithTag("users-list").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle {
            assertTrue(actions.single { it.label == compose.activity.getString(R.string.requests_refresh) }.action())
        }
        compose.runOnIdle { assertEquals(before + 1, calls.size) }
    }

    private fun pullDown() {
        compose.onNodeWithTag("users-list").performTouchInput {
            swipe(start = androidx.compose.ui.geometry.Offset(centerX, height * .1f),
                end = androidx.compose.ui.geometry.Offset(centerX, height * .9f), durationMillis = 600)
        }
        compose.waitForIdle()
    }

    private fun detailNode(tag: String): SemanticsNodeInteraction {
        // Lazy items outside the viewport may not exist until the container scrolls.
        compose.onNodeWithTag("user-detail").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    @Test fun recreationRetainsDetailAndScrollButDenialAndAccountSwitchClearIt() {
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("users-list").performScrollToIndex(20)
        compose.onNodeWithTag("user-20").performClick()
        var checks = 0
        compose.runOnIdle { auth.authorize = { checks++; Tasks.forResult(Unit) } }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Admin 20").assertIsDisplayed()
        for ((orientation, expected) in listOf(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to android.content.res.Configuration.ORIENTATION_LANDSCAPE,
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to android.content.res.Configuration.ORIENTATION_PORTRAIT)) {
            compose.runOnUiThread { compose.activity.requestedOrientation = orientation }
            compose.waitUntil(5_000) { compose.activity.resources.configuration.orientation == expected }
            compose.onNodeWithText("Admin 20").assertIsDisplayed()
        }
        compose.runOnIdle { assertEquals(0, checks) }
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("user-20").assertIsDisplayed()
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        compose.runOnIdle { assertTrue("Foreground entry still rechecks authority", checks > 0) }
        compose.onNodeWithTag("user-20").assertIsDisplayed()
        compose.runOnIdle {
            auth.authorize = { Tasks.forException(AdminApiException(403)) }
            auth.session.refresh()
        }
        compose.onNodeWithTag("users-screen").assertDoesNotExist()
        compose.runOnIdle {
            assertNull(auth.session.navigation.users)
            auth.account = AdminAccount("other") { Tasks.forResult("other") }
            auth.authorize = { Tasks.forResult(Unit) }
            auth.session.refresh()
        }
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
        compose.onNodeWithTag("user-20").assertDoesNotExist()
    }

    @Test fun hiddenVolunteerGrantSurvivesEditingAndDisabledRowsExplainRules() {
        saved = setOf("codes:view", "dispatch:read")
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.permission_codes_view)).assertDoesNotExist()
        compose.onNodeWithTag("user-0").performClick()
        compose.onNodeWithTag("grant-dispatch:read").assertDoesNotExist()
        detailNode("grant-chat:reply").assertIsNotEnabled()
        compose.onAllNodesWithText(compose.activity.getString(R.string.users_need_possession)).onFirst().assertExists()
        detailNode("grant-codes:view").performClick()
        compose.onNodeWithTag("users-save").assertIsDisplayed().performClick()
        compose.onNodeWithTag("users-confirm").performScrollTo().performClick()
        compose.waitUntil { writes.isNotEmpty() }
        compose.runOnIdle { assertEquals(setOf("dispatch:read"), writes.single().second) }
    }

    @Test fun selfRenameDoesNotEnablePermissionEditing() {
        actor = "0"
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("user-0").performClick()
        compose.onNodeWithTag("profile-page").assertIsDisplayed()
        compose.onNodeWithTag("profile-name").performTextReplacement("Chosen name")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("profile-save").performClick()
        compose.waitUntil { names.isNotEmpty() }
        compose.onNodeWithTag("profile-grant-codes:view").assertExists().assertHasNoClickAction()
        compose.onNodeWithTag("grant-codes:view").assertDoesNotExist()
        compose.onNodeWithTag("users-save").assertDoesNotExist()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithText("Chosen name").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("Chosen name"), names); assertTrue(writes.isEmpty()) }
    }

    @Test fun cardsAndDetailsShowContactAndReadableSecondaryIdWithMissingEmailFallback() {
        compose.onNodeWithTag("AdminUsers").performClick()
        val emailLabel = compose.activity.getString(R.string.users_email, compose.activity.expectedEmail("admin@example.test"))
        compose.onNode(hasText(emailLabel) and hasAnyAncestor(hasTestTag("user-0")), useUnmergedTree = true)
            .assertTextEquals(emailLabel)
        compose.onNodeWithTag("user-0").performClick()
        val contact = compose.onNodeWithTag("user-email-0").assertTextEquals(emailLabel).assertIsDisplayed()
        val id = compose.onNodeWithTag("user-id-0").assertTextEquals("0").assertIsDisplayed()
        val contactLayouts = mutableListOf<TextLayoutResult>()
        val idLayouts = mutableListOf<TextLayoutResult>()
        contact.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(contactLayouts) }
        id.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(idLayouts) }
        val idStyle = idLayouts.single().layoutInput.style
        val contactStyle = contactLayouts.single().layoutInput.style
        assertTrue("ID must be smaller than contact body text", idStyle.fontSize.value < contactStyle.fontSize.value)
        assertNotEquals("ID must have a secondary text color", contactStyle.color, idStyle.color)
        val background = id.captureToImage().toPixelMap()[0, 0]
        assertTrue("Secondary ID must meet normal-text contrast",
            androidx.core.graphics.ColorUtils.calculateContrast(idStyle.color.toArgb(), background.toArgb()) >= 4.5)
        for (missing in listOf(null, "")) {
            compose.onNodeWithTag("back").performClick()
            compose.runOnIdle { email = missing }
            compose.onNodeWithTag("user-0").performClick()
            compose.onNodeWithTag("user-email-0")
                .assertTextEquals(compose.activity.getString(R.string.users_no_email)).assertIsDisplayed()
        }
    }

    @Test fun signedInAccountMarkerUsesUidEvenWithMatchingNamesAndEmails() {
        actor = "a"
        displayName = { "Same name" }
        fetch = {
            Tasks.forResult(AdminUserPage(listOf("a", "other").map {
                AdminDirectoryEntry(user = AdminUser(it, displayName(it), saved, "revision", email))
            }, null))
        }
        compose.onNodeWithTag("AdminUsers").performClick()
        val label = compose.activity.getString(R.string.users_you)
        compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("user-self-a")), useUnmergedTree = true)
            .assertTextEquals(label).assertIsDisplayed()
        compose.onNodeWithTag("user-self-other", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("user-a").performClick()
        compose.onNodeWithText(label).assertIsDisplayed()
        val badge = compose.onNodeWithTag("user-badge-a").captureToImage().toPixelMap()
        val fill = badge[badge.width / 2, 1]
        val page = compose.onNodeWithTag("profile-page").captureToImage().toPixelMap()[0, 0]
        assertNotEquals("Signed-in badge has a filled container", page, fill)
        val badgeLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(badgeLayouts) }
        assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(
            badgeLayouts.single().layoutInput.style.color.toArgb(), fill.toArgb()) >= 4.5)
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("user-other").performClick()
        compose.onNodeWithText("Same name").assertIsDisplayed()
        compose.onNodeWithText(label).assertDoesNotExist()
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun disabledPermissionSpacingAndHitTargetFollowBothLayoutDirections() {
        grants = setOf("admin_permissions:view")
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("user-0").performClick()
        val manager = compose.activity.getSystemService(android.app.LocaleManager::class.java)
        val previous = manager.applicationLocales
        try {
            for (language in listOf("en", "he")) {
                compose.runOnUiThread { manager.applicationLocales = android.os.LocaleList.forLanguageTags(language) }
                compose.waitUntil(5_000) { compose.activity.resources.configuration.locales[0].language == language }
                detailNode("grant-codes:view").assertIsNotEnabled().assertHeightIsAtLeast(48.dp)
                val checkbox = compose.onNodeWithTag("grant-check-codes:view", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val text = compose.onNodeWithTag("grant-text-codes:view", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val gap = if (language == "he") checkbox.left - text.right else text.left - checkbox.right
                assertTrue("Checkbox/text spacing must remain visible in $language",
                    gap >= 11 * compose.activity.resources.displayMetrics.density)
            }
        } finally {
            compose.runOnUiThread { manager.applicationLocales = previous }
        }
    }

    @Test fun disabledReasonsFollowAddDeletePossessionAndPrerequisites() {
        val store = AdminUsers(backend)
        fun openWith(actorGrants: Set<String>, targetGrants: Set<String>) {
            compose.runOnIdle { grants = actorGrants; saved = targetGrants; store.open("target") }
            compose.waitUntil { store.detail != null }
        }
        openWith(setOf("admin_permissions:view"), setOf("codes:view"))
        compose.runOnIdle {
            assertEquals(R.string.users_need_delete, store.disabledReason("codes:view"))
            assertEquals(R.string.users_need_add, store.disabledReason("codes:approve"))
        }
        val manager = setOf("admin_permissions:view", "admin_permissions:add", "admin_permissions:delete", "codes:view", "codes:approve")
        openWith(manager, setOf("codes:view", "codes:approve"))
        compose.runOnIdle {
            assertEquals(R.string.users_remove_dependents, store.disabledReason("codes:view"))
            store.toggle("codes:approve")
            assertTrue(store.canChange("codes:view"))
            store.toggle("codes:view")
            assertEquals(R.string.users_add_prerequisite, store.disabledReason("codes:approve"))
            assertEquals(R.string.users_need_possession, store.disabledReason("chat:reply"))
            store.toggle("dispatch:read")
            assertFalse("dispatch:read" in store.draft)
        }
    }

    @Test fun groupedEditorKeepsSaveVisibleAndShowsPrerequisitesInBothDirections() {
        for (language in listOf("he", "en")) for (scale in listOf(1f, 2f)) {
            val store = AdminUsers(backend)
            compose.accessContent(language, scale) { AdminUsersScreen(store) }
            compose.onNodeWithTag("user-0").assertIsDisplayed()
            compose.onRoot().captureAccess("users-$language-$scale")
            compose.onNodeWithTag("user-0").performClick()
            compose.onNodeWithTag("users-save").assertIsDisplayed().assertIsNotEnabled()
            compose.onRoot().captureAccess("permissions-$language-$scale")
            detailNode("grant-codes:view").performClick()
            compose.onNodeWithTag("users-save").assertIsDisplayed().assertIsEnabled()
            detailNode("grant-admin_permissions:invite").assertIsNotEnabled()
            compose.onRoot().captureAccess("permissions-end-$language-$scale")
        }
        assertTrue(writes.isEmpty())
    }
}
