package atlow.chemi.mymada.settings

import android.content.SharedPreferences
import android.view.MenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LifecycleResumeEffect

/** Observe only while resumed; refresh on return after changes made while paused. */
@Composable
internal fun DetectionStateEffect(
    preferences: SharedPreferences,
    item: MenuItem? = null,
    onChange: (Boolean) -> Unit,
) {
    val update by rememberUpdatedState(onChange)
    LifecycleResumeEffect(preferences, item) {
        fun refresh() {
            val enabled = preferences.getBoolean("Mapp", false)
            item?.let { DetectionControls.render(it, enabled) }
            update(enabled)
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "Mapp" || key == null) refresh()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        refresh()
        onPauseOrDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}
