package atlow.chemi.mymada.fragments

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment

/** Preserve the caller's saved-state registry key, including intentionally anonymous hosts. */
internal fun Fragment.fragmentContent(id: Int = View.NO_ID, content: @Composable () -> Unit) = ComposeView(requireContext()).apply {
    this.id = id
    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    setContent(content)
}
