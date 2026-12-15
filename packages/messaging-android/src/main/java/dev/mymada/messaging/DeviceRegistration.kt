package dev.mymada.messaging

import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.Executor

/** Callbacks must capture this owner, never read a mutable current-auth-user during a request. */
class DeviceSession(
    val uid: String,
    val installationId: String,
    val upload: (String) -> Task<*>,
    val revoke: () -> Task<*>,
)

/** One installation's PUTs and DELETEs are ordered. Apps own identity and durable logout intent. */
class DeviceRegistration(
    private val token: () -> Task<String>,
    private val latestToken: () -> String?,
    private val registered: (DeviceSession, String) -> Unit,
) {
    private val direct = Executor { it.run() }
    private var session: DeviceSession? = null
    private var running = false
    private var closing = false
    private var removal: TaskCompletionSource<Void>? = null

    private fun matches(other: DeviceSession) = session?.let {
        it.uid == other.uid && it.installationId == other.installationId
    } ?: true

    @Synchronized fun retry(owner: DeviceSession): Boolean {
        if (!matches(owner) || closing) return false
        if (running) return true
        session = owner
        running = true
        val observedToken = latestToken()
        val fetch = try { token() } catch (error: Exception) { Tasks.forException(error) }
        fetch.addOnCompleteListener(direct) { fetched ->
            synchronized(this) {
                if (closing || !fetched.isSuccessful) {
                    running = false
                    removeIfRequested()
                } else {
                    val sent = fetched.result
                    val put = try { owner.upload(sent) } catch (error: Exception) {
                        Tasks.forException<Any>(error)
                    }
                    put.addOnCompleteListener(direct) { result ->
                        synchronized(this) {
                            running = false
                            if (!closing && result.isSuccessful) registered(owner, sent)
                            if (closing) removeIfRequested()
                            else if (latestToken()?.let { it != observedToken && it != sent } == true) retry(owner)
                        }
                    }
                }
            }
        }
        return true
    }

    @Synchronized fun revoke(owner: DeviceSession): Task<Void> {
        if (!matches(owner)) return Tasks.forException(IllegalStateException("Previous owner must revoke first"))
        removal?.let { return it.task }
        session = owner
        closing = true
        val result = TaskCompletionSource<Void>()
        removal = result
        removeIfRequested()
        return result.task
    }

    private fun removeIfRequested() {
        val result = removal ?: return
        if (running) return
        running = true
        val delete = try { requireNotNull(session).revoke() } catch (error: Exception) {
            Tasks.forException<Any>(error)
        }
        delete.addOnCompleteListener(direct) { deleted ->
            synchronized(this) {
                running = false
                removal = null
                if (deleted.isSuccessful) {
                    session = null
                    closing = false
                    result.setResult(null)
                } else {
                    // Keep the owner locked until the app retries its persisted logout intent.
                    result.setException(deleted.exception ?: IllegalStateException("Revocation failed"))
                }
            }
        }
    }
}
