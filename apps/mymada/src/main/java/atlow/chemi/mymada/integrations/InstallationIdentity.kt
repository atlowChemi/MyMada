package atlow.chemi.mymada.integrations

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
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
            val marker = ensureMarker(File(app.noBackupFilesDir, "installation"), auth::signOut)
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
            FirebaseActivationBackend(app, credentials = { Tasks.forResult(secret) }).recover(uid)
                .onSuccessTask { response ->
                    if (response == null) {
                        check(backup.edit().clear().commit())
                        auth.signInAnonymously()
                    } else {
                        auth.signInWithCustomToken(response.getString("token")).onSuccessTask { result ->
                            check(result.user?.uid == uid)
                            if (response.getBoolean("activated"))
                                app.getSharedPreferences("Settings", 0).edit().putBoolean("realM", true).apply()
                            Tasks.forResult(result)
                        }
                    }
                }
        }
        return login.continueWith { task ->
            task.exception?.let { throw it }
            requireNotNull(task.result.user)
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
                backup.edit().putString("uid", user.uid).putString("installation", marker)
                    .putString("secret", secret).putLong("renew", now + TimeUnit.DAYS.toMillis(90)).apply()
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
