package dev.mymada.messaging

import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import org.junit.Assert.*
import org.junit.Test

class DeviceRegistrationTest {
    @Test fun rotationLogoutAndSwitchAreOrderedAndFailedRevokeKeepsOwnerLocked() {
        var token = "old"
        val calls = mutableListOf<String>()
        val put = TaskCompletionSource<Void>()
        var delete = TaskCompletionSource<Void>()
        val receipts = mutableListOf<String>()
        val a = DeviceSession("a", "device", { calls += "a:$it"; put.task },
            { calls += "delete:a"; delete.task })
        val b = DeviceSession("b", "device", { calls += "b:$it"; Tasks.forResult(null) },
            { Tasks.forResult(null) })
        val registration = DeviceRegistration({ Tasks.forResult(token) }, { token },
            { owner, sent -> receipts += "${owner.uid}:$sent" })
        assertTrue(registration.retry(a))
        token = "new"
        registration.retry(a)
        assertFalse(registration.retry(b))
        val logout = registration.revoke(a)
        assertFalse(logout.isComplete)
        put.setResult(null)
        assertEquals(listOf("a:old", "delete:a"), calls)
        assertTrue(receipts.isEmpty())
        delete.setException(IllegalStateException("offline"))
        assertFalse(logout.isSuccessful)
        assertFalse(registration.retry(a))
        assertFalse(registration.retry(b))
        delete = TaskCompletionSource()
        val retry = registration.revoke(a)
        delete.setResult(null)
        assertTrue(retry.isSuccessful)
        assertTrue(registration.retry(b))
        assertEquals(listOf("b:new"), receipts)
        assertEquals(listOf("a:old", "delete:a", "delete:a", "b:new"), calls)
    }

    @Test fun logoutDuringTokenFetchPreventsUploadAndRotationIsSerialized() {
        val fetch = TaskCompletionSource<String>()
        var puts = 0
        var deletes = 0
        val owner = DeviceSession("a", "device", { puts++; Tasks.forResult(null) },
            { deletes++; Tasks.forResult(null) })
        val registration = DeviceRegistration({ fetch.task }, { null }, { _, _ -> })
        registration.retry(owner)
        val logout = registration.revoke(owner)
        fetch.setResult("token")
        assertTrue(logout.isSuccessful)
        assertEquals(0, puts)
        assertEquals(1, deletes)

        var token = "old"
        val oldPut = TaskCompletionSource<Void>()
        val sent = mutableListOf<String>()
        val rotating = DeviceRegistration({ Tasks.forResult(token) }, { token }, { _, _ -> })
        val rotatingOwner = DeviceSession("a", "device", {
            sent += it
            if (it == "old") oldPut.task else Tasks.forResult(null)
        }, { Tasks.forResult(null) })
        rotating.retry(rotatingOwner)
        token = "new"
        rotating.retry(rotatingOwner)
        assertEquals(listOf("old"), sent)
        oldPut.setResult(null)
        assertEquals(listOf("old", "new"), sent)
    }
}
