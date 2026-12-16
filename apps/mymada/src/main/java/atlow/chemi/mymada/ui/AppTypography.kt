package atlow.chemi.mymada.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/** One family for app-owned text; retain Material's sizes, weights and line heights. */
internal val AppFont = dev.mymada.ui.AppFont
internal val AppTypography = dev.mymada.ui.AppTypography
@Composable
internal fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(typography = AppTypography, content = content)
}
