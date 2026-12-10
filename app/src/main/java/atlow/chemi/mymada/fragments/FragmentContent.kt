package atlow.chemi.mymada.fragments

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment

/** Caller-owned stable ID preserves the Compose saved-state registry key. */
internal fun Fragment.fragmentContent(id: Int, content: @Composable () -> Unit) = ComposeView(requireContext()).apply {
    this.id = id
    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    setContent(content)
}
