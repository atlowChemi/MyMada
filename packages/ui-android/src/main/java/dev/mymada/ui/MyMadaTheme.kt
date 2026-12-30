package dev.mymada.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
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

data class AppAccents(val action: Color, val highlight: Color, val selected: Color, val heroIcon: Color, val onHeroIcon: Color,
    val success: Color, val onSuccess: Color)

private fun lightAccents(action: Color, highlight: Color, selected: Color, heroIcon: Color, onHeroIcon: Color) =
    AppAccents(action, highlight, selected, heroIcon, onHeroIcon, Color(0xFFD9F3E8), Color(0xFF12614D))

private fun darkAccents(action: Color, highlight: Color, selected: Color, heroIcon: Color, onHeroIcon: Color) =
    AppAccents(action, highlight, selected, heroIcon, onHeroIcon, Color(0xFF153E35), Color(0xFFA4EBD0))

val LocalAppAccents = staticCompositionLocalOf { AppBrand.Responder.lightAccents }

enum class AppBrand(internal val light: ColorScheme, internal val dark: ColorScheme,
    internal val lightAccents: AppAccents, internal val darkAccents: AppAccents) {
    Responder(
        lightAccents = lightAccents(Color(0xFF293A99), Color(0xFF4357BB), Color(0xFFCEDBFF), Color(0xFFFFDAE4), Color(0xFF901838)),
        darkAccents = darkAccents(Color(0xFF3247AF), Color(0xFF485ED0), Color(0xFF384E89), Color(0xFFFFC4D7), Color(0xFF7B0027)),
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
        lightAccents = lightAccents(Color(0xFF9D1422), Color(0xFFBF1616), Color(0xFFFFC8C2), Color(0xFFFFF1DF), Color(0xFF9D1422)),
        darkAccents = darkAccents(Color(0xFF871829), Color(0xFFAC2832), Color(0xFF78313A), Color(0xFFFFDFCA), Color(0xFF7A1022)),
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

enum class AppAppearance(val label: Int, val icon: Int) {
    Light(R.string.appearance_light, R.drawable.appearance_sun),
    System(R.string.appearance_system, R.drawable.appearance_device),
    Dark(R.string.appearance_dark, R.drawable.appearance_moon);

    @Composable
    fun isDark() = when (this) {
        System -> isSystemInDarkTheme()
        Light -> false
        Dark -> true
    }
}

/** Inherit the host's locale direction, font scale and Material touch target enforcement. */
@Composable
fun MyMadaTheme(
    brand: AppBrand,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAppAccents provides if (darkTheme) brand.darkAccents else brand.lightAccents) {
        MaterialTheme(
            colorScheme = if (darkTheme) brand.dark else brand.light,
            typography = AppTypography,
            shapes = appShapes,
            content = content,
        )
    }
}
