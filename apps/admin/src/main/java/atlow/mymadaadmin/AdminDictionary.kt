package atlow.mymadaadmin

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import com.google.android.gms.tasks.Task
import org.json.JSONObject
import java.util.UUID

internal enum class DictionaryFilter(val wire: String, val label: Int) {
    Pending("pending", R.string.dict_review),
    All("all", R.string.requests_all),
    Creations("creations", R.string.dict_creations),
    Edits("edits", R.string.dict_edits),
    Retired("retired", R.string.dict_retired),
}

internal data class DictionarySummary(val source: String, val id: String, val name: String, val preview: String, val badge: Int) {
    val key get() = "$source:$id"
}

internal class AdminDictionary(private val call: (String, String, JSONObject) -> Task<JSONObject>) {
    var detail by mutableStateOf<DictionaryDetail?>(null); private set
    var notice by mutableStateOf<Int?>(null)
    fun open(row: DictionarySummary?) {
        if (detail != null || error == R.string.requests_denied) return
        notice = null
        detail = DictionaryDetail(row, call) { result ->
            detail = null
            notice = result
            if (result == R.string.requests_denied) deny() else refresh()
        }
        if (row != null) detail?.load()
    }

    fun back() {
        if (detail?.back() == false) detail = null
    }

    private fun deny() {
        generation++
        detail = null
        entries = emptyList()
        next = null
        started = false
        loading = false
        notice = null
        error = R.string.requests_denied
    }
    val filterScroll = ScrollState(0)
    var listState by mutableStateOf(LazyListState()); private set
    var filter by mutableStateOf(DictionaryFilter.All); private set
    var entries by mutableStateOf(emptyList<DictionarySummary>()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    var searchOpen by mutableStateOf(false)
    var query by mutableStateOf("")
    private var search = ""
    private var generation = 0
    private var next: JSONObject? = null
    var started by mutableStateOf(false); private set

    fun closeSearch() {
        searchOpen = false
        query = ""
        submit("")
    }

    fun submit(value: String) {
        if (search == value.trim()) return
        search = value.trim()
        refresh()
    }

    fun select(value: DictionaryFilter) {
        if (filter == value) return
        filter = value
        search = query.trim()
        refresh()
    }

    fun refresh() {
        detail?.let { it.reload(); return }
        generation++
        started = false
        loading = false
        next = null
        entries = emptyList()
        listState = LazyListState()
        loadMore()
    }

    fun loadMore() {
        if (loading || (started && next == null)) return
        val request = generation
        loading = true
        error = null
        call("QUERY", "/api/dictionary/directory", JSONObject().put("filter", filter.wire).put("search", search).put("after", next))
            .addOnCompleteListener { task ->
                if (request != generation) return@addOnCompleteListener
                loading = false
                if (!task.isSuccessful) {
                    if ((task.exception as? AdminApiException)?.status in listOf(401, 403)) {
                        deny()
                    } else error = R.string.dict_failed
                    return@addOnCompleteListener
                }
                try {
                    val rows = task.result.getJSONArray("entries")
                    val loaded = (0 until rows.length()).map { index ->
                        val row = rows.getJSONObject(index)
                        DictionarySummary(row.getString("source"), row.getString("id"),
                            row.getString("name"), row.getString("preview"), when (row.getString("state")) {
                                "published" -> R.string.dict_published
                                "creation" -> R.string.dict_creation
                                "edits" -> R.string.dict_edits
                                "retired" -> R.string.dict_retired_term
                                else -> throw org.json.JSONException("Unknown dictionary state")
                            })
                    }
                    next = task.result.optJSONObject("next")
                    entries = (entries + loaded).distinctBy { it.key }
                    started = true
                } catch (_: org.json.JSONException) {
                    error = R.string.dict_failed
                }
            }
    }
}

internal data class DictionaryItem(val id: String, val name: String, val definition: String,
    val revision: String?, val version: String?, val ownId: String?, val date: Long?) {
    constructor(row: JSONObject) : this(row.getString("id"), row.getString("name"), row.getString("definition"),
        row.stringOrNull("current_revision_id"), row.stringOrNull("version"), row.stringOrNull("own_id"),
        listOf("updated_at", "published_at", "retired_at").firstOrNull { !row.isNull(it) }?.let(row::getLong))
}

private fun JSONObject.stringOrNull(key: String) = if (isNull(key)) null else getString(key)

internal class DictionaryDetail(
    val row: DictionarySummary?,
    private val call: (String, String, JSONObject) -> Task<JSONObject>,
    private val finish: (Int) -> Unit,
) {
    var entry by mutableStateOf<DictionaryItem?>(null); private set
    var items by mutableStateOf(emptyList<DictionaryItem>()); private set
    var history by mutableStateOf(false); private set
    var editing by mutableStateOf(row == null); private set
    var name by mutableStateOf("")
    var definition by mutableStateOf("")
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<Int?>(null); private set
    private var command by mutableStateOf<JSONObject?>(null)
    private var next by mutableStateOf<JSONObject?>(null)
    val more get() = next != null
    val retrying get() = command != null
    private var publishAfterSave by mutableStateOf(false)
    val needsApproval get() = publishAfterSave || !editing
    private val saved get() = editing && command?.optString("kind") == "approve"
    private var generation = 0

    fun back(): Boolean {
        if (busy && retrying) return true
        if (retrying) {
            if (publishAfterSave) finish(if (saved) R.string.dict_saved_unknown else R.string.dict_unconfirmed)
            return false
        }
        if (editing && row != null) { editing = false; error = null }
        else if (history) { history = false; reload() }
        else { generation++; return false }
        return true
    }

    fun showHistory() {
        history = true
        reload()
    }

    fun reload() {
        if (editing || retrying) return
        next = null
        items = emptyList()
        entry = null
        load()
    }

    fun load() {
        val target = row ?: return
        val request = ++generation
        busy = true
        error = null
        val body = JSONObject().put("source", if (history) "history" else target.source)
            .put("id", target.id).put("after", next)
        call("QUERY", "/api/dictionary/detail", body).addOnCompleteListener { task ->
            if (request != generation) return@addOnCompleteListener
            busy = false
            if (!task.isSuccessful) return@addOnCompleteListener fail(task.exception)
            try {
                val json = task.result
                val current = if (history) null else DictionaryItem(json.getJSONObject("entry"))
                if (current != null) {
                    require(current.id == target.id)
                    require(if (target.source == "creation") current.version != null && current.revision == null
                        else current.revision != null && current.version == null)
                    if (next != null && entry != current) return@addOnCompleteListener finish(R.string.dict_conflict)
                }
                val rows = json.getJSONArray("items")
                val loaded = (0 until rows.length()).map { DictionaryItem(rows.getJSONObject(it)) }
                require(history || loaded.all { it.version != null })
                entry = current
                items = items + loaded
                next = json.optJSONObject("next")
            } catch (_: Exception) { error = R.string.dict_failed }
        }
    }

    fun edit(item: DictionaryItem) {
        name = item.name
        definition = item.definition
        editing = true
        error = null
    }

    fun propose(publish: Boolean = false) {
        if (busy || retrying) return
        publishAfterSave = publish
        submit(JSONObject().put("kind", "save")
            .put("term_id", row?.takeIf { it.source == "term" }?.id ?: JSONObject.NULL)
            .put("suggestion_id", entry?.ownId ?: JSONObject.NULL)
            .put("name", name.trim()).put("definition", definition.trim()))
    }

    fun decide(item: DictionaryItem, kind: String) {
        if (item != entry && item !in items) return
        val body = JSONObject().put("kind", kind)
        if (kind == "retire") body.put("term_id", item.id)
        else body.put("suggestion_id", item.id).put("suggestion_version", item.version)
        if (kind != "reject") body.put("current_revision_id", entry?.revision ?: JSONObject.NULL)
        submit(body)
    }

    fun retry() { command?.let(::submit) }

    private fun submit(body: JSONObject) {
        if (busy || (retrying && command !== body)) return
        if (!retrying) body.put("id", UUID.randomUUID().toString())
        command = body
        busy = true
        error = null
        call("POST", "/api/dictionary/commands", body).addOnCompleteListener { task ->
            busy = false
            if (!task.isSuccessful) return@addOnCompleteListener fail(task.exception)
            val receipt = task.result
            if (receipt.optString("id") != body.getString("id")) return@addOnCompleteListener fail(null)
            when (receipt.optString("result")) {
                "accepted" -> {
                    if (!publishAfterSave || body.getString("kind") != "save")
                        return@addOnCompleteListener finish(R.string.dict_done)
                    // A save's command ID is the suggestion version, even when replacing an older proposal.
                    val id = receipt.stringOrNull("suggestion_id") ?: return@addOnCompleteListener fail(null)
                    command = null
                    submit(JSONObject().put("kind", "approve").put("suggestion_id", id)
                        .put("suggestion_version", body.getString("id"))
                        .put("current_revision_id", entry?.revision ?: JSONObject.NULL))
                }
                "forbidden" -> finish(R.string.requests_denied)
                "rate_limited" -> if (saved) finish(R.string.dict_saved_rate)
                    else { command = null; error = R.string.dict_rate }
                "suggestion_conflict", "revision_conflict", "term_not_found" -> finish(R.string.dict_conflict)
                else -> fail(null)
            }
        }
    }

    private fun fail(exception: Exception?) {
        when ((exception as? AdminApiException)?.status) {
            401, 403 -> finish(R.string.requests_denied)
            404, 409 -> finish(R.string.dict_conflict)
            400, 413 -> if (saved) finish(R.string.dict_saved_failed)
                else { command = null; error = R.string.dict_invalid }
            else -> error = when {
                saved -> R.string.dict_saved_unknown
                retrying -> R.string.dict_unconfirmed
                else -> R.string.dict_failed
            }
        }
    }
}
