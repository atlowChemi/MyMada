package atlow.chemi.mymada.sync

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.integrations.InstallationIdentity
import atlow.chemi.mymada.integrations.DispatchConfiguration
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** prepare runs on the serial worker and returns true when it queues follow-up work. */
internal data class ReplicaSpec(val name: String, val endpoint: String,
    val prepare: (Application, String, SyncReplica) -> Boolean = { _, _, _ -> false },
    val schemaAsset: String = "sync-schema.json",
    val units: (String) -> JSONArray) {
    // Each unit must cover at least one table; unrelated variables are separate units.
    fun subscribe(replica: SyncReplica, uid: String) =
        replica.command("subscribeMany", JSONObject().put("units", units(uid)))
}

internal object AppSync {
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val specs = mutableMapOf<String, ReplicaSpec>()
    private val replicas = mutableMapOf<String, Pair<String, SyncReplica>>()
    private val observers = CopyOnWriteArrayList<Pair<String, () -> Unit>>()
    @Volatile private var foreground = false
    private const val JOB = 3001
    private var refreshing: Task<Boolean>? = null
    private var settingsListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Synchronized fun register(spec: ReplicaSpec) { specs[spec.name] = spec }

    /** Persist retry intent before first-time authentication, which may fail while offline. */
    fun start(app: Application, name: String,
              initialize: () -> Task<String> = { local(app, name) { uid, _ -> uid } }): Task<String> {
        remember(app, name)
        return initialize().addOnSuccessListener { refresh(app) }
    }

    private fun remember(app: Application, name: String) {
        val prefs = app.getSharedPreferences("Sync", 0)
        synchronized(this) {
            prefs.edit().putStringSet("replicas", prefs.getStringSet("replicas", emptySet())!!.toSet() + name).apply()
        }
        schedule(app)
    }

    fun install(app: Application) {
        if (DispatchConfiguration.eligible(app)) schedule(app)
        settingsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "realM" && DispatchConfiguration.eligible(app)) {
                schedule(app)
                DispatchConfiguration.retry(app)
            }
        }.also { app.getSharedPreferences("Settings", 0).registerOnSharedPreferenceChangeListener(it) }
        executor.scheduleWithFixedDelay({ if (foreground) refresh(app) }, 30, 30, TimeUnit.SECONDS)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: android.app.Activity) {
                if (++started == 1) foreground(app, true)
            }
            override fun onActivityStopped(activity: android.app.Activity) {
                if (--started == 0) foreground(app, false)
            }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {}
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
    }

    private fun open(app: Application, name: String): Pair<String, SyncReplica> {
        val user = Tasks.await(InstallationIdentity.user(app), 30, TimeUnit.SECONDS)
        replicas[name]?.let {
            if (it.first == user.uid) return it
            it.second.close()
            replicas.remove(name)
        }
        val spec = synchronized(this) { requireNotNull(specs[name]) }
        val marker = requireNotNull(InstallationIdentity.id(app))
        val identity = java.security.MessageDigest.getInstance("SHA-256").digest(user.uid.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val replica = SyncReplica(File(app.noBackupFilesDir, "sync/$marker/$identity/$name.db"),
            JSONObject(app.assets.open(spec.schemaAsset).bufferedReader().use { it.readText() }),
            "$marker-$identity-$name", JSONObject().put("baseUrl", BuildConfig.BACKEND_URL + spec.endpoint)
                .put("requestTimeoutMs", 10000).put("roundDeadlineMs", 15000),
            { question ->
                val token = Tasks.await(InstallationIdentity.token(app, !question.isNull("rejected")), 30, TimeUnit.SECONDS)
                JSONObject().put("Authorization", "Bearer $token")
            }, { main.post { observers.filter { it.first == name }.forEach { it.second() } } })
        try {
            spec.subscribe(replica, user.uid)
        } catch (error: Throwable) {
            replica.close()
            throw error
        }
        return (user.uid to replica).also {
            replicas[name] = it
            remember(app, name)
        }
    }

    fun <T> local(app: Application, name: String, work: (String, SyncReplica) -> T): Task<T> =
        Tasks.call(executor) {
            val (uid, replica) = open(app, name)
            synchronized(this) { requireNotNull(specs[name]) }.prepare(app, uid, replica)
            work(uid, replica)
        }

    fun observe(name: String, listener: () -> Unit): Closeable {
        val entry = name to listener
        observers.add(entry)
        return Closeable { observers.remove(entry) }
    }

    @Synchronized fun refresh(app: Application): Task<Boolean> {
        val connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
        if (connectivity.getNetworkCapabilities(connectivity.activeNetwork)
                ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true)
            return Tasks.forResult(false)
        refreshing?.let { if (!it.isComplete) return it }
        return Tasks.call(executor) {
            val names = app.getSharedPreferences("Sync", 0).getStringSet("replicas", emptySet())!!.toSet()
            var success = true
            for (name in names) {
                try {
                    val (uid, replica) = open(app, name)
                    val spec = synchronized(this) { requireNotNull(specs[name]) }
                    spec.prepare(app, uid, replica)
                    if (!replica.sync(foreground)) success = false
                    // Process receipts even when no feature screen is observing this replica.
                    if (spec.prepare(app, uid, replica) && !replica.sync(foreground)) success = false
                }
                catch (_: Exception) { success = false }
            }
            if (!DispatchConfiguration.refresh(app)) success = false
            success
        }.also { refreshing = it }
    }

    fun foreground(app: Application, active: Boolean) {
        foreground = active
        if (active) {
            if (DispatchConfiguration.eligible(app)) schedule(app)
            DispatchConfiguration.invalidateRefresh()
            refresh(app)
        }
        else executor.execute { replicas.values.forEach { runCatching { it.second.disconnect() } } }
    }

    private fun schedule(app: Application) {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(JOB) != null) return
        scheduler.schedule(
            JobInfo.Builder(JOB, ComponentName(app, SyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L).setPersisted(true).build())
    }
}

/** OS-owned retry after process exit/reboot; no foreground service or permanent background socket. */
class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        AppSync.refresh(application).addOnCompleteListener {
            jobFinished(params, !it.isSuccessful || it.result != true)
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}
