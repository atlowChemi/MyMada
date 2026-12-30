package atlow.chemi.mymada.integrations

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import atlow.chemi.mymada.dictionary.DictionarySync
import atlow.chemi.mymada.dictionary.DictionaryQueue
import atlow.chemi.mymada.sync.SyncMetrics
import atlow.chemi.mymada.sync.rowValues
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import org.junit.Test

class AcceptanceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val args = InstrumentationRegistry.getArguments()
    private val uid = "acceptance-owner"
    private val base = "http://127.0.0.1:19090"
    private val token = args.getString("bearer")!!
    private val id = args.getString("request")!!
    private fun open(name: String, online: Boolean): SyncReplica {
        val spec = if (name == "access") AccessSync.spec else DictionarySync.spec
        val schema = JSONObject(app.assets.open(spec.schemaAsset).bufferedReader().use { it.readText() })
        val transport = JSONObject()
        if (online) transport.put("baseUrl", "$base/$name")
        return SyncReplica(File(app.cacheDir, "$name.db"), schema, "acceptance-$name", transport,
            { JSONObject().put("Authorization", "Bearer $token") }, {}).also { spec.subscribe(it, uid) }
    }
    @Test fun offline() {
        open("access", online = false).use {
            AccessSync.enqueue(it, uid, ActivationContract.request(id, "offline@example.test", "Test", "Approval"))
            check(AccessSync.history(it).single().state == "queued")
        }
    }
    @Test fun submit() {
        open("access", online = true).use {
            check(AccessSync.history(it).single().state == "queued")
            repeat(10) { _ -> check(it.sync(false)) }
            check(it.command("pendingCommitIds").getJSONArray("ids").length() == 0)
            check(AccessSync.history(it).single().state == args.getString("expected"))
        }
    }
    @Test fun refresh() {
        open("access", online = true).use {
            repeat(5) { _ -> check(it.sync(false)) }
            val row = AccessSync.history(it).single()
            check(row.id == id && row.state == args.getString("expected")) { row.state }
        }
    }
    @Test fun redeem() {
        val origin = "https://activation.invalid"
        val link = requireNotNull(ActivationLink.parse("$origin/activate#id=$id&token=${args.getString("link")}", origin))
        val api = FirebaseActivationBackend(app, { Tasks.forResult(token) },
            { URL(base + it.file).openConnection() as HttpURLConnection })
        check(Tasks.await(api.redeemLink(link.first, link.second)) == ActivationContract.Result.READY)
    }
    private val journal = File(app.cacheDir, "drafts.json")
    private fun queue() = DictionaryQueue({ if (journal.exists()) journal.readText() else "[]" },
        journal::writeText, SyncMetrics({ true }, { false }, { _, _ -> }), app)
    @Test fun drafts() {
        open("dictionary", online = false).use {
            val q = queue()
            q.submit("draft", null, mapOf("name" to "OfflineTerm", "definition" to "First"), null)
            check(q.drain(uid, it))
            q.submit("draft", null, mapOf("name" to "OfflineTerm", "definition" to "Replacement"), q.pending("draft", it))
        }
    }
    @Test fun syncDrafts() {
        open("dictionary", online = true).use {
            val q = queue()
            check(q.pending("draft", it)?.definition == "Replacement")
            repeat(15) { _ ->
                check(it.sync(false))
                q.drain(uid, it)
                check(q.errors().isEmpty())
                check(it.rowValues("dictionary_term_rows").none { r -> r.optString("name") == "OfflineTerm" })
                if (!q.hasPending() && it.rowValues("dictionary_pending_rows").singleOrNull()?.optString("definition") == "Replacement") return
            }
            error("did not receive replacement")
        }
    }
    @Test fun published() {
        open("dictionary", online = true).use {
            repeat(10) { _ ->
                check(it.sync(false))
                queue().drain(uid, it)
                if (it.rowValues("dictionary_term_rows").singleOrNull { r -> r.optString("name") == "OfflineTerm" }
                    ?.optString("definition") == "Replacement" && queue().pending("draft", it) == null) return
            }
            error("published revision missing")
        }
    }
}
