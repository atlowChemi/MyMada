package atlow.chemi.mymada.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.text.BoringLayout
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.TextView
import androidx.annotation.StyleRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.ContextThemeWrapper
import atlow.chemi.mymada.R

/** Call after showing: target35 includes system bars in AppCompat's h720dp qualifier. */
internal fun AlertDialog.restoreNativeActionMinimumHeight(
    source: Context = context,
    @StyleRes theme: Int = R.style.AlertDialogStyle,
    fallback: Int = getButton(AlertDialog.BUTTON_POSITIVE)?.minHeight ?: 0,
) {
    if (Build.VERSION.SDK_INT < 35) return
    val metrics = source.getSystemService(WindowManager::class.java).currentWindowMetrics
    val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    val legacy = Configuration(source.resources.configuration).apply {
        screenHeightDp = ((metrics.bounds.height() - bars.top - bars.bottom) /
            source.resources.displayMetrics.density).toInt()
    }
    val attributes = ContextThemeWrapper(source.createConfigurationContext(legacy), theme)
        .obtainStyledAttributes(null, intArrayOf(android.R.attr.minHeight),
            androidx.appcompat.R.attr.buttonBarButtonStyle, 0)
    val minimum = attributes.getDimensionPixelSize(0, fallback)
    attributes.recycle()
    for (which in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
        getButton(which)?.apply {
            minHeight = minimum
            minimumHeight = minimum
        }
    }
}

/** Preserve target29 title/action line boxes, including wrapped and Hebrew fallback. */
internal fun TextView.restoreNativeDialogLineSpacing() {
    if (Build.VERSION.SDK_INT >= 35) setLocalePreferredLineHeightForMinimumUsed(false)
    if (Build.VERSION.SDK_INT >= 33) {
        fun updateSpacing() = setFallbackLineSpacing(BoringLayout.isBoring(text, paint) == null || lineCount > 1)
        updateSpacing()
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateSpacing() }
    }
}
