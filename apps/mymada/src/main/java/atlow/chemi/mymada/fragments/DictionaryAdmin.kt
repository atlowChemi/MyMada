package atlow.chemi.mymada.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import atlow.chemi.mymada.R
import atlow.chemi.mymada.dictionary.DictionaryModel
import atlow.chemi.mymada.dictionary.DictionaryScreen

/** Preserve the Tools destination and published toolbar; Compose owns the content and dialog state. */
class DictionaryAdmin : Fragment() {
    private val model get() = ViewModelProvider(this, object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
            DictionaryModel(atlow.chemi.mymada.dictionary.SyncDictionarySource(requireActivity().application)) as T
    })[DictionaryModel::class.java]
    // Null means the toolbar is collapsed; an empty query is still editing.
    internal var query by mutableStateOf<String?>(null)
    private var addRequest by mutableStateOf(0)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        query = savedInstanceState?.getString("dictionaryQuery")
        setHasOptionsMenu(true)
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        fragmentContent(R.id.dictionary_word_list) { DictionaryScreen(model, query.orEmpty(), addRequest) }
    override fun onStart() {
        super.onStart()
        requireActivity().setTitle(R.string.button_dict)
        model.start()
    }
    override fun onStop() { model.stop(); super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("dictionaryQuery", query)
        super.onSaveInstanceState(outState)
    }
    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.search_menu, menu)
    }
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.app_bar_search) { query = ""; return true }
        if (item.itemId == R.id.app_bar_word_add) { addRequest++; return true }
        return super.onOptionsItemSelected(item)
    }
}
