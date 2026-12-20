package atlow.chemi.mymada.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.fragment.app.Fragment
import atlow.chemi.mymada.R
import atlow.chemi.mymada.documents.DocumentKind
import atlow.chemi.mymada.documents.DocumentsScreen

/** Keep the existing drawer routes and restored Fragment identity. */
class BlsProtocoles : Fragment() {
    private var current by mutableIntStateOf(0)
    internal val document get() = DocumentKind.entries[current]
    internal var onDocumentChanged: ((DocumentKind) -> Unit)? = null

    fun setCurrentPage(type: Int) {
        require(type in DocumentKind.entries.indices)
        if (type == current) return
        current = type
        // The drawer reuses this fragment between documents without another resume.
        onDocumentChanged?.invoke(document)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = savedInstanceState?.getInt("document", current) ?: current
        requireActivity().setTitle(R.string.button_p)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("document", current)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        fragmentContent(R.id.compose_documents) { key(current) { DocumentsScreen(document) } }
}
