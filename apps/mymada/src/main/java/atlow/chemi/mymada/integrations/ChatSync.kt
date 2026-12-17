package atlow.chemi.mymada.integrations

import android.app.Application
import atlow.chemi.mymada.sync.AppSync
import atlow.chemi.mymada.sync.ReplicaSpec
import com.google.android.gms.tasks.Task
import dev.mymada.syncular.SyncReplica
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Commands and receipts live in Syncular SQLite, not in notification preferences. */
internal object ChatSync {
    val spec = ReplicaSpec("chat", "/chat") { uid ->
        JSONObject().put("owner_id", uid).put("room_id", "installation:$uid")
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
                                 val seen: Boolean?, val errors: Set<String>)

    internal fun snapshot(uid: String, rooms: List<JSONObject>, messages: List<JSONObject>,
                          commands: List<JSONObject>, failures: Set<String>): Snapshot {
        val room = rooms.firstOrNull { it.getString("id") == "installation:$uid" }
        val errors = failures + commands.filter { !it.isNull("result") && it.optString("result") != "accepted" }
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
            pendingName ?: room?.takeUnless { it.isNull("name") }?.getString("name")
                ?: if (commands.any { it.getString("kind") == "name" && it.getString("id") in errors }) "" else null,
            if (pending.isNotEmpty()) false else room?.takeUnless { it.isNull("seen_by_admin") }
                ?.getInt("seen_by_admin")?.let { it != 0 }, errors)
    }
}

internal class SyncChatBackend(private val app: Application) : ChatBackend {
    private val reported = mutableSetOf<String>()
    private val order = app.getSharedPreferences("ChatPendingOrder", 0)
    override fun identity(): Task<String> = AppSync.local(app, ChatSync.spec.name) { uid, replica ->
        val existing = ChatSync.rows(replica, "chat_commands").map { it.getString("id") }.toSet()
        val failed = ChatSync.failures(replica)
        val legacy = ChatContract.identity(atlow.chemi.mymada.helpers.MyFirebaseMessagingService.chatIdentity(app))
        val kind = if (legacy == null) "open" else "claim"
        // Stable across process death, including a rejected native commit. Never auto-retry a terminal claim.
        val preferences = app.getSharedPreferences("ChatInitialization", 0)
        val id = preferences.getString(uid, null) ?: UUID.randomUUID().toString().also {
            check(preferences.edit().putString(uid, it).commit())
        }
        if (id !in existing && id !in failed) ChatSync.enqueue(replica, listOf(ChatSync.command(uid, kind, legacy, id)))
        uid
    }.addOnSuccessListener { DeviceRegistration.retry(app); AppSync.refresh(app) }

    override fun listen(identity: String, changed: (String, Any?) -> Unit, failed: () -> Unit): () -> Unit {
        var closed = false
        var previous = emptySet<String>()
        fun read() {
            AppSync.local(app, ChatSync.spec.name) { uid, replica ->
                check(uid == identity)
                val rejected = ChatSync.failedCommands(replica)
                ChatSync.snapshot(uid, ChatSync.rows(replica, "chat_room_rows"),
                    ChatSync.rows(replica, "chat_message_rows"), ChatSync.rows(replica, "chat_commands") + rejected,
                    rejected.map { it.getString("id") }.toSet())
            }.addOnSuccessListener { snapshot ->
                if (!closed) {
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
                    if ((snapshot.errors - reported).isNotEmpty()) {
                        reported.addAll(snapshot.errors)
                        changed("CommandError", true)
                    }
                }
            }.addOnFailureListener { if (!closed) failed() }
        }
        val observer = AppSync.observe(ChatSync.spec.name, ::read)
        read()
        AppSync.refresh(app)
        return { closed = true; observer.close() }
    }

    override fun send(identity: String, name: String, text: String): Task<Void> =
        write(identity) { uid, replica ->
            val roomName = ChatSync.rows(replica, "chat_room_rows").firstOrNull { it.getString("id") == "installation:$uid" }
                ?.optString("name")
            val pendingName = pendingName(replica)
            require(pendingName == null || pendingName == name) { "A different name is still queued" }
            val send = ChatSync.command(uid, "send", text)
            // Ordering metadata is local only; never display it as an authoritative send time.
            val sequence = order.getLong("sequence", 0) + 1
            check(order.edit().putLong("sequence", sequence).putLong(send.getString("id"), sequence).commit())
            ChatSync.enqueue(replica, buildList {
                if (roomName != name && pendingName == null) add(ChatSync.command(uid, "name", name))
                add(send)
            })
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
        }.continueWith<Void> {
            if (!it.isSuccessful) throw it.exception ?: IllegalStateException("Could not queue chat command")
            AppSync.refresh(app)
            null
        }
}
