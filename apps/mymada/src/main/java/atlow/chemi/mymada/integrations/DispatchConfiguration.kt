package atlow.chemi.mymada.integrations

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

internal data class DispatchSnapshot(val phones: Map<String, String>, val etag: String?)

/** One atomic envelope keeps the validator and recipients in the same revision. */
internal class DispatchConfigStore(private val file: File) {
    private val atomic = AtomicFile(file)
    fun read(): DispatchSnapshot? = runCatching {
        val bytes = atomic.openRead().use { require(it.channel.size() <= 16384); it.readBytes() }
        val envelope = JSONObject(String(bytes, Charsets.UTF_8))
        DispatchSnapshot(parse(envelope.getJSONObject("configuration")),
            envelope.optString("etag").takeIf { it.isNotEmpty() })
    }.getOrNull()

    fun replace(configuration: JSONObject, etag: String?) {
        parse(configuration)
        require(etag == null || (etag.length <= 256 && etag.none { it == '\r' || it == '\n' }))
        val bytes = JSONObject().put("configuration", configuration).put("etag", etag.orEmpty())
            .toString().toByteArray(Charsets.UTF_8)
        file.parentFile!!.mkdirs()
        val output = atomic.startWrite()
        try { output.write(bytes); atomic.finishWrite(output) }
        catch (error: Exception) { atomic.failWrite(output); throw error }
    }

    companion object {
        fun parse(configuration: JSONObject): Map<String, String> {
            require(configuration.toString().toByteArray(Charsets.UTF_8).size <= 8192)
            require(configuration.keys().asSequence().toSet() == setOf("version", "phones"))
            require(configuration.get("version") == 1)
            val phones = configuration.getJSONObject("phones")
            require(phones.keys().asSequence().toSet() == DispatchContract.regionKeys.toSet())
            return DispatchContract.regionKeys.associateWith { key ->
                val value = phones.get(key)
                require(value is String && Regex("^\\+[1-9]\\d{7,14}$").matches(value))
                value
            }
        }
    }
}

/** Process-local transitions on AppSync's serialized executor, after eligibility and throttle checks. */
internal class DispatchRefresh {
    private var failure: String? = null

    fun attempt(context: Context, update: () -> Unit): Boolean {
        val reason = try {
            update()
            null
        } catch (_: Exception) {
            try {
                if (DispatchConfiguration.readSnapshot(context) == null) "missing" else "retained"
            } catch (_: Exception) { "unknown" }
        }
        if (failure != reason) {
            failure = reason
            SdkAnalytics.event(context, "dispatch_configuration_refresh", Bundle().apply {
                putString("result", if (reason == null) "recovered" else "failed")
                if (reason != null) putString("reason", reason)
            })
        }
        return reason == null
    }
}

internal object DispatchConfiguration {
    private val refreshState = DispatchRefresh()
    private val main = Handler(Looper.getMainLooper())
    private var revision by mutableIntStateOf(0)
    @Volatile private var lastAttempt = 0L
    internal var readSnapshot: (Context) -> DispatchSnapshot? = { context ->
        FirebaseAuth.getInstance().currentUser?.uid?.let { store(context, it)?.read() }
    }
    fun eligible(context: Context) =
        context.getSharedPreferences("Settings", 0).getBoolean("realM", false) ||
            context.packageManager.getLaunchIntentForPackage("com.groboot.mdaemergency") != null

    private fun store(context: Context, uid: String): DispatchConfigStore? {
        val marker = InstallationIdentity.id(context) ?: return null
        val identity = java.security.MessageDigest.getInstance("SHA-256").digest(uid.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return DispatchConfigStore(File(context.noBackupFilesDir, "dispatch/$marker/$identity.json"))
    }

    fun phone(context: Context, region: Int): String? {
        revision // Observe completed background updates in Compose callers.
        if (!eligible(context)) return null
        return readSnapshot(context)?.phones?.get(DispatchContract.regionKeys[DispatchContract.region(region)])
    }

    fun invalidateRefresh() { lastAttempt = 0 }

    fun retry(app: Application) {
        invalidateRefresh()
        atlow.chemi.mymada.sync.AppSync.refreshDispatch(app)
    }

    /** Called on AppSync's serialized executor; its persisted job also retries after process exit. */
    fun refresh(app: Application): Boolean {
        if (!eligible(app)) return true
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastAttempt != 0L && now - lastAttempt < TimeUnit.MINUTES.toMillis(5)) return true
        lastAttempt = now
        val success = refreshState.attempt(app) {
            val user = Tasks.await(InstallationIdentity.user(app), 30, TimeUnit.SECONDS)
            val cache = requireNotNull(store(app, user.uid))
            val backend = FirebaseActivationBackend(app)
            update(cache, backend)
        }
        // Retry failures on reconnect; network changes alone do not expire a fresh response.
        if (!success) invalidateRefresh()
        main.post { revision++ }
        return success
    }

    /** Invoked only for locally eligible volunteers, on fresh installs and upgrades alike. */
    internal fun update(cache: DispatchConfigStore, backend: FirebaseActivationBackend) {
        val previous = cache.read()
        val response = try {
            Tasks.await(backend.dispatchConfiguration(previous?.etag), 30, TimeUnit.SECONDS)
        } catch (error: java.util.concurrent.ExecutionException) {
            if ((error.cause as? AccessApiException)?.status != 403) throw error
            Tasks.await(backend.requestDispatchAccess(), 30, TimeUnit.SECONDS)
            Tasks.await(backend.dispatchConfiguration(previous?.etag), 30, TimeUnit.SECONDS)
        }
        if (response.status == 200) cache.replace(response.json, response.etag)
        else check(response.status == 304 && previous != null)
    }
}
