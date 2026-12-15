package dev.mymada.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily

/** Shared Latin/Hebrew family; keep Material's sizes, weights and line heights. */
val AppFont = FontFamily(Font(R.font.opensans_hebrew))

val AppTypography = Typography().let {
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
