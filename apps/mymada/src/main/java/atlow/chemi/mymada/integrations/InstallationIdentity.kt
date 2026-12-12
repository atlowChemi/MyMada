package atlow.chemi.mymada.integrations

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import java.io.File
import java.util.UUID

/** One anonymous identity per installation, shared by concurrent API calls. */
internal object InstallationIdentity {
    private var pending: Task<FirebaseUser>? = null

    @Synchronized
    fun user(context: Context): Task<FirebaseUser> {
        pending?.let { if (!it.isComplete || it.isSuccessful) return it }
        return try {
            val auth = FirebaseAuth.getInstance()
            ensureMarker(File(context.noBackupFilesDir, "installation"), auth::signOut)
            val current = auth.currentUser
            (if (current != null) com.google.android.gms.tasks.Tasks.forResult(current)
            else auth.signInAnonymously().continueWith { task ->
                if (!task.isSuccessful) throw task.exception ?: IllegalStateException("Identity unavailable")
                requireNotNull(task.result.user)
            }).also { pending = it }
        } catch (error: Exception) {
            com.google.android.gms.tasks.Tasks.forException(error)
        }
    }

    private fun readMarker(file: File): String? = runCatching {
        file.takeIf { it.exists() }?.readText()?.takeIf { ActivationContract.validRequestId(it) }
    }.getOrNull()

    internal fun ensureMarker(marker: File, resetRestoredIdentity: () -> Unit): String {
        readMarker(marker)?.let { return it }
        // A restored Firebase preference is not the identity of this installation.
        resetRestoredIdentity()
        val id = UUID.randomUUID().toString()
        val temporary = File(marker.parentFile, "${marker.name}.new")
        temporary.writeText(id)
        check(temporary.renameTo(marker)) { "Cannot persist installation identity" }
        return id
    }

    fun id(context: Context): String? = readMarker(File(context.noBackupFilesDir, "installation"))

    fun token(context: Context, refresh: Boolean = false): Task<String> = user(context).onSuccessTask { user ->
        user.getIdToken(refresh).continueWith { task ->
            if (!task.isSuccessful) throw task.exception ?: IllegalStateException("Identity unavailable")
            requireNotNull(task.result.token)
        }
    }
}
