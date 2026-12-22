package atlow.chemi.mymada.sync

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.dictionary.DictionarySync
import atlow.chemi.mymada.integrations.InstallationIdentity
import atlow.chemi.mymada.integrations.ChatSync
import atlow.chemi.mymada.integrations.AccessSync
import atlow.chemi.mymada.integrations.DispatchConfiguration
import atlow.chemi.mymada.integrations.SdkAnalytics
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

internal fun complete(replica: SyncReplica, variable: String): Boolean {
    val units = replica.command("units").getJSONArray("units")
    return (0 until units.length()).map(units::getJSONObject).any {
        it.getJSONObject("scopes").has(variable) && it.getString("status") == "active" &&
            !it.isNull("echo") && it.isNull("bootstrapState") && it.isNull("restriction") &&
            (!it.has("cursor") || it.getLong("cursor") >= 0)
    }
}

/** Back up only unacknowledged user commands, never a replica's client ID, cursors or receipts. */
internal fun pendingCommands(app: Application, name: String, uid: String, replica: SyncReplica,
                             metrics: SyncMetrics = AppSync.metrics): Boolean {
    val table = when (name) {
        "access" -> "access_submissions"
        "chat" -> "chat_commands"
        else -> return false
    }
    val prefs = app.getSharedPreferences("PendingCommands", 0)
    val key = "$table:$uid"
    val saved = prefs.getString(key, null)
    if (saved == null && replica.command("pendingCommitIds").getJSONArray("ids").length() == 0) return false
    val rows = ChatSync.rows(replica, table).associateBy { it.getString("id") }
    val failed = if (name == "chat") ChatSync.failures(replica)
        else AccessSync.failedRows(replica).map { it.getString("id") }.toSet()
    val pending = linkedMapOf<String, JSONObject>()
    val previous = JSONArray(saved ?: "[]")
    var wasPending = false
    var rejected = false
    for (i in 0 until previous.length()) {
        val row = previous.getJSONObject(i)
        val id = row.getString("id")
        if (row.getString("owner_id") != uid) continue
        wasPending = true
        val receipt = rows[id]
        // An authoritative receipt supersedes a rejected replay of the same command.
        if (receipt != null && !receipt.isNull("result")) {
            if (receipt.optString("result") != "accepted") rejected = true
        } else if (id in failed) rejected = true
        else if (receipt == null) pending[id] = row
    }
    // A backup may predate a successful send on the old phone. Pull receipts first.
    val replay = pending.isNotEmpty() && complete(replica, "owner_id")
    if (replay) {
        val order = app.getSharedPreferences("ChatPendingOrder", 0)
        // Room naming precedes sends; SQLite row order is not composition order.
        for ((_, row) in pending.entries.sortedBy { order.getLong(it.key, 0L) }) {
            replica.command("mutate", JSONObject().put("mutations", JSONArray().put(
                JSONObject().put("op", "upsert").put("table", table).put("values", row))))
        }
    }
    for ((id, row) in rows) {
        if (id in failed || !row.isNull("result") || row.getString("owner_id") != uid) continue
        if (name == "chat" && row.getString("kind") !in listOf("name", "send")) continue
        row.remove("result")
        pending[id] = row
    }
    val updated = if (pending.isEmpty()) null else JSONArray(pending.values).toString()
    if (updated != saved) SyncMetrics.local { check(prefs.edit().putString(key, updated).commit()) }
    metrics.backlog(name, wasPending = wasPending, pending = pending.isNotEmpty(), rejected = rejected)
    return replay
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
    lateinit var metrics: SyncMetrics
        private set
    private const val JOB = 3001
    private var reconciling: Task<Boolean>? = null
    private var settingsListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Synchronized fun register(spec: ReplicaSpec) { specs[spec.name] = spec }

    /** Persist retry intent before first-time authentication, which may fail while offline. */
    fun start(app: Application, name: String,
              initialize: () -> Task<String> = { local(app, name) { uid, _ -> uid } }): Task<String> {
        remember(app, name)
        return initialize().addOnSuccessListener { refresh(app, name) }
    }

    private fun remember(app: Application, name: String) {
        val prefs = app.getSharedPreferences("Sync", 0)
        synchronized(this) {
            prefs.edit().putStringSet("replicas", prefs.getStringSet("replicas", emptySet())!!.toSet() + name).apply()
        }
        schedule(app)
    }

    fun install(app: Application) {
        metrics = SyncMetrics({ foreground }, { online(app) }, { name, labels ->
            SdkAnalytics.event(app, name, Bundle().apply { labels.forEach { (key, value) -> putString(key, value) } })
        })
        if (DispatchConfiguration.eligible(app)) schedule(app)
        settingsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "realM" && DispatchConfiguration.eligible(app)) {
                schedule(app)
                DispatchConfiguration.retry(app)
            }
        }.also { app.getSharedPreferences("Settings", 0).registerOnSharedPreferenceChangeListener(it) }
        executor.scheduleWithFixedDelay({ if (foreground) refreshDispatch(app) }, 5, 5, TimeUnit.MINUTES)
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
            syncRequested = { delay -> wake(app, name).request(delay) })
        try {
            spec.subscribe(replica, user.uid)
            pendingCommands(app, name, user.uid, replica)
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
            val (uid, replica) = SyncMetrics.local {
                open(app, name).also { (owner, db) ->
                    synchronized(this) { requireNotNull(specs[name]) }.prepare(app, owner, db)
                }
            }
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

    private fun wake(app: Application, name: String) = wakes.getOrPut(name) {
        SyncWakeScheduler(worker(name)) { if (foreground) refresh(app, name) }
    }

    fun refresh(app: Application, name: String): Task<Boolean> {
        if (!online(app)) return Tasks.forResult(false)
        val refresh = refreshes.getOrPut(name) {
            SyncRefresh(worker(name)) { syncRound(app, name) }
        }
        val completion = TaskCompletionSource<Boolean>()
        refresh.request().whenComplete { success, error ->
            val ok = error == null && success == true
            val last = app.getSharedPreferences("SyncSuccess", 0).edit()
            if (ok) last.putLong(name, System.currentTimeMillis()) else last.remove(name)
            last.apply()
            if (foreground) wake(app, name).request(if (ok) 300_000 else 30_000)
            completion.setResult(ok)
        }
        return completion.task
    }

    /** Called on the local owner: only the exchange leaves this executor. */
    private fun syncRound(app: Application, name: String): CompletableFuture<Boolean> {
        if (!online(app)) return CompletableFuture.completedFuture(false)
        return metrics.round(name) { exchange(app, name) }
    }

    private fun exchange(app: Application, name: String): CompletableFuture<String?> {
        val started = android.os.SystemClock.elapsedRealtime()
        val (uid, replica) = open(app, name)
        val spec = synchronized(this) { requireNotNull(specs[name]) }
        spec.prepare(app, uid, replica)
        val network = networkWorkers.getOrPut(name) { Executors.newSingleThreadExecutor() }
        return replica.syncAsync(network, realtime = { foreground },
            captured = { refreshes[name]?.captured() }).handleAsync({ outcome, error ->
            if (replicas[name]?.second !== replica) return@handleAsync "client.round_cancelled"
            val result = outcome ?: JSONObject().put("ok", false)
            // Receipts may enqueue follow-up work. A dirty request gets another round,
            // rather than being swallowed by the in-flight refresh.
            val replayed = pendingCommands(app, name, uid, replica)
            val followup = spec.prepare(app, uid, replica) || replayed
            val report = result.optJSONObject("report")
            val bootstrapping = error == null && result.optBoolean("ok") &&
                (report?.optJSONArray("bootstrapping")?.length() ?: 0) > 0 &&
                (report!!.optLong("segmentRowsApplied") > 0 || report.optLong("commitsApplied") > 0)
            if (followup || bootstrapping) refreshes[name]?.request()
            if (BuildConfig.DEBUG) android.util.Log.d("SyncTiming",
                "replica=$name round_ms=${android.os.SystemClock.elapsedRealtime() - started} " +
                    "ok=${result.optBoolean("ok")} " +
                    "transport=${result.optString("hostTransport")} " +
                    "exchange_ms=${result.optLong("hostExchangeMillis")}")
            if (error != null) throw error
            if (result.optBoolean("ok")) null else result.optString("errorCode")
        }, worker(name))
    }

    fun refreshDispatch(app: Application) = Tasks.call(executor) { online(app) && DispatchConfiguration.refresh(app) }

    fun reconnect(app: Application) {
        if (foreground) refresh(app) else reconcile(app)
    }

    private fun names(app: Application) =
        app.getSharedPreferences("Sync", 0).getStringSet("replicas", emptySet())!!.toSet()

    private var chatStarted = false
    @Synchronized private fun refresh(app: Application) {
        val targets = names(app).toMutableSet()
        if (!chatStarted) {
            chatStarted = true
            targets.remove(ChatSync.spec.name)
            ChatSync.start(app)
        }
        targets.forEach { refresh(app, it) }
        refreshDispatch(app)
    }

    // The persisted job still retries local work every 15 minutes, including after process death.
    // Only clean replicas may skip network I/O until the missed-event safety sweep.
    @Synchronized fun reconcile(app: Application): Task<Boolean> {
        if (!online(app)) return Tasks.forResult(false)
        reconciling?.let { if (!it.isComplete) return it }
        val last = app.getSharedPreferences("SyncSuccess", 0)
        val tasks = names(app).map { name ->
            val age = System.currentTimeMillis() - last.getLong(name, 0)
            if (age !in 0 until TimeUnit.HOURS.toMillis(6)) refresh(app, name)
            else local(app, name) { uid, replica ->
                replica.command("pendingCommitIds").getJSONArray("ids").length() > 0 ||
                    when (name) {
                        "dictionary" -> synchronized(DictionarySync) { DictionarySync.queue(app, uid).hasPending() }
                        "access" -> app.getSharedPreferences("PendingCommands", 0).contains("access_submissions:$uid")
                        "chat" -> app.getSharedPreferences("PendingCommands", 0).contains("chat_commands:$uid")
                        else -> true
                    }
            }.onSuccessTask { if (it) refresh(app, name) else Tasks.forResult(true) }
        } + refreshDispatch(app)
        return Tasks.whenAllComplete(tasks).continueWith {
            tasks.all { it.isSuccessful && it.result == true }
        }.also { reconciling = it }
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
        AppSync.reconcile(application).addOnCompleteListener {
            jobFinished(params, !it.isSuccessful || it.result != true)
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}
