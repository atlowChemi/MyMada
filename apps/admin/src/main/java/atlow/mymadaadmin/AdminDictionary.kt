package atlow.mymadaadmin

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import com.google.android.gms.tasks.Task
import org.json.JSONObject

internal enum class DictionaryFilter(val wire: String, val label: Int) {
    All("all", R.string.requests_all),
    Creations("creations", R.string.dict_creations),
    Edits("edits", R.string.dict_edits),
    Retired("retired", R.string.dict_retired),
}

internal data class DictionarySummary(val key: String, val name: String, val preview: String, val badge: Int)

internal class AdminDictionary(private val page: (JSONObject) -> Task<JSONObject>) {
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
        page(JSONObject().put("filter", filter.wire).put("search", search).put("after", next))
            .addOnCompleteListener { task ->
                if (request != generation) return@addOnCompleteListener
                loading = false
                if (!task.isSuccessful) {
                    if ((task.exception as? AdminApiException)?.status in listOf(401, 403)) {
                        entries = emptyList()
                        next = null
                        started = false
                        error = R.string.requests_denied
                    } else error = R.string.dict_failed
                    return@addOnCompleteListener
                }
                try {
                    val rows = task.result.getJSONArray("entries")
                    val loaded = (0 until rows.length()).map { index ->
                        val row = rows.getJSONObject(index)
                        DictionarySummary("${row.getString("source")}:${row.getString("id")}",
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
