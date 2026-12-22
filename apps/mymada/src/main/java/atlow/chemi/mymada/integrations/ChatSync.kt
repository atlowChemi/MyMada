package atlow.chemi.mymada.integrations

import android.app.Application
import atlow.chemi.mymada.sync.AppSync
import atlow.chemi.mymada.sync.pendingCommands
import atlow.chemi.mymada.sync.ReplicaSpec
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Commands and receipts live in Syncular SQLite, not in notification preferences. */
internal object ChatSync {
    val spec = ReplicaSpec("chat", "/chat", prepare = ::initialize) { uid ->
        JSONArray().put(JSONObject().put("owner_id", uid))
            .put(JSONObject().put("room_id", "installation:$uid"))
    }

    @Volatile internal var cached: Pair<String, Snapshot>? = null

    fun start(app: Application) = AppSync.start(app, spec.name) {
        AppSync.local(app, spec.name) { uid, replica ->
            capture(uid, replica)
            uid
        }
    }.addOnSuccessListener { DeviceRegistration.retry(app) }

    fun initial(uid: String, load: () -> Task<Snapshot>): Task<Snapshot> =
        cached?.takeIf { it.first == uid }?.let { Tasks.forResult(it.second) } ?: load()

    fun capture(uid: String, replica: SyncReplica): Snapshot {
        return snapshot(uid, rows(replica, "chat_room_rows"), rows(replica, "chat_message_rows"),
            rows(replica, "chat_commands"), failures(replica))
            .also { cached = uid to it }
    }

    private fun initialize(app: Application, uid: String, replica: SyncReplica): Boolean {
        val preferences = app.getSharedPreferences("ChatInitialization", 0)
        fun id(key: String) = preferences.getString(key, null) ?: UUID.randomUUID().toString().also {
            check(preferences.edit().putString(key, it).commit())
        }
        val legacy = ChatContract.identity(atlow.chemi.mymada.helpers.MyFirebaseMessagingService.chatIdentity(app))
        val receipts = rows(replica, "chat_commands").associate {
            it.getString("id") to ChatContract.Receipt(it.getString("kind"),
                if (it.isNull("result")) null else it.getString("result"))
        }
        // Keep the original UID-keyed operation, including its terminal receipt.
        // A distinct open operation can only create the authenticated caller's own room.
        val (id, kind) = ChatContract.initialization(id(uid), id("$uid:open"), legacy, receipts, failures(replica))
            ?: return false
        enqueue(replica, listOf(command(uid, kind, if (kind == "claim") legacy else null, id)))
        return true
    }

    internal fun rows(replica: SyncReplica, table: String): List<JSONObject> {
        val rows = replica.command("readRows", JSONObject().put("table", table)).getJSONArray("rows")
        return (0 until rows.length()).map { rows.getJSONObject(it).getJSONObject("values") }
    }

    internal fun command(uid: String, kind: String, value: String? = null,
                         id: String = UUID.randomUUID().toString()): JSONObject =
        JSONObject().put("id", id).put("owner_id", uid).put("kind", kind).apply {
            when (kind) {
                "send" -> put("text", ChatContract.text(requireNotNull(value), multiline = true))
                "name" -> put("name", ChatContract.text(requireNotNull(value)))
                "claim" -> put("legacy_id", requireNotNull(ChatContract.identity(value)))
                "open" -> Unit
                else -> error("Unsupported installation command")
            }
        }

    internal fun enqueue(replica: SyncReplica, commands: List<JSONObject>) {
        if (commands.isEmpty()) return
        replica.command("mutate", JSONObject().put("mutations", JSONArray().apply {
            commands.forEach { put(JSONObject().put("op", "upsert").put("table", "chat_commands").put("values", it)) }
        }))
    }

    internal fun failures(replica: SyncReplica): Set<String> =
        failedCommands(replica).map { it.getString("id") }.toSet()

    internal fun failedCommands(replica: SyncReplica): List<JSONObject> {
        val outcomes = replica.command("commitOutcomes", JSONObject().put("query",
            JSONObject().put("activeOnly", true))).getJSONArray("outcomes")
        return buildList {
            for (index in 0 until outcomes.length()) {
                val outcome = outcomes.getJSONObject(index)
                if (outcome.optString("status") !in listOf("rejected", "conflict")) continue
                val operations = outcome.optJSONArray("operations") ?: continue
                for (i in 0 until operations.length()) {
                    val op = operations.getJSONObject(i)
                    if (op.optString("table") == "chat_commands")
                        op.optJSONObject("values")?.let { add(it) }
                }
            }
        }
    }

    internal data class Snapshot(val messages: List<ChatContract.Message>, val name: String?,
                                 val seen: Boolean?, val errors: Set<String>, val accepted: Set<String>,
                                 val confirmedName: String?)

    internal fun snapshot(uid: String, rooms: List<JSONObject>, messages: List<JSONObject>,
                          commands: List<JSONObject>, failures: Set<String>): Snapshot {
        val room = rooms.firstOrNull { it.getString("id") == "installation:$uid" }
        // Both phones may replay one command. Its owner receipt supersedes a rejected duplicate.
        val unresolved = failures - commands.filterNot { it.isNull("result") }.map { it.getString("id") }.toSet()
        val errors = unresolved + commands.filter {
            !it.isNull("result") && it.optString("result") != "accepted" &&
                !(it.optString("kind") == "claim" && it.optString("result") == "claim_unavailable")
        }
            .map { it.getString("id") }
        val accepted = messages.filter { it.getString("room_id") == "installation:$uid" }.map {
            ChatContract.Message(it.getString("id"), when (it.getString("sender_kind")) {
                "admin" -> "admin"
                "installation" -> uid
                else -> error("Unsupported chat sender kind")
            }, it.getString("text"), if (it.isNull("sent_at")) null else it.getLong("sent_at"))
        }
        val pending = commands.filter {
            it.getString("kind") == "send" && it.isNull("result") && it.getString("id") !in errors
        }.map { ChatContract.Message(it.getString("id"), uid, it.getString("text"), null, pending = true) }
        val pendingName = commands.firstOrNull {
            it.getString("kind") == "name" && it.isNull("result") && it.getString("id") !in errors
        }?.getString("name")
        return Snapshot((accepted + pending).distinctBy { it.key },
            pendingName ?: room?.takeUnless { it.isNull("name") }?.getString("name")?.takeIf { it.isNotBlank() },
            if (pending.isNotEmpty()) false else room?.takeUnless { it.isNull("seen_by_admin") }
                ?.getInt("seen_by_admin")?.let { it != 0 }, errors,
            commands.filter { it.optString("kind") == "send" && it.optString("result") == "accepted" }
                .map { it.getString("id") }.toSet(),
            room?.takeIf { pendingName == null && !it.isNull("name") }?.getString("name"))
    }
}

internal class SyncChatBackend(private val app: Application) : ChatBackend {
    private val reported = mutableSetOf<String>()
    private val order = app.getSharedPreferences("ChatPendingOrder", 0)
    private var initial: Pair<String, ChatSync.Snapshot>? = null
    override fun identity(): Task<String> = AppSync.start(app, ChatSync.spec.name) {
        InstallationIdentity.user(app).onSuccessTask { user ->
            // A network round on this replica must not hold already-loaded history hostage.
            ChatSync.initial(user.uid) {
                AppSync.local(app, ChatSync.spec.name) { uid, replica ->
                    check(uid == user.uid)
                    ChatSync.capture(uid, replica)
                }
            }.onSuccessTask { snapshot ->
                initial = user.uid to snapshot
                Tasks.forResult(user.uid)
            }
        }
    }.addOnSuccessListener { DeviceRegistration.retry(app) }

    override fun listen(identity: String, changed: (String, Any?) -> Unit, failed: (Exception) -> Unit): () -> Unit {
        var closed = false
        var previous = emptySet<String>()
        fun display(snapshot: ChatSync.Snapshot) {
            if (closed) return
            val keys = snapshot.messages.map { it.key }.toSet()
            (previous - keys).forEach { changed(it, null) }
            snapshot.messages.forEach {
                changed(it.key, mapOf("sender" to it.sender, "msg" to it.text, "time" to it.time,
                    "pending" to it.pending, "localOrder" to order.getLong(it.key, 0)))
            }
            order.edit().apply {
                (snapshot.errors + snapshot.messages.filterNot { it.pending }.map { it.key }).forEach { remove(it) }
            }.apply()
            previous = keys
            snapshot.name?.let { changed("Name", it) }
            changed("SeenByAdmin", snapshot.seen)
            snapshot.accepted.forEach { changed("Accepted", it) }
            snapshot.errors.forEach { changed("Rejected", it) }
            if (snapshot.messages.isNotEmpty()) changed("Loading", false)
            if ((snapshot.errors - reported).isNotEmpty()) {
                reported.addAll(snapshot.errors)
                changed("CommandError", true)
            }
        }
        fun read() {
            AppSync.local(app, ChatSync.spec.name) { uid, replica ->
                check(uid == identity)
                ChatSync.capture(uid, replica)
            }.addOnSuccessListener(::display).addOnFailureListener { if (!closed) failed(it) }
        }
        val observer = AppSync.observe(ChatSync.spec.name, ::read)
        initial?.takeIf { it.first == identity }?.second?.let(::display)
        initial = null
        read()
        AppSync.refresh(app, ChatSync.spec.name).addOnCompleteListener {
            if (!closed) changed("Loading", false)
        }
        return { closed = true; observer.close() }
    }

    override fun send(identity: String, id: String, name: String, text: String): Task<ChatDelivery> {
        val validated = try { ChatContract.text(text, multiline = true) }
        catch (error: Exception) { return Tasks.forException(error) }
        val connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
        val online = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        // Existing, named rooms can send without waiting for a native pull. First-time
        // initialization and pending renames keep their existing durable ordering.
        if (online && ChatSync.cached?.let { it.first == identity && it.second.confirmedName == name } == true) {
            val started = android.os.SystemClock.elapsedRealtime()
            return InstallationIdentity.user(app).onSuccessTask { user ->
                check(user.uid == identity)
                deliverChat(app, id, online = { FirebaseActivationBackend(app).sendChat(id, validated) },
                    queue = { enqueue(identity, id, name, validated) })
            }.addOnCompleteListener {
                if (atlow.chemi.mymada.BuildConfig.DEBUG) android.util.Log.d("ChatTiming",
                    "direct_send_ms=${android.os.SystemClock.elapsedRealtime() - started} " +
                        "delivery=${if (it.isSuccessful) it.result else "failed"}")
                AppSync.refresh(app, ChatSync.spec.name)
            }
        }
        return enqueue(identity, id, name, validated).onSuccessTask { Tasks.forResult(ChatDelivery.QUEUED) }
    }

    private fun enqueue(identity: String, id: String, name: String, text: String): Task<Void> {
        val started = android.os.SystemClock.elapsedRealtime()
        return write(identity) { uid, replica ->
            val roomName = ChatSync.rows(replica, "chat_room_rows").firstOrNull { it.getString("id") == "installation:$uid" }
                ?.optString("name")
            val pendingName = pendingName(replica)
            require(pendingName == null || pendingName == name) { "A different name is still queued" }
            val send = ChatSync.command(uid, "send", text, id)
            // Ordering metadata is local only; never display it as an authoritative send time.
            val sequence = order.getLong("sequence", 0) + 1
            check(order.edit().putLong("sequence", sequence).putLong(send.getString("id"), sequence).commit())
            ChatSync.enqueue(replica, buildList {
                if (roomName != name && pendingName == null) add(ChatSync.command(uid, "name", name))
                add(send)
            })
        }.addOnCompleteListener {
            if (atlow.chemi.mymada.BuildConfig.DEBUG) android.util.Log.d("ChatTiming",
                "enqueue_ms=${android.os.SystemClock.elapsedRealtime() - started} success=${it.isSuccessful}")
        }
    }

    override fun name(identity: String, name: String): Task<Void> =
        write(identity) { uid, replica ->
            val pending = pendingName(replica)
            require(pending == null || pending == name) { "A different name is still queued" }
            if (pending == null) ChatSync.enqueue(replica, listOf(ChatSync.command(uid, "name", name)))
        }

    private fun pendingName(replica: SyncReplica): String? {
        val failed = ChatSync.failures(replica)
        return ChatSync.rows(replica, "chat_commands").firstOrNull {
            it.getString("kind") == "name" && it.isNull("result") && it.getString("id") !in failed
        }?.getString("name")
    }

    private fun write(identity: String, work: (String, SyncReplica) -> Unit): Task<Void> =
        AppSync.local(app, ChatSync.spec.name) { uid, replica ->
            check(uid == identity)
            work(uid, replica)
            pendingCommands(app, ChatSync.spec.name, uid, replica)
        }.continueWith<Void> {
            if (!it.isSuccessful) throw it.exception ?: IllegalStateException("Could not queue chat command")
            AppSync.refresh(app, ChatSync.spec.name)
            null
        }
}
