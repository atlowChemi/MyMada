package dev.mymada.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

object AppSpacing {
    val small = 8.dp
    val medium = 12.dp
    val large = 16.dp
    val extraLarge = 24.dp
    val minimumTarget = 48.dp
}

private val appShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

// Keep elevated Material surfaces in the same palette as the screen and cards.
private fun ColorScheme.withSurfaces(tile: Color, panel: Color) = copy(
    background = surface,
    onBackground = onSurface,
    surfaceVariant = panel,
    surfaceContainerLowest = surface,
    surfaceContainerLow = lerp(surface, tile, 0.5f),
    surfaceContainer = tile,
    surfaceContainerHigh = panel,
    surfaceContainerHighest = lerp(panel, onSurface, 0.05f),
    surfaceDim = lerp(surface, Color.Black, 0.07f),
    surfaceBright = lerp(surface, Color.White, 0.07f),
    outline = onSurfaceVariant,
    surfaceTint = primary,
)

enum class AppBrand(internal val light: ColorScheme, internal val dark: ColorScheme) {
    Responder(
        light = lightColorScheme(
            primary = Color(0xFF354BB0), onPrimary = Color.White,
            primaryContainer = Color(0xFFDCE7FF), onPrimaryContainer = Color(0xFF183D8C),
            secondary = Color(0xFF922747), onSecondary = Color.White,
            secondaryContainer = Color(0xFFFFDEE7), onSecondaryContainer = Color(0xFF922747),
            tertiary = Color(0xFF0C6459), onTertiary = Color.White,
            tertiaryContainer = Color(0xFFDAF2ED), onTertiaryContainer = Color(0xFF0C6459),
            surface = Color(0xFFF8F8FF), onSurface = Color(0xFF191E42),
            onSurfaceVariant = Color(0xFF4B5574), outlineVariant = Color(0xFFC8D0E1),
            inverseSurface = Color(0xFF191E42), inverseOnSurface = Color(0xFFF3F4FF),
            inversePrimary = Color(0xFFB3C6FF),
        ).withSurfaces(tile = Color.White, panel = Color(0xFFECEFFA)),
        dark = darkColorScheme(
            primary = Color(0xFFB3C6FF), onPrimary = Color(0xFF191E42),
            primaryContainer = Color(0xFF233B6B), onPrimaryContainer = Color(0xFFC1D5FF),
            secondary = Color(0xFFFFC9DA), onSecondary = Color(0xFF57263E),
            secondaryContainer = Color(0xFF57263E), onSecondaryContainer = Color(0xFFFFC9DA),
            tertiary = Color(0xFF91EAD5), onTertiary = Color(0xFF123E40),
            tertiaryContainer = Color(0xFF123E40), onTertiaryContainer = Color(0xFF91EAD5),
            surface = Color(0xFF101527), onSurface = Color(0xFFF3F4FF),
            onSurfaceVariant = Color(0xFFC1CAE4), outlineVariant = Color(0xFF3B4661),
            inverseSurface = Color(0xFFF3F4FF), inverseOnSurface = Color(0xFF191E42),
            inversePrimary = Color(0xFF354BB0),
        ).withSurfaces(tile = Color(0xFF1B233C), panel = Color(0xFF1A233D)),
    ),
    Admin(
        light = lightColorScheme(
            primary = Color(0xFFA71923), onPrimary = Color.White,
            primaryContainer = Color(0xFFFFDBD7), onPrimaryContainer = Color(0xFF971829),
            secondary = Color(0xFF844108), onSecondary = Color.White,
            secondaryContainer = Color(0xFFFFE4BD), onSecondaryContainer = Color(0xFF844108),
            tertiary = Color(0xFF663B77), onTertiary = Color.White,
            tertiaryContainer = Color(0xFFEFE2F6), onTertiaryContainer = Color(0xFF663B77),
            surface = Color(0xFFFFF8F6), onSurface = Color(0xFF341D22),
            onSurfaceVariant = Color(0xFF70545A), outlineVariant = Color(0xFFDEC8C7),
            inverseSurface = Color(0xFF341D22), inverseOnSurface = Color(0xFFFFF0ED),
            inversePrimary = Color(0xFFFFACA7),
        ).withSurfaces(tile = Color.White, panel = Color(0xFFFAEAE7)),
        dark = darkColorScheme(
            primary = Color(0xFFFFACA7), onPrimary = Color(0xFF341D22),
            primaryContainer = Color(0xFF59282E), onPrimaryContainer = Color(0xFFFFBAB6),
            secondary = Color(0xFFFFD098), onSecondary = Color(0xFF51351E),
            secondaryContainer = Color(0xFF51351E), onSecondaryContainer = Color(0xFFFFD098),
            tertiary = Color(0xFFE6BEF8), onTertiary = Color(0xFF392943),
            tertiaryContainer = Color(0xFF392943), onTertiaryContainer = Color(0xFFE6BEF8),
            surface = Color(0xFF1C1315), onSurface = Color(0xFFFFF0ED),
            onSurfaceVariant = Color(0xFFDDBFBE), outlineVariant = Color(0xFF604447),
            inverseSurface = Color(0xFFFFF0ED), inverseOnSurface = Color(0xFF341D22),
            inversePrimary = Color(0xFFA71923),
        ).withSurfaces(tile = Color(0xFF302024), panel = Color(0xFF2D1E22)),
    ),
}

/** Inherit the host's locale direction, font scale and Material touch target enforcement. */
@Composable
fun MyMadaTheme(
    brand: AppBrand,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) brand.dark else brand.light,
        typography = AppTypography,
        shapes = appShapes,
        content = content,
    )
}
