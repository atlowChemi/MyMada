package atlow.chemi.mymada.integrations

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.sync.SyncMetrics
import atlow.chemi.mymada.sync.pendingCommands
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

class TransferTest {
    @Test fun transfer() {
        val args = InstrumentationRegistry.getArguments()
        val phase = requireNotNull(args.getString("phase"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val backup = app.getSharedPreferences("PhoneRecovery", 0)
        val settings = app.getSharedPreferences("Settings", 0)
        val pending = app.getSharedPreferences("PendingCommands", 0)
        val uid = "transfer-owner"
        val marker = InstallationIdentity.ensureMarker(File(app.noBackupFilesDir, "installation")) {}
        val secret = InstallationIdentity.restoreSecret(backup, marker)
        val local = "http://127.0.0.1:19090"
        if (phase == "unprotected") {
            check(settings.getString("testPreference", null) == "portable")
            check(!backup.contains("uid") && !backup.contains("secret"))
            check(!pending.contains("chat_commands:$uid"))
            check(!File(app.noBackupFilesDir, "source-only").exists())
            return
        }
        fun api(key: String) = FirebaseActivationBackend(app, { Tasks.forResult(key) },
            { URL(local + it.file).openConnection() as HttpURLConnection })
        val bearer = when (phase) {
            "restore" -> {
                check(settings.getString("testPreference", null) == "portable")
                check(settings.getBoolean("realM", false))
                check(backup.getString("uid", null) == uid)
                check(pending.contains("chat_commands:$uid"))
                check(!File(app.noBackupFilesDir, "source-only").exists())
                Tasks.await(InstallationIdentity.recover(app, backup, api(requireNotNull(secret)).recover(uid),
                    anonymous = { error("unexpected owner reset") },
                    restore = { response ->
                        check(response.getBoolean("activated"))
                        Tasks.call(java.util.concurrent.Executors.newSingleThreadExecutor()) {
                            val c = URL("http://127.0.0.1:19091").openConnection() as HttpURLConnection
                            c.doOutput = true
                            c.outputStream.use { it.write(response.getString("token").toByteArray()) }
                            c.inputStream.bufferedReader().use { it.readText() }
                        }
                    }), 30, TimeUnit.SECONDS)
            }
            else -> {
                check(secret == null)
                requireNotNull(args.getString("bearer"))
            }
        }
        val backend = api(bearer)
        if (phase == "fresh") {
            check(!backup.contains("uid") && !pending.contains("chat_commands:$uid"))
            check(!settings.contains("testPreference"))
            check(Tasks.await(backend.registerRecovery(marker, "f".repeat(43))).getString("uid") != uid)
            return
        }
        if (phase == "source" || phase == "restore") {
            val key = if (phase == "source") "d".repeat(43) else "e".repeat(43)
            check(Tasks.await(backend.registerRecovery(marker, key)).getString("uid") == uid)
            check(backup.edit().putString("uid", uid).putString("installation", marker).putString("secret", key).commit())
            Tasks.await(backend.registerDevice(marker))
        }
        val path = File(app.noBackupFilesDir, "fixture.db")
        val schema = JSONObject(app.assets.open("sync-schema.json").bufferedReader().use { it.readText() })
        val metrics = SyncMetrics({ true }, { true }, { _, _ -> })
        if (phase == "source") {
            check(settings.edit().putBoolean("realM", true).putString("testPreference", "portable").commit())
            File(app.noBackupFilesDir, "source-only").writeText("private")
            check(Tasks.await(backend.sendChat(UUID.randomUUID().toString(), "history")).getString("result") == "accepted")
            SyncReplica(path, schema, marker, JSONObject(), { null }, {}).use {
                ChatSync.spec.subscribe(it, uid)
                ChatSync.enqueue(it, listOf(ChatSync.command(uid, "send", "offline")))
                pendingCommands(app, "chat", uid, it, metrics)
                check(pending.contains("chat_commands:$uid"))
            }
            return
        }
        check(settings.getBoolean("realM", false))
        check(backup.getString("installation", null) == marker)
        SyncReplica(path, schema, marker, JSONObject().put("baseUrl", "$local/chat")
            .put("requestTimeoutMs", 5000).put("roundDeadlineMs", 10000),
            { JSONObject().put("Authorization", "Bearer $bearer") }, {}).use { replica ->
            ChatSync.spec.subscribe(replica, uid)
            repeat(16) {
                replica.sync(false)
                pendingCommands(app, "chat", uid, replica, metrics)
                val state = ChatSync.capture(uid, replica)
                if (state.messages.map { it.text }.sorted() == listOf("history", "offline") &&
                    state.messages.none { it.pending } && state.errors.isEmpty() &&
                    !pending.contains("chat_commands:$uid")) return
            }
            error("chat did not converge")
        }
    }
}
