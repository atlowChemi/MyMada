package atlow.mymadaadmin

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
    private val calls = mutableListOf<String?>()
    private val writes = mutableListOf<Pair<AdminUser, Set<String>>>()
    private var grants = setOf("admin_permissions:view", "admin_permissions:add", "admin_permissions:delete", "codes:view")
    private var saved = setOf("codes:view")
    private var writeError: Exception? = null
    private val backend = object : AdminUsersBackend {
        override fun page(after: String?): Task<AdminUserPage> {
            calls += after
            val start = after?.toInt() ?: 0
            return Tasks.forResult(AdminUserPage((start until minOf(start + 50, 105)).map {
                AdminUser("$it", "Admin $it", saved, "revision")
            }, if (start < 100) "${start + 50}" else null))
        }
        override fun detail(uid: String) = Tasks.forResult(AdminUserDetail(
            AdminUser(uid, "Admin $uid", saved, "revision"), "actor", grants))
        override fun save(user: AdminUser, grants: Set<String>): Task<Unit> {
            writes += user to grants
            writeError?.let { return Tasks.forException(it) }
            saved = grants
            return Tasks.forResult(Unit)
        }
    }
    private val fixture = object : ExternalResource() {
        override fun before() {
            MainActivity.sessionOverride = AdminSessionFixture().session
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

    @Test fun permissionsAreGatedAndConflictRequiresReload() {
        writeError = AdminApiException(409)
        compose.onNodeWithTag("AdminUsers").performClick()
        compose.onNodeWithTag("user-0").performClick()
        compose.onNodeWithTag("grant-chat:reply").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("grant-codes:view").performScrollTo().performClick()
        compose.onNodeWithTag("users-save").performScrollTo().performClick()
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
                override fun page(after: String?): Task<AdminUserPage> =
                    TaskCompletionSource<AdminUserPage>().also { pending += it }.task
                override fun detail(uid: String) = Tasks.forResult(AdminUserDetail(
                    AdminUser(uid, null, setOf("codes:view"), "revision"), uid, grants))
                override fun save(user: AdminUser, grants: Set<String>): Task<Unit> = error("Self write")
            })
            store.refresh()
            store.refresh()
            pending[1].setResult(AdminUserPage(listOf(AdminUser("new", null, emptySet(), "")), null))
        }
        compose.waitUntil { store.rows.singleOrNull()?.uid == "new" }
        compose.runOnIdle {
            pending[0].setResult(AdminUserPage(listOf(AdminUser("old", null, emptySet(), "")), null))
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
}
