package atlow.mymadaadmin

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import java.util.UUID

class AdminInvitationsTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var auth: AdminSessionFixture
    private var grants = setOf("admin_permissions:view", "admin_permissions:invite", "admin_permissions:delete", "codes:view", "codes:approve")
    private var rows = emptyList<AdminInvitation>()
    private var users = emptyList<AdminUser>()
    private val sent = mutableListOf<Triple<String, String, Set<String>>>()
    private val resends = mutableListOf<String>()
    private val pages = mutableListOf<Pair<UserFilter, String?>>()
    private var writeError: Exception? = null
    private val backend = object : AdminInvitationsBackend {
        override fun detail(id: String) = Tasks.forResult(AdminInvitationDetail(rows.single { it.id == id }, "a", grants))
        override fun create(id: String, email: String, grants: Set<String>): Task<Unit> {
            sent += Triple(id, email, grants)
            writeError?.let { return Tasks.forException(it) }
            rows = rows + AdminInvitation(id, email, "a", grants, "pending", System.currentTimeMillis() + 259200000, false, false, 0)
            return Tasks.forResult(Unit)
        }
        override fun resend(id: String, operation: String): Task<Unit> {
            resends += operation
            return writeError?.let { Tasks.forException(it) } ?: Tasks.forResult(Unit)
        }
        override fun revoke(id: String): Task<Unit> {
            rows = rows.map { if (it.id == id) it.copy(status = "revoked") else it }
            return Tasks.forResult(Unit)
        }
    }
    private val fixture = object : ExternalResource() {
        override fun before() {
            auth = AdminSessionFixture()
            MainActivity.sessionOverride = auth.session
            MainActivity.traceOverride = { _, _ -> }
            MainActivity.invitationsOverride = { backend }
            MainActivity.usersOverride = {
                object : AdminUsersBackend {
                    override fun page(filter: UserFilter, after: String?): Task<AdminUserPage> {
                        pages += filter to after
                        val entries = (users.map { AdminDirectoryEntry(user = it) } + rows.map { AdminDirectoryEntry(invitation = it) })
                            .filter { filter == UserFilter.All || (filter == UserFilter.Users && it.user != null) ||
                                it.invitation?.status == filter.wire }
                        val start = after?.toInt() ?: 0
                        return Tasks.forResult(AdminUserPage(entries.drop(start).take(50),
                            if (start + 50 < entries.size) "${start + 50}" else null, "a", grants))
                    }
                    override fun detail(uid: String) = Tasks.forResult(AdminUserDetail(users.single { it.uid == uid }, "a", grants))
                    override fun save(user: AdminUser, grants: Set<String>): Task<Unit> = error("No permission write")
                }
            }
        }
        override fun after() {
            MainActivity.sessionOverride = null; MainActivity.traceOverride = null
            MainActivity.invitationsOverride = null; MainActivity.usersOverride = null
        }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(fixture).around(compose)

    private fun openList() {
        compose.onNodeWithTag("AdminUsers").performClick()
    }

    private fun confirmInvitation() {
        compose.onNodeWithTag("invitation-confirm").performScrollTo().assertIsDisplayed().performClick()
    }

    @Test fun expiredLinkReplacementRequiresConfirmationAndCurrentAuthority() {
        rows = listOf(AdminInvitation("old", "old@example.test", "a", setOf("codes:view"),
            "expired", 1700000000000, false, true, 0))
        openList()
        compose.onNodeWithTag("invitation-old").performClick()
        compose.onNodeWithTag("invite-resend-old").performScrollTo().performClick()
        compose.onNodeWithTag("invitation-dismiss").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(resends.isEmpty()) }
        compose.onNodeWithTag("invite-resend-old").performClick()
        compose.onNode(isDialog()).captureAccess("resend")
        confirmInvitation()
        compose.waitUntil { resends.size == 1 }
        compose.runOnIdle {
            val store = requireNotNull(auth.session.navigation.invitations)
            store.authority("a", grants - "admin_permissions:invite")
        }
        compose.onNodeWithTag("invite-resend-old").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("invite-revoke-old").performScrollTo().assertIsNotEnabled()
    }

    @Test fun invitationDetailsShowDeliveryAndOwnerAtBothTextSizes() {
        rows = listOf(AdminInvitation("review", "invite@example.test", "other", setOf("codes:view"),
            "pending", 1800000000000, true, false, 0))
        for (language in listOf("he", "en")) for (scale in listOf(1f, 2f)) {
            val store = AdminInvitations(backend)
            compose.runOnIdle { store.open("review") }
            compose.accessContent(language, scale) { AdminInvitationsScreen(store) }
            compose.onNodeWithText("invite@example.test", substring = true).assertIsDisplayed()
            compose.onRoot().captureAccess("invitation-$language-$scale")
            compose.onNodeWithTag("invite-resend-review").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithTag("invite-revoke-review").performScrollTo().assertIsEnabled()
        }
    }

    @Test fun userCategoryBadgesKeepExactLabelsContrastAndOwnAccountAtLargeFont() {
        users = listOf(AdminUser("a", "Account name", setOf("codes:view"), "r", "contact@example.test"))
        rows = listOf("pending", "accepted", "expired", "revoked").map {
            AdminInvitation(it, "$it@example.test", "a", setOf("codes:view"), it, 9999999999999, false, false, 0)
        }
        for (language in listOf("en", "he")) {
            val store = AdminUsers(requireNotNull(MainActivity.usersOverride).invoke())
            lateinit var context: android.content.Context
            compose.runOnUiThread {
                context = compose.activity.createConfigurationContext(
                    android.content.res.Configuration(compose.activity.resources.configuration).apply {
                        setLocale(java.util.Locale(language)); fontScale = 2f
                    })
                compose.activity.setContent {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalContext provides context,
                        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
                            context.resources.displayMetrics.density, 2f),
                        androidx.compose.ui.platform.LocalLayoutDirection provides
                            if (language == "he") androidx.compose.ui.unit.LayoutDirection.Rtl
                            else androidx.compose.ui.unit.LayoutDirection.Ltr) {
                        dev.mymada.ui.MyMadaTheme(dev.mymada.ui.AppBrand.Admin, darkTheme = language == "he") {
                            AdminUsersScreen(store, androidx.compose.ui.Modifier.width(280.dp), currentUid = "a")
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { store.entries.isNotEmpty() }
            compose.onNodeWithTag("users-list").performScrollToIndex(0)
            java.io.File(compose.activity.filesDir, "user-badges-$language-font2.txt")
                .writeText(compose.onRoot(useUnmergedTree = true).printToString())
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { image ->
                java.io.File(compose.activity.filesDir, "user-badges-$language-font2.png").outputStream().use {
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                image.recycle()
            }
            // The clickable list card merges its identity/status descendants.
            // Inspect the actual child nodes, as the identity list tests do.
            compose.onNodeWithTag("user-badge-a", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("user-category-users", useUnmergedTree = true).assertIsDisplayed()
            compose.onNode(hasText("contact@example.test", substring = true) and hasAnyAncestor(hasTestTag("user-a")),
                useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText("a", useUnmergedTree = true).assertDoesNotExist()
            for ((index, filter) in UserFilter.entries.filter { it != UserFilter.All }.withIndex()) {
                compose.onNodeWithTag("users-list").performScrollToIndex(index)
                val tag = if (filter == UserFilter.Users) "user-a" else "invitation-${filter.wire}"
                val card = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                val badge = compose.onNodeWithTag("user-category-${filter.wire}", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val label = compose.onNode(hasText(context.getString(filter.label)) and
                    hasAnyAncestor(hasTestTag("user-category-${filter.wire}")), useUnmergedTree = true).assertExists()
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                label.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val pixels = compose.onNodeWithTag("user-category-${filter.wire}", useUnmergedTree = true)
                    .captureToImage().toPixelMap()
                assertTrue("${filter.wire} text contrast", androidx.core.graphics.ColorUtils.calculateContrast(
                    layouts.single().layoutInput.style.color.toArgb(), pixels[pixels.width / 2, 1].toArgb()) >= 4.5)
                assertTrue("Badge wraps within card", badge.left >= card.left && badge.right <= card.right)
                assertTrue("Badge stays within card", badge.top >= card.top && badge.bottom <= card.bottom)
            }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun usersInvitationActionBelowListClearsLastRowAndOpensForm() {
        users = (0..11).map { AdminUser("$it", "Admin $it", setOf("codes:view"), "revision", "user$it@example.test") }
        compose.onNodeWithTag("AdminUsers").performClick()
        val manager = compose.activity.getSystemService(android.app.LocaleManager::class.java)
        val previous = manager.applicationLocales
        try {
            for (language in listOf("en", "he")) {
                compose.runOnUiThread { manager.applicationLocales = android.os.LocaleList.forLanguageTags(language) }
                compose.waitUntil(5_000) { compose.activity.resources.configuration.locales[0].language == language }
                compose.onNodeWithTag("open-invitations").assertDoesNotExist()
                compose.onAllNodesWithTag("invitation-new").assertCountEquals(1)
                val action = compose.onNodeWithTag("invitation-new").assertIsDisplayed().assertIsEnabled()
                val button = action.fetchSemanticsNode().boundsInRoot
                val list = compose.onNodeWithTag("users-list").fetchSemanticsNode().boundsInRoot
                assertTrue(list.bottom < button.top)
                assertEquals(list.center.x, button.center.x, 1f)
                compose.onRoot().captureAccess("users-invite-$language")
                compose.onNodeWithTag("users-list").performScrollToIndex(users.size)
                val last = compose.onNodeWithTag("user-11").assertIsDisplayed()
                assertTrue("Last user must scroll above the action", last.fetchSemanticsNode().boundsInRoot.bottom < button.top)
                last.performClick()
                compose.onNodeWithTag("invitation-new").assertDoesNotExist()
                compose.onNodeWithTag("back").performClick()
                action.performClick()
                compose.onNodeWithTag("invitation-email").assertIsDisplayed()
                compose.onRoot().captureAccess("form-$language")
                compose.onNodeWithTag("back").performClick()
            }
            val recheck = TaskCompletionSource<Unit>()
            compose.runOnIdle { auth.authorize = { recheck.task }; auth.session.refresh() }
            compose.onNodeWithTag("invitation-new").assertIsNotEnabled().performClick()
            compose.onNodeWithTag("invitation-email").assertDoesNotExist()
        } finally {
            compose.runOnUiThread { manager.applicationLocales = previous }
        }
    }

    @Test fun invitationFormDelegatesOnlyHeldGrantsAndListsQueuedRevokedStatus() {
        grants += setOf("dictionary:view", "dictionary:approve")
        openList()
        compose.onNodeWithTag("invitation-new").performClick()
        compose.onNodeWithTag("invitation-email").performTextInput("new@example.test")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onRoot().captureAccess("invite-form")
        compose.onNodeWithTag("invite-grant-chat:delete").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("invite-grant-codes:approve").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("invite-grant-codes:view").performScrollTo().performClick()
        compose.onNodeWithTag("invite-grant-codes:approve").performScrollTo().performClick()
        compose.onNodeWithTag("invite-grant-codes:view").assertIsNotEnabled()
        compose.onNodeWithTag("invite-grant-vitals:write").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("invite-grant-dictionary:approve").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("invite-grant-dictionary:view").performScrollTo().performClick()
        compose.onNodeWithTag("invite-grant-dictionary:approve").performScrollTo().performClick()
        compose.onNodeWithTag("invite-grant-dictionary:view").assertIsNotEnabled()
        compose.onNodeWithTag("invitation-send").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(sent.isEmpty()) }
        compose.onNode(isDialog()).captureAccess("invite-confirm")
        confirmInvitation()
        compose.waitUntil { sent.isNotEmpty() }
        compose.onNodeWithText(compose.activity.expectedEmail("new@example.test")).assertIsDisplayed()
        compose.onNodeWithTag("users-list").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(setOf("codes:view", "codes:approve", "dictionary:view", "dictionary:approve"), sent.single().third)
        }
        val id = sent.single().first
        compose.onNodeWithTag("invitation-$id").performClick()
        compose.onNodeWithTag("invite-revoke-$id").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("pending", rows.single().status) }
        confirmInvitation()
        compose.onNodeWithText(compose.activity.getString(R.string.users_revoked_invitations)).assertIsDisplayed()
        compose.onNodeWithTag("invite-resend-$id").assertDoesNotExist()
    }

    @Test fun unifiedFiltersPageBothKindsAndBackRetainsFilterAndScroll() {
        users = listOf(AdminUser("existing", "Existing", setOf("codes:view"), "r"))
        rows = (0..69).map { AdminInvitation("pending-$it", "person$it@example.test", "a",
            setOf("codes:view"), "pending", 9999999999999, false, false, 0) } +
            AdminInvitation("accepted", "joined@example.test", "a", setOf("codes:view"),
                "accepted", 9999999999999, true, false, 0)
        openList()
        compose.onNodeWithTag("users-filter-all").assertIsSelected()
        compose.onNodeWithTag("user-existing").assertIsDisplayed()
        compose.onNodeWithTag("invitation-pending-0").assertIsDisplayed()
        compose.onNodeWithTag("users-filter-pending").performScrollTo().performClick()
        compose.onNodeWithTag("user-existing").assertDoesNotExist()
        compose.onNodeWithTag("users-list").performScrollToIndex(49)
        compose.waitUntil { UserFilter.Pending to "50" in pages }
        compose.onNodeWithTag("users-list").performScrollToIndex(60)
        compose.onNodeWithTag("invitation-pending-60").performClick()
        compose.onNodeWithTag("invitation-detail").assertIsDisplayed()
        compose.onNodeWithTag("invite-resend-pending-60").performScrollTo().assertIsEnabled()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("users-filter-pending").assertIsSelected()
        compose.onNodeWithTag("invitation-pending-60").assertIsDisplayed()
        compose.onNodeWithTag("invitation-new").performClick()
        compose.onNodeWithTag("invitation-email").performTextInput("draft@example.test")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("invitation-email").assertTextContains("draft@example.test")
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("invitation-pending-60").assertIsDisplayed()
        compose.onNodeWithTag("users-filter-accepted").performScrollTo().performClick()
        compose.onNodeWithTag("invitation-accepted").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.users_acceptance_history)).assertIsDisplayed()
        compose.onNodeWithTag("invite-resend-accepted").assertDoesNotExist()
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("users-filter-users").performScrollTo().performClick()
        compose.onNodeWithTag("user-existing").assertIsDisplayed()
        compose.onNodeWithTag("invitation-accepted").assertDoesNotExist()
    }

    @Test fun addPermissionAloneCannotInviteAndInviteGrantCanBeDelegatedWithViewPrerequisite() {
        grants = grants - "admin_permissions:invite" + "admin_permissions:add"
        openList()
        compose.onNodeWithTag("invitation-new").assertIsNotEnabled()
        compose.onNodeWithTag("invitation-new").performClick()
        compose.onNodeWithTag("invitation-email").assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.invites_need_permission)).assertIsDisplayed()
        compose.runOnIdle { grants = grants - "admin_permissions:add" + "admin_permissions:invite" }
        val refresh = compose.onNodeWithTag("users-list").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].single()
        compose.runOnIdle { assertTrue(refresh.action()) }
        compose.onNodeWithTag("invitation-new").assertIsEnabled().performClick()
        compose.onNodeWithTag("invite-grant-admin_permissions:invite").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("invite-grant-admin_permissions:view").performScrollTo().performClick()
        compose.onNodeWithTag("invite-grant-admin_permissions:invite").performScrollTo().performClick()
        compose.onNodeWithTag("invite-grant-admin_permissions:view").performScrollTo().assertIsNotEnabled()
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun composeActionStaysAtLogicalBottomEndAndLastInvitationRemainsReachable() {
        rows = (0..11).map { AdminInvitation("row-$it", "person$it@example.test", "a",
            setOf("codes:view"), "revoked", 9999999999999, false, false, 0) }
        openList()
        val manager = compose.activity.getSystemService(android.app.LocaleManager::class.java)
        val original = manager.applicationLocales
        try {
            for (language in listOf("en", "he")) {
                compose.runOnUiThread { manager.applicationLocales = android.os.LocaleList.forLanguageTags(language) }
                compose.waitUntil(5_000) { compose.activity.resources.configuration.locales[0].language == language }
                val action = compose.onNodeWithTag("invitation-new").assertIsDisplayed().assertIsEnabled()
                val button = action.fetchSemanticsNode().boundsInRoot
                val list = compose.onNodeWithTag("users-list").fetchSemanticsNode().boundsInRoot
                assertTrue(list.bottom < button.top)
                assertEquals(list.center.x, button.center.x, 1f)
                compose.onNodeWithTag("users-list").performScrollToIndex(rows.size)
                val last = compose.onNodeWithTag("invitation-row-11").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue("Last row must scroll above the compose action", last.bottom < button.top)
                action.performClick()
                compose.onNodeWithTag("invitation-email").assertIsDisplayed()
                compose.onNodeWithTag("invitation-new").assertDoesNotExist()
                compose.waitUntil(5_000) { compose.activity.hasWindowFocus() }
                androidx.test.espresso.Espresso.pressBack()
            }
        } finally {
            compose.runOnUiThread { manager.applicationLocales = original }
        }
    }

    @Test fun sendStaysVisibleAboveKeyboardAndLastGrantAtLargeFontInBothDirectionsAndOrientations() {
        val activity = compose.activity
        val originalOrientation = activity.requestedOrientation
        try {
            for (orientation in listOf(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)) {
                compose.runOnUiThread { compose.activity.requestedOrientation = orientation }
                compose.waitUntil(5_000) {
                    compose.activity.resources.configuration.orientation ==
                        if (orientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
                            android.content.res.Configuration.ORIENTATION_LANDSCAPE
                        else android.content.res.Configuration.ORIENTATION_PORTRAIT
                }
                for (language in listOf("en", "he")) {
                    lateinit var store: AdminInvitations
                    val showUsers = androidx.compose.runtime.mutableStateOf(false)
                    val userStore = AdminUsers(object : AdminUsersBackend {
                        override fun page(filter: UserFilter, after: String?) = Tasks.forResult(AdminUserPage(
                            (0..11).map { AdminDirectoryEntry(user = AdminUser("$it", "Admin $it", setOf("codes:view"), "r")) },
                            null, "a", grants))
                        override fun detail(uid: String): Task<AdminUserDetail> = error("No detail read")
                        override fun save(user: AdminUser, grants: Set<String>): Task<Unit> = error("No write")
                    })
                    val pending = TaskCompletionSource<Unit>()
                    compose.runOnUiThread {
                        store = AdminInvitations(object : AdminInvitationsBackend by backend {
                            override fun create(id: String, email: String, grants: Set<String>) = pending.task
                        })
                        store.authority("a", grants); store.compose()
                        val context = compose.activity.createConfigurationContext(
                            android.content.res.Configuration(compose.activity.resources.configuration).apply {
                                setLocale(java.util.Locale(language)); fontScale = 2f
                            })
                        compose.activity.setContent {
                            androidx.compose.runtime.CompositionLocalProvider(
                                androidx.compose.ui.platform.LocalContext provides context,
                                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
                                    context.resources.displayMetrics.density, 2f),
                                androidx.compose.ui.platform.LocalLayoutDirection provides
                                    if (language == "he") androidx.compose.ui.unit.LayoutDirection.Rtl
                                    else androidx.compose.ui.unit.LayoutDirection.Ltr) {
                                dev.mymada.ui.MyMadaTheme(dev.mymada.ui.AppBrand.Admin, darkTheme = language == "he") {
                                    androidx.compose.material3.Surface {
                                        if (showUsers.value) AdminUsersScreen(userStore, invitations = store)
                                        else AdminInvitationsScreen(store)
                                    }
                                }
                            }
                        }
                    }
                    val send = compose.onNodeWithTag("invitation-send").assertIsDisplayed().assertIsNotEnabled()
                    compose.onNodeWithTag("invitation-email").performScrollTo().performClick().performTextInput("new@example.test")
                    // Visibility can precede the final IME inset and Compose's corresponding layout.
                    val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
                    val decor = compose.activity.window.decorView
                    compose.waitUntil(5_000) {
                        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(decor) ?: return@waitUntil false
                        val height = insets.getInsets(ime).bottom
                        insets.isVisible(ime) && height > 0 &&
                            send.fetchSemanticsNode().boundsInWindow.bottom <= decor.height - height + 1f
                    }
                    val keyboard = androidx.core.view.ViewCompat.getRootWindowInsets(decor)!!.getInsets(ime).bottom
                    val evidence = "invite-window-$language-$orientation-font2-ime"
                    val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                    java.io.File(compose.activity.filesDir, "$evidence.txt").writeText(
                        "decor=${compose.activity.window.decorView.width}x${compose.activity.window.decorView.height} ime=$keyboard\n" +
                            "softInputMode=${compose.activity.window.attributes.softInputMode}\n" +
                            compose.onRoot().printToString())
                    automation.takeScreenshot().let { image ->
                        java.io.File(compose.activity.filesDir, "$evidence.png").outputStream().use {
                            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                        }
                        image.recycle()
                    }
                    assertEquals(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
                        compose.activity.window.attributes.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
                    val button = send.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                    val currentInsets = androidx.core.view.ViewCompat.getRootWindowInsets(decor)!!
                    assertTrue("IME must remain visible", currentInsets.isVisible(ime))
                    assertTrue("Send must be above IME", button.bottom <= decor.height - currentInsets.getInsets(ime).bottom + 1f)
                    val viewport = compose.onNodeWithTag("invitation-content").fetchSemanticsNode().boundsInWindow
                    assertTrue("Keyboard must leave a usable form viewport", viewport.height >= 48 * compose.activity.resources.displayMetrics.density)
                    assertFalse("Send must not overlap form input", viewport.overlaps(button))
                    compose.onNodeWithTag("invitation-email").assertIsFocused().performTextInput("x")
                    compose.onNodeWithTag("invitation-email").assertTextContains("new@example.testx")
                    androidx.test.espresso.Espresso.closeSoftKeyboard()
                    // Inspect the whole final grant after editing, independently
                    // of keyboard size; the IME/input geometry is asserted above.
                    compose.onNodeWithTag("invite-grant-admin_permissions:invite").performScrollTo().assertIsDisplayed()
                    val lastNode = compose.onNodeWithTag("invite-grant-admin_permissions:invite").fetchSemanticsNode()
                    val last = lastNode.boundsInWindow
                    assertFalse("Last grant must clear Send", last.overlaps(send.fetchSemanticsNode().boundsInWindow))
                    assertEquals("Last grant must be fully visible", lastNode.size.height.toFloat(), last.height, 1f)
                    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { image ->
                        java.io.File(compose.activity.filesDir, "invite-grants-$language-$orientation-font2.png")
                            .outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        image.recycle()
                    }
                    compose.onNodeWithTag("invite-grant-codes:view").performScrollTo().performClick()
                    send.assertIsDisplayed().assertIsEnabled().performClick()
                    confirmInvitation()
                    send.assertIsNotEnabled()
                    compose.runOnIdle { pending.setException(AdminApiException(503)) }
                    compose.onNodeWithTag("invitation-error").assertIsDisplayed()
                    send.assertIsDisplayed().assertIsEnabled()
                    compose.runOnIdle { showUsers.value = true }
                    compose.onNodeWithTag("users-list").performScrollToIndex(12)
                    val invite = compose.onNodeWithTag("invitation-new").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    val lastUser = compose.onNodeWithTag("user-11").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    assertTrue("Last user must clear Invite at font 2", lastUser.bottom < invite.top)
                    val list = compose.onNodeWithTag("users-list").fetchSemanticsNode().boundsInRoot
                    assertTrue(list.bottom < invite.top)
                    assertEquals(list.center.x, invite.center.x, 1f)
                }
            }
        } finally {
            compose.runOnUiThread { compose.activity.requestedOrientation = originalOrientation }
        }
    }

    @Test fun retriesReuseOperationIdsAndForegroundDenialClearsInvitations() {
        lateinit var store: AdminInvitations
        compose.runOnIdle { store = AdminInvitations(backend); store.authority("a", grants) }
        compose.runOnIdle {
            store.email = "new@example.test"; store.toggle("codes:view")
            writeError = AdminApiException(503); store.send()
        }
        compose.waitUntil { !store.saving }
        compose.runOnIdle { store.send() }
        compose.waitUntil { sent.size == 2 }
        compose.runOnIdle { assertEquals(sent[0].first, sent[1].first) }
        val row = AdminInvitation(UUID.randomUUID().toString(), "new@example.test", "a",
            setOf("codes:view"), "pending", 9999999999999, false, true, 0)
        compose.runOnIdle { store.resend(row) }
        compose.waitUntil { !store.saving }
        compose.runOnIdle { store.resend(row) }
        compose.waitUntil { resends.size == 2 }
        compose.runOnIdle { assertEquals(resends[0], resends[1]); writeError = null }
        openList()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("users-screen").assertIsDisplayed()
        compose.runOnIdle { auth.authorize = { Tasks.forException(AdminApiException(403)) }; auth.session.refresh() }
        compose.onNodeWithTag("users-screen").assertDoesNotExist()
        compose.runOnIdle { assertNull(auth.session.navigation.invitations) }
    }

    private fun link() = Uri.parse("${BuildConfig.BACKEND_URL}/admin-invite#id=${UUID.randomUUID()}&token=${"a".repeat(43)}")
    private fun deliver(uri: Uri) {
        compose.runOnUiThread {
            compose.activity.startActivity(Intent(compose.activity, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW).setData(uri).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        val id = requireNotNull(AdminInvitationLink.parse(uri)).id
        compose.waitUntil(5_000) {
            auth.session.invitation?.id == id &&
                compose.activity.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED &&
                compose.activity.hasWindowFocus()
        }
        compose.waitForIdle()
    }
    @Test fun newAccountLinkSurvivesLoginAndRecreationWithoutBypassingAdminGate() {
        val acceptance = TaskCompletionSource<Unit>()
        val redeemed = mutableListOf<String>()
        compose.runOnIdle { auth.session.logout() }
        compose.waitUntil { auth.session.state == LoginState.SignedOut }
        compose.runOnIdle {
            auth.uploads.clear()
            auth.authorize = { Tasks.forException(AdminApiException(403)) }
            auth.authenticate = {
                auth.account = AdminAccount("brand-new", "invited@example.test") { Tasks.forResult("new-bearer") }
                Tasks.forResult(auth.account!!)
            }
            auth.redeemInvitation = { account, _ -> redeemed += account.uid; acceptance.task }
            auth.session.refresh()
        }
        val uri = link()
        deliver(uri)
        compose.onNodeWithTag("invitation-login").assertIsDisplayed()
        compose.onRoot().captureAccess("accept-login")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("invitation-login").assertIsDisplayed()
        compose.runOnIdle { auth.session.login("injected-google-token") }
        compose.onNodeWithText(compose.activity.expectedEmail("invited@example.test")).assertIsDisplayed()
        compose.onRoot().captureAccess("accept-account")
        compose.onNodeWithTag("invitation-accept").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("home-grid").assertDoesNotExist()
        compose.runOnIdle { assertEquals(LoginState.Denied, auth.session.state); assertTrue(redeemed.isEmpty()) }
        compose.onNodeWithTag("invitation-accept").performClick()
        compose.runOnIdle { assertTrue(redeemed.isEmpty()) }
        confirmInvitation()
        compose.onNodeWithTag("home-grid").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf("brand-new"), redeemed)
            auth.authorize = { Tasks.forResult(Unit) }
            acceptance.setResult(Unit)
        }
        compose.onNodeWithTag("home-grid").assertIsDisplayed()
        compose.runOnIdle { assertNull(auth.session.invitation); assertEquals(listOf("brand-new"), auth.uploads) }
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("invitation-acceptance").assertDoesNotExist()
    }

    @Test fun wrongAccountCanSwitchWithoutLosingLinkAndLateAcceptanceCannotUnlockLogout() {
        val pending = TaskCompletionSource<Unit>()
        compose.runOnIdle { auth.redeemInvitation = { _, _ -> Tasks.forException(AdminApiException(403)) } }
        deliver(link())
        compose.onNodeWithTag("invitation-accept").performScrollTo().performClick()
        confirmInvitation()
        compose.onNodeWithTag("invitation-accept-error").assertIsDisplayed()
        compose.onRoot().captureAccess("accept-error")
        compose.onNodeWithTag("invitation-switch").performScrollTo().performClick()
        compose.onNodeWithTag("invitation-login").assertIsDisplayed()
        compose.runOnIdle {
            assertNotNull(auth.session.invitation)
            auth.authenticate = {
                auth.account = AdminAccount("invited") { Tasks.forResult("invited") }
                Tasks.forResult(auth.account!!)
            }
            auth.redeemInvitation = { _, _ -> pending.task }
            auth.session.login("injected-google-token")
        }
        compose.onNodeWithTag("invitation-accept").performScrollTo().performClick()
        confirmInvitation()
        compose.runOnIdle { auth.session.logout(); pending.setResult(Unit) }
        compose.onNodeWithTag("home-grid").assertDoesNotExist()
        compose.runOnIdle { assertNull(auth.session.invitation); assertEquals(LoginState.SignedOut, auth.session.state) }
    }

    @Test fun linkParserRejectsSpoofedOriginsQuerySecretsAndDuplicateFields() {
        val valid = link()
        assertNotNull(AdminInvitationLink.parse(valid))
        for (uri in listOf(valid.buildUpon().scheme("http").build(),
            valid.buildUpon().authority("attacker.invalid").build(),
            valid.buildUpon().path("/activate").build(),
            valid.buildUpon().query("token=leak").build(),
            Uri.parse("$valid&token=${"b".repeat(43)}"),
            valid.buildUpon().fragment("id=not-a-uuid&token=${"a".repeat(43)}").build())) {
            assertNull(AdminInvitationLink.parse(uri))
        }
    }
}
