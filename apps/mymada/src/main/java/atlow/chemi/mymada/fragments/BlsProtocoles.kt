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
import atlow.chemi.mymada.tools.Tool
import atlow.chemi.mymada.tools.ToolAnalytics
import atlow.chemi.mymada.tools.Usage

/** Keep the existing drawer routes and restored Fragment identity. */
class BlsProtocoles : Fragment() {
    private var current by mutableIntStateOf(0)
    internal var pendingOpen = false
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
        pendingOpen = savedInstanceState?.getBoolean("pendingOpen") ?: pendingOpen
        requireActivity().setTitle(R.string.button_p)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("document", current)
        outState.putBoolean("pendingOpen", pendingOpen)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        fragmentContent(R.id.compose_documents) {
            key(current) {
                DocumentsScreen(document, onReady = {
                    if (pendingOpen) {
                        pendingOpen = false
                        ToolAnalytics.used(requireContext(), Tool.PROTOCOLS, Usage.OPEN)
                    }
                })
            }
        }
}
