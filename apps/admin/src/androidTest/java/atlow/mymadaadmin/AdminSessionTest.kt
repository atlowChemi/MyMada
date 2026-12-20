package atlow.mymadaadmin

import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import dev.mymada.common.DeviceRegistration
import dev.mymada.common.DeviceSession
import org.junit.Assert.*
import org.junit.Test

internal class AdminSessionFixture {
    var account: AdminAccount? = AdminAccount("a") { Tasks.forResult("a-bearer") }
    var pending: String? = null
    var authorize: (AdminAccount) -> Task<Unit> = { Tasks.forResult(Unit) }
    var grants = emptySet<String>()
    var authenticate: (String) -> Task<AdminAccount> = { Tasks.forResult(requireNotNull(account)) }
    var revoke: () -> Task<*> = { Tasks.forResult(null) }
    var redeemInvitation: (AdminAccount, AdminInvitationLink) -> Task<Unit> = { _, _ -> Tasks.forResult(Unit) }
    val uploads = mutableListOf<String>()
    val registration = DeviceRegistration({ Tasks.forResult("fcm") }, { "fcm" },
        { _, _ -> })
    fun create() = AdminSession(
        { account }, { authenticate(it) }, { account = null },
        { authorize(it).onSuccessTask { Tasks.forResult(grants) } },
        { owner -> DeviceSession(owner.uid, "device", { uploads += owner.uid; Tasks.forResult(null) }, { revoke() }) },
        registration, { pending }, { pending = it },
        redeemInvitation = { account, link -> redeemInvitation(account, link) },
    )
    val session = create()
}

class AdminSessionTest {
    @Test fun sameUserRechecksRetainOnlyPresentationAndAccountChangesRequireFreshAuthorization() {
        val fixture = AdminSessionFixture()
        main { fixture.session.refresh() }
        val sameUser = TaskCompletionSource<Unit>()
        main {
            fixture.authorize = { sameUser.task }
            fixture.session.refresh()
            assertEquals(LoginState.Rechecking, fixture.session.state)
            assertNull(fixture.session.account())
        }
        val otherUser = TaskCompletionSource<Unit>()
        main {
            fixture.account = AdminAccount("b") { Tasks.forResult("b-bearer") }
            fixture.authorize = { otherUser.task }
            fixture.session.refresh()
            assertEquals(LoginState.Checking, fixture.session.state)
            sameUser.setResult(Unit)
        }
        main {
            assertEquals(LoginState.Checking, fixture.session.state)
            assertNull(fixture.session.account())
            otherUser.setException(AdminApiException(401))
        }
        main {
            assertEquals(LoginState.Unavailable, fixture.session.state)
            assertNull(fixture.session.account())
        }
    }

    private fun main(block: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync(block)
        instrumentation.waitForIdleSync()
    }

    @Test fun logoutDuringLoginRejectsLateSuccessAndASecondAccountRequiresCleanup() {
        val fixture = AdminSessionFixture()
        fixture.account = null
        val login = TaskCompletionSource<AdminAccount>()
        fixture.authenticate = { login.task }
        main { fixture.session.login("google-token"); fixture.session.logout() }
        main {
            fixture.account = AdminAccount("a") { Tasks.forResult("a-bearer") }
            login.setResult(fixture.account!!)
        }
        main {
            assertEquals(LoginState.SignedOut, fixture.session.state)
            assertNull(fixture.account)
            assertTrue(fixture.uploads.isEmpty())
        }
        fixture.authenticate = {
            fixture.account = AdminAccount("b") { Tasks.forResult("b-bearer") }
            Tasks.forResult(fixture.account!!)
        }
        main { fixture.session.login("google-b") }
        main {
            assertEquals(LoginState.Ready, fixture.session.state)
            assertEquals(listOf("b"), fixture.uploads)
        }
        fixture.authenticate = { error("Must not switch a live account without logout") }
        main { fixture.session.login("google-c") }
        main { assertEquals("b", fixture.session.uid) }
    }

    @Test fun staleAuthorizationCannotUnlockAfterLogoutAndCleanupSurvivesRestart() {
        val fixture = AdminSessionFixture()
        val authorization = TaskCompletionSource<Unit>()
        fixture.authorize = { authorization.task }
        fixture.revoke = { Tasks.forException<Void>(IllegalStateException("offline")) }
        main { fixture.session.refresh() }
        main { fixture.session.logout() }
        main { authorization.setResult(Unit) }
        main {
            assertEquals(LoginState.CleanupFailed, fixture.session.state)
            assertEquals("a", fixture.pending)
            assertTrue(fixture.uploads.isEmpty())
        }
        val restarted = fixture.create()
        main { restarted.refresh() }
        main { assertEquals(LoginState.CleanupFailed, restarted.state) }
        fixture.account = AdminAccount("b") { Tasks.forResult("b-bearer") }
        main { restarted.refresh() }
        main {
            assertEquals(LoginState.CleanupFailed, restarted.state)
            assertTrue(fixture.uploads.isEmpty())
        }
        fixture.account = AdminAccount("a") { Tasks.forResult("a-bearer") }
        fixture.revoke = { Tasks.forResult(null) }
        main { restarted.refresh() }
        main {
            assertEquals(LoginState.SignedOut, restarted.state)
            assertNull(fixture.pending)
            assertNull(fixture.account)
        }
    }

    @Test fun deniedOrUnavailableAuthorizationNeverRegistersAndRevocationLocksHome() {
        val fixture = AdminSessionFixture()
        fixture.authorize = { Tasks.forException(AdminApiException(403)) }
        main { fixture.session.refresh() }
        main {
            assertEquals(LoginState.Denied, fixture.session.state)
            assertTrue(fixture.uploads.isEmpty())
        }
        fixture.authorize = { Tasks.forException(IllegalStateException("offline")) }
        main { fixture.session.refresh() }
        main { assertEquals(LoginState.Unavailable, fixture.session.state) }
        fixture.authorize = { Tasks.forResult(Unit) }
        main { fixture.session.refresh() }
        main {
            assertEquals(LoginState.Ready, fixture.session.state)
            assertEquals(listOf("a"), fixture.uploads)
        }
        val deletion = TaskCompletionSource<Void>()
        fixture.revoke = { deletion.task }
        main { fixture.session.logout(); fixture.session.tokenChanged() }
        main {
            assertEquals(LoginState.SigningOut, fixture.session.state)
            assertNull(fixture.session.uid)
            assertEquals(listOf("a"), fixture.uploads)
            deletion.setResult(null)
        }
        main { assertEquals(LoginState.SignedOut, fixture.session.state) }
    }
}
