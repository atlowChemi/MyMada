package dev.mymada.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class MyMadaThemeTest {
    @Test fun contrastAcrossBrandsAndModes() {
        for (brand in AppBrand.entries) {
            for (scheme in listOf(brand.light, brand.dark)) with(scheme) {
                fun contrast(ink: Color, paper: Color, minimum: Double = 4.5) {
                    val a = ink.luminance()
                    val b = paper.luminance()
                    val ratio = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
                    assertTrue("$brand: $ink on $paper = $ratio, expected ≥$minimum", ratio >= minimum)
                }
                contrast(onPrimary, primary)
                contrast(onSecondary, secondary)
                contrast(onTertiary, tertiary)
                contrast(onError, error)
                contrast(onPrimaryContainer, primaryContainer)
                contrast(onSecondaryContainer, secondaryContainer)
                contrast(onTertiaryContainer, tertiaryContainer)
                contrast(onErrorContainer, errorContainer)
                contrast(inverseOnSurface, inverseSurface)
                contrast(inversePrimary, inverseSurface)
                for (base in listOf(surface, surfaceContainerLowest, surfaceContainerLow,
                    surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)) {
                    contrast(onSurface, base)
                    contrast(onSurfaceVariant, base)
                    contrast(primary, base)
                    contrast(error, base)
                    contrast(outline, base, minimum = 3.0)
                }
            }
        }
    }
}
