package atlow.chemi.mymada.ui

import androidx.compose.material3.Typography
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import atlow.chemi.mymada.R

/** One family for app-owned text; retain Material's sizes, weights and line heights. */
internal val AppFont = FontFamily(Font(R.font.opensans_hebrew))
@Composable
internal fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(typography = AppTypography, content = content)
}

// Material3 1.4 has no default-font-family constructor; keep the role mapping here.
internal val AppTypography = Typography().let {
    it.copy(
        displayLarge = it.displayLarge.copy(fontFamily = AppFont),
        displayMedium = it.displayMedium.copy(fontFamily = AppFont),
        displaySmall = it.displaySmall.copy(fontFamily = AppFont),
        headlineLarge = it.headlineLarge.copy(fontFamily = AppFont),
        headlineMedium = it.headlineMedium.copy(fontFamily = AppFont),
        headlineSmall = it.headlineSmall.copy(fontFamily = AppFont),
        titleLarge = it.titleLarge.copy(fontFamily = AppFont),
        titleMedium = it.titleMedium.copy(fontFamily = AppFont),
        titleSmall = it.titleSmall.copy(fontFamily = AppFont),
        bodyLarge = it.bodyLarge.copy(fontFamily = AppFont),
        bodyMedium = it.bodyMedium.copy(fontFamily = AppFont),
        bodySmall = it.bodySmall.copy(fontFamily = AppFont),
        labelLarge = it.labelLarge.copy(fontFamily = AppFont),
        labelMedium = it.labelMedium.copy(fontFamily = AppFont),
        labelSmall = it.labelSmall.copy(fontFamily = AppFont),
    )
}
