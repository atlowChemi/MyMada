package atlow.chemi.mymada.dictionary

import android.app.Application
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.integrations.InstallationIdentity
import atlow.chemi.mymada.sync.AppSync
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import dev.mymada.syncular.SyncReplica
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.Executors

internal class SyncDictionarySource(private val app: Application) : DictionarySource {
    companion object {
        private val publicWorker = Executors.newSingleThreadExecutor()
        private val draftWorker = Executors.newSingleThreadExecutor()
    }
    private val cache = app.getSharedPreferences("PublishedDictionary", 0)
    private var onError: ((DictionaryRejected) -> Unit)? = null
    private val reported = mutableSetOf<String>()
    override fun newKey(): String = UUID.randomUUID().toString()
    override fun errors(changed: (DictionaryRejected) -> Unit): () -> Unit {
        onError = changed
        return { onError = null }
    }

    override fun listen(result: (List<DictionaryEntry>?, Boolean, Exception?) -> Unit): () -> Unit {
        var closed = false
        var nativeSnapshot = false
        var publicFresh = false
        var lastNative: List<DictionaryEntry>? = null
        fun read() {
            AppSync.local(app, DictionarySync.spec.name) { uid, replica ->
                val entries = if (complete(replica, "public_scope")) {
                    DictionarySync.rows(replica, "dictionary_term_rows").map(::entry)
                } else null
                entries to DictionarySync.queue(app, uid).errors()
            }.addOnSuccessListener { (entries, errors) ->
                if (!closed) {
                    if (entries != null) {
                        nativeSnapshot = true
                        val changed = lastNative != null && lastNative != entries
                        lastNative = entries
                        // An initial disk read must not overwrite a newer unauthenticated GET.
                        if (!publicFresh || changed) {
                            store(entries)
                            result(entries, !changed, null)
                        }
                    }
                    errors.forEach { (id, error) -> if (reported.add(id)) onError?.invoke(error) }
                }
            }
        }
        val observer = AppSync.observe(DictionarySync.spec.name, ::read)
        // Public reading must not depend on anonymous authentication succeeding.
        Tasks.call(publicWorker) {
            cache.getString("terms", null)?.let { decode(JSONArray(it)) }
        }.addOnSuccessListener { if (!closed && !nativeSnapshot && it != null) result(it, true, null) }
        Tasks.call(publicWorker) { published() }.addOnSuccessListener {
            if (!closed) { publicFresh = true; store(it); result(it, false, null) }
        }.addOnFailureListener { if (!closed && !nativeSnapshot) result(null, true, it) }
        AppSync.start(app, DictionarySync.spec.name).addOnCompleteListener { if (!closed) read() }
        return { closed = true; observer.close() }
    }

    override fun pending(key: String, result: (DictionaryProposal?, Exception?) -> Unit) {
        val name = DictionarySync.spec.name
        pendingDictionaryEdit(read = {
            AppSync.local(app, name) { uid, replica ->
                if (complete(replica, "owner_id")) PendingSnapshot(DictionarySync.queue(app, uid).pending(key, replica))
                else null
            }
        }, refresh = { AppSync.refresh(app, name) })
            .addOnSuccessListener { result(it, null) }.addOnFailureListener { result(null, it) }
    }

    override fun submit(key: String, edit: Boolean, fields: Map<String, Any>, proposal: DictionaryProposal?,
                        result: (Exception?) -> Unit): () -> Unit {
        var cancelled = false
        // AppSync.local can be queued behind a network round. Only wait for the journal commit.
        InstallationIdentity.user(app).continueWith(draftWorker) { task ->
            val queue = DictionarySync.queue(app, task.result.uid)
            synchronized(DictionarySync) {
                queue.submit(key, if (edit) key else null, fields, proposal)
            }
        }.addOnSuccessListener {
            if (!cancelled) result(null)
            AppSync.start(app, DictionarySync.spec.name)
        }.addOnFailureListener { if (!cancelled) result(it) }
        return { cancelled = true }
    }

    private fun store(entries: List<DictionaryEntry>) {
        cache.edit().putString("terms", JSONArray(entries.map {
            JSONObject().put("id", it.key).put("name", it.name).put("definition", it.definition)
        }).toString()).apply()
    }

    private fun published(): List<DictionaryEntry> = publishedDictionary { after ->
            val suffix = after?.let { "?after=" + URLEncoder.encode(it, "UTF-8") }.orEmpty()
            val connection = URL(BuildConfig.BACKEND_URL + "/api/dictionary/terms" + suffix).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", "application/json")
                check(connection.responseCode == 200) { "Dictionary unavailable" }
                val bytes = connection.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (output.size() <= 1_048_576) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                require(bytes.size <= 1_048_576)
                JSONObject(String(bytes, Charsets.UTF_8))
            } finally { connection.disconnect() }
    }

    internal fun complete(replica: SyncReplica, variable: String): Boolean {
        val units = replica.command("units").getJSONArray("units")
        return (0 until units.length()).map(units::getJSONObject).any {
            it.getJSONObject("scopes").has(variable) && it.getString("status") == "active" &&
                !it.isNull("echo") && it.isNull("bootstrapState") && it.isNull("restriction") &&
                (!it.has("cursor") || it.getLong("cursor") >= 0)
        }
    }

    private fun decode(array: JSONArray) = (0 until array.length()).map { entry(array.getJSONObject(it)) }
    private fun entry(row: JSONObject) = publishedEntry(row)
}

/** A missing snapshot means owner bootstrap is incomplete, not that there is no edit. */
internal data class PendingSnapshot(val proposal: DictionaryProposal?)

internal fun pendingDictionaryEdit(read: () -> Task<PendingSnapshot?>, refresh: () -> Task<Boolean>): Task<DictionaryProposal?> =
    read().onSuccessTask { snapshot ->
        val update = refresh()
        if (snapshot != null) Tasks.forResult(snapshot.proposal)
        else update.onSuccessTask { read() }.onSuccessTask {
            Tasks.forResult(checkNotNull(it) { "Pending proposals not available yet" }.proposal)
        }
    }

private fun publishedEntry(row: JSONObject) = requireNotNull(dictionaryEntry(row.getString("id"),
    mapOf("name" to row.get("name"), "definition" to row.get("definition"))))

/** Only return a replacement snapshot after every public page succeeds. */
internal fun publishedDictionary(page: (String?) -> JSONObject): List<DictionaryEntry> {
    val entries = linkedMapOf<String, DictionaryEntry>()
    val seen = mutableSetOf<String>()
    var after: String? = null
    do {
        val response = page(after)
        val rows = response.getJSONArray("terms")
        for (i in 0 until rows.length()) {
            val entry = publishedEntry(rows.getJSONObject(i))
            entries[entry.key] = entry
        }
        after = if (response.isNull("next")) null else response.getString("next")
        if (after != null) check(seen.add(after)) { "Repeated dictionary page" }
    } while (after != null)
    return entries.values.toList()
}
