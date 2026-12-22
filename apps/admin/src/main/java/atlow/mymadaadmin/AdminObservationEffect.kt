package atlow.mymadaadmin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import java.io.Closeable

@Composable
internal fun AdminObservationEffect(store: Any, authorized: Boolean, start: () -> Unit, observe: () -> Closeable) {
    if (!authorized) return
    LaunchedEffect(store) { start() }
    LifecycleStartEffect(store) {
        val connection = observe()
        onStopOrDispose { connection.close() }
    }
}
