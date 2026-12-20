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
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import dev.mymada.syncular.SyncWakeScheduler
import dev.mymada.syncular.SyncRefresh
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CompletableFuture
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
    // A slow access/dispatch request must not block chat's local SQLite work.
    private val workers = ConcurrentHashMap<String, java.util.concurrent.ScheduledExecutorService>()
    private val networkWorkers = ConcurrentHashMap<String, java.util.concurrent.ExecutorService>()
    private val wakes = ConcurrentHashMap<String, SyncWakeScheduler>()
    private val refreshes = ConcurrentHashMap<String, SyncRefresh>()
    private fun worker(name: String) = workers.getOrPut(name) { Executors.newSingleThreadScheduledExecutor() }
    private val main = Handler(Looper.getMainLooper())
    private val specs = mutableMapOf<String, ReplicaSpec>()
    private val replicas = ConcurrentHashMap<String, Pair<String, SyncReplica>>()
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
            }, { main.post { observers.filter { it.first == name }.forEach { it.second() } } },
            owner = worker(name),
            syncRequested = { delay ->
                wakes.getOrPut(name) {
                    SyncWakeScheduler(worker(name)) { if (foreground) refresh(app, name) }
                }.request(delay)
            })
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
        Tasks.call(worker(name)) {
            val (uid, replica) = open(app, name)
            synchronized(this) { requireNotNull(specs[name]) }.prepare(app, uid, replica)
            work(uid, replica)
        }

    fun observe(name: String, listener: () -> Unit): Closeable {
        val entry = name to listener
        observers.add(entry)
        return Closeable { observers.remove(entry) }
    }

    private fun online(app: Application): Boolean {
        val connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
        return connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    fun refresh(app: Application, name: String): Task<Boolean> {
        if (!online(app)) return Tasks.forResult(false)
        val refresh = refreshes.getOrPut(name) {
            SyncRefresh(worker(name)) { syncRound(app, name) }
        }
        val completion = TaskCompletionSource<Boolean>()
        refresh.request().whenComplete { success, error ->
            completion.setResult(error == null && success == true)
        }
        return completion.task
    }

    /** Called on the local owner: only the exchange leaves this executor. */
    private fun syncRound(app: Application, name: String): CompletableFuture<Boolean> {
        if (!online(app)) return CompletableFuture.completedFuture(false)
        val started = android.os.SystemClock.elapsedRealtime()
        val (uid, replica) = open(app, name)
        val spec = synchronized(this) { requireNotNull(specs[name]) }
        spec.prepare(app, uid, replica)
        val network = networkWorkers.getOrPut(name) { Executors.newSingleThreadExecutor() }
        return replica.syncAsync(network, realtime = { foreground },
            captured = { refreshes[name]?.captured() }).handleAsync({ outcome, error ->
            if (replicas[name]?.second !== replica) return@handleAsync false
            val result = outcome ?: JSONObject().put("ok", false)
            // Receipts may enqueue follow-up work. A dirty request gets another round,
            // rather than being swallowed by the in-flight refresh.
            val followup = spec.prepare(app, uid, replica)
            val report = result.optJSONObject("report")
            val bootstrapping = error == null && result.optBoolean("ok") &&
                (report?.optJSONArray("bootstrapping")?.length() ?: 0) > 0 &&
                (report!!.optLong("segmentRowsApplied") > 0 || report.optLong("commitsApplied") > 0)
            if (followup || bootstrapping) refreshes[name]?.request()
            if (BuildConfig.DEBUG) android.util.Log.d("SyncTiming",
                "replica=$name round_ms=${android.os.SystemClock.elapsedRealtime() - started} " +
                    "ok=${result.optBoolean("ok")} code=${result.optString("errorCode")} " +
                    "cause=${result.optJSONObject("details")?.optString("causeKind").orEmpty()} " +
                    "transport=${result.optString("hostTransport")} " +
                    "exchange_ms=${result.optLong("hostExchangeMillis")}")
            result.optBoolean("ok")
        }, worker(name)).exceptionally {
            if (BuildConfig.DEBUG) android.util.Log.d("SyncTiming",
                "replica=$name round_ms=${android.os.SystemClock.elapsedRealtime() - started} failed=true")
            false
        }
    }

    @Synchronized fun refresh(app: Application): Task<Boolean> {
        if (!online(app)) return Tasks.forResult(false)
        refreshing?.let { if (!it.isComplete) return it }
        val names = app.getSharedPreferences("Sync", 0).getStringSet("replicas", emptySet())!!.toSet()
        val tasks = names.map { refresh(app, it) } + Tasks.call(executor) { DispatchConfiguration.refresh(app) }
        return Tasks.whenAllComplete(tasks).continueWith {
            tasks.all { it.isSuccessful && it.result == true }
        }.also { refreshing = it }
    }

    fun foreground(app: Application, active: Boolean) {
        foreground = active
        if (active) {
            if (DispatchConfiguration.eligible(app)) schedule(app)
            DispatchConfiguration.invalidateRefresh()
            refresh(app)
        }
        else replicas.keys.forEach { name ->
            fun disconnectWhenIdle() {
                worker(name).execute {
                    if (!foreground) {
                        val pending = refreshes[name]?.active()
                        if (pending != null) pending.whenComplete { _, _ -> disconnectWhenIdle() }
                        else runCatching { replicas[name]?.second?.disconnect() }
                    }
                }
            }
            disconnectWhenIdle()
        }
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
