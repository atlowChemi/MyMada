package atlow.chemi.mymada.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import atlow.chemi.mymada.R
import org.junit.Assert.assertEquals
import org.junit.Test

class AppTypographyTest {
    @Test fun everyMaterialRoleUsesTheBundledFamilyWithoutChangingItsScale() {
        fun roles(type: Typography) = listOf(type.displayLarge, type.displayMedium, type.displaySmall,
            type.headlineLarge, type.headlineMedium, type.headlineSmall,
            type.titleLarge, type.titleMedium, type.titleSmall,
            type.bodyLarge, type.bodyMedium, type.bodySmall,
            type.labelLarge, type.labelMedium, type.labelSmall)
        val expected = FontFamily(Font(R.font.opensans_hebrew))
        for ((actual, original) in roles(AppTypography).zip(roles(Typography()))) {
            assertEquals(expected, actual.fontFamily)
            assertEquals(original.fontSize, actual.fontSize)
            assertEquals(original.fontWeight, actual.fontWeight)
            assertEquals(original.lineHeight, actual.lineHeight)
            assertEquals(original.letterSpacing, actual.letterSpacing)
        }
    }
}
