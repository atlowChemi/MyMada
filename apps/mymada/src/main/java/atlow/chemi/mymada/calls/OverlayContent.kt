package atlow.chemi.mymada.calls

import android.content.Context
import android.view.View
import androidx.appcompat.widget.AppCompatImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import atlow.chemi.mymada.R

/** A service window pair owns one composition lifetime, independently of activities. */
internal class OverlayComposition : SavedStateRegistryOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val controller = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = controller.savedStateRegistry
    init {
        controller.performAttach()
        controller.performRestore(null)
        lifecycle.currentState = Lifecycle.State.RESUMED
    }
    fun view(context: Context, id: Int, content: @Composable () -> Unit) = ComposeView(context).apply {
        this.id = id
        setViewTreeLifecycleOwner(this@OverlayComposition)
        setViewTreeSavedStateRegistryOwner(this@OverlayComposition)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { content() } }
    }
    fun close() { lifecycle.currentState = Lifecycle.State.DESTROYED }
}

@Composable
internal fun OverlayContent(expanded: Boolean, expand: () -> Unit, collapse: () -> Unit,
    close: () -> Unit, open: () -> Unit, drag: (View) -> Unit) {
    if (expanded) {
        Row(Modifier.background(Color.White).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OverlayIcon(R.id.open_activity_button, R.drawable.ic_edit, Modifier.size(44.dp), R.string.button_a, open)
            OverlayIcon(R.id.close_expanded_view, R.drawable.ic_close_black_24dp, Modifier.size(44.dp),
                android.R.string.cancel, collapse)
            OverlayIcon(R.id.floating_widget_image_view, R.drawable.siren_head, Modifier.size(70.dp),
                R.string.app_name, expand, drag)
        }
    } else {
        Box(Modifier.padding(top = 8.dp)) {
            OverlayIcon(R.id.collapse_view, R.drawable.siren_head, Modifier.size(70.dp),
                R.string.app_name, expand, drag)
            OverlayIcon(R.id.close_floating_view, R.drawable.ic_close,
                Modifier.padding(start = 50.dp).size(24.dp), android.R.string.cancel, close,
                background = R.drawable.circle_shape)
        }
    }
}

@Composable
internal fun OverlayRemoval(size: Int) {
    OverlayIcon(R.id.remove_img, R.drawable.ic_close, Modifier.size(size.dp), android.R.string.cancel,
        background = R.drawable.white_circle_shape, padding = 10)
}

@Composable
private fun OverlayIcon(id: Int, image: Int, modifier: Modifier, label: Int,
    click: (() -> Unit)? = null, drag: ((View) -> Unit)? = null, background: Int = 0, padding: Int = 0) {
    AndroidView(factory = { context ->
        AppCompatImageView(context).apply {
            this.id = id
            setImageResource(image)
            if (background != 0) setBackgroundResource(background)
            val inset = (padding * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
            contentDescription = context.getString(label)
            if (click != null) setOnClickListener { click() }
            drag?.invoke(this)
        }
    }, modifier = modifier)
}
