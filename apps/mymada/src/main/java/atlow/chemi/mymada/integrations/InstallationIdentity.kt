package atlow.chemi.mymada.integrations

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.core.content.edit
import atlow.chemi.mymada.helpers.commitChanges
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit

/** One Firebase owner can have multiple independent installation markers. */
internal object InstallationIdentity {
    private var pending: Task<FirebaseUser>? = null
    private var nextEnrollment = 0L

    @Synchronized
    fun user(context: Context): Task<FirebaseUser> {
        val app = context.applicationContext as Application
        pending?.let {
            if (it.isSuccessful) enroll(app, it.result)
            if (!it.isComplete || it.isSuccessful) return it
        }
        return try {
            val auth = FirebaseAuth.getInstance()
            val marker = ensureMarker(File(app.noBackupFilesDir, "installation")) {
                val restored = auth.currentUser != null
                auth.signOut()
                if (restored) Submission.IDENTITY_RESET.record(app, SubmissionResult.RESET, reason = SubmissionReason.RESTORED)
            }
            (auth.currentUser?.let { Tasks.forResult(it) } ?: signIn(app, auth, marker)).also { task ->
                pending = task
                task.addOnSuccessListener { enroll(app, it) }
            }
        } catch (error: Exception) {
            Tasks.forException(error)
        }
    }

    private fun signIn(app: Application, auth: FirebaseAuth, marker: String): Task<FirebaseUser> {
        val backup = app.getSharedPreferences("PhoneRecovery", 0)
        val secret = restoreSecret(backup, marker)
        val uid = backup.getString("uid", null)
        val login = if (secret == null || uid == null) auth.signInAnonymously()
        else {
            // A failed exchange (e.g. offline first launch) must not fork the owner's history.
            val exchange = FirebaseActivationBackend(app, credentials = { Tasks.forResult(secret) }).recover(uid)
            recover(app, backup, exchange, auth::signInAnonymously) { response ->
                auth.signInWithCustomToken(response.getString("token")).onSuccessTask { result ->
                    if (result.user?.uid != uid) throw org.json.JSONException("Unexpected sign-in owner")
                    if (response.getBoolean("activated"))
                        app.getSharedPreferences("Settings", 0).edit { putBoolean("realM", true) }
                    Tasks.forResult(result)
                }
            }
        }
        return login.continueWith { task ->
            task.exception?.let { throw it }
            requireNotNull(task.result.user)
        }
    }

    internal fun <T> recover(app: Application, backup: SharedPreferences, exchange: Task<org.json.JSONObject?>,
                            anonymous: () -> Task<T>, restore: (org.json.JSONObject) -> Task<T>): Task<T> {
        var reset = false
        return exchange.onSuccessTask { response ->
            if (response != null) restore(response)
            else {
                if (!backup.commitChanges { clear() }) throw IdentityStorageException()
                reset = true
                Submission.IDENTITY_RESET.record(app, SubmissionResult.RESET, reason = SubmissionReason.DENIED)
                anonymous()
            }
        }.addOnCompleteListener { task ->
            if (!task.isSuccessful) Submission.IDENTITY_RECOVERY.record(app, SubmissionResult.FAILED, submissionFailure(task.exception))
            else if (!reset) Submission.IDENTITY_RECOVERY.record(app, SubmissionResult.RECOVERED)
        }
    }

    internal fun restoreSecret(backup: SharedPreferences, marker: String): String? =
        backup.getString("secret", null)?.takeIf {
            backup.getString("installation", null) != marker && it.matches(Regex("[A-Za-z0-9_-]{43}"))
        }

    // Registration is independent of FCM and never blocks local reads. Renew
    // the same verifier so a lost response does not invalidate an older backup.
    @Synchronized private fun enroll(app: Application, user: FirebaseUser) {
        val now = System.currentTimeMillis()
        if (now < nextEnrollment) return
        val marker = id(app) ?: return
        val backup = app.getSharedPreferences("PhoneRecovery", 0)
        val same = backup.getString("installation", null) == marker && backup.getString("uid", null) == user.uid
        if (same) {
            nextEnrollment = backup.getLong("renew", 0)
            if (now < nextEnrollment) return
        }
        nextEnrollment = now + TimeUnit.MINUTES.toMillis(5)
        val secret = backup.getString("secret", null)?.takeIf { same }
            ?: Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) },
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        FirebaseActivationBackend(app).registerRecovery(marker, secret).addOnSuccessListener {
            if (it.optString("uid") == user.uid) {
                backup.edit {
                    putString("uid", user.uid)
                    putString("installation", marker)
                    putString("secret", secret)
                    putLong("renew", now + TimeUnit.DAYS.toMillis(90))
                }
            }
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
        try {
            temporary.writeText(id)
            if (!temporary.renameTo(marker)) throw IdentityStorageException()
        } catch (_: java.io.IOException) {
            throw IdentityStorageException()
        }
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

internal class IdentityStorageException : IllegalStateException()
