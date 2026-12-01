package de.archivegate.ui.theme

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import de.archivegate.data.settings.Appearance

/*
 * Gemeinsame CI mit Traum Tagebuch und Social Recipe: neutrale, warme Flächen, das Blau von
 * Traum Tagebuch als Akzent und ein Indigo als zweiter Akzent. Bewusst KEINE dynamischen
 * Systemfarben (Material You) – die App soll wie die anderen Apps aussehen.
 */

private val LightColors = lightColorScheme(
    primary = Color(0xFF385CA9),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD8E2FF),
    onPrimaryContainer = Color(0xFF001A43),
    secondary = Color(0xFF5B5D72),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0E0FF),
    onSecondaryContainer = Color(0xFF181A2C),
    tertiary = Color(0xFF4D5C92),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDDE1FF),
    onTertiaryContainer = Color(0xFF04174B),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFAF8F4),
    onBackground = Color(0xFF1C1B19),
    surface = Color(0xFFFAF8F4),
    onSurface = Color(0xFF1C1B19),
    surfaceVariant = Color(0xFFECE8E1),
    onSurfaceVariant = Color(0xFF4A4741),
    outline = Color(0xFF7B776F),
    outlineVariant = Color(0xFFD6D1C8),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F2EC),
    surfaceContainer = Color(0xFFF0EDE6),
    surfaceContainerHigh = Color(0xFFEAE6DF),
    surfaceContainerHighest = Color(0xFFE4E0D8),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB0C6FF),
    onPrimary = Color(0xFF002D6F),
    primaryContainer = Color(0xFF1B438E),
    onPrimaryContainer = Color(0xFFD8E2FF),
    secondary = Color(0xFFC4C4E0),
    onSecondary = Color(0xFF2D2E44),
    secondaryContainer = Color(0xFF44445B),
    onSecondaryContainer = Color(0xFFE0E0FF),
    tertiary = Color(0xFFB6C4FF),
    onTertiary = Color(0xFF1E2D61),
    tertiaryContainer = Color(0xFF354479),
    onTertiaryContainer = Color(0xFFDDE1FF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF131412),
    onBackground = Color(0xFFE5E2DD),
    surface = Color(0xFF131412),
    onSurface = Color(0xFFE5E2DD),
    surfaceVariant = Color(0xFF47463F),
    onSurfaceVariant = Color(0xFFC9C5BD),
    outline = Color(0xFF938F88),
    outlineVariant = Color(0xFF47463F),
    surfaceContainerLowest = Color(0xFF0E0F0D),
    surfaceContainerLow = Color(0xFF1B1C1A),
    surfaceContainer = Color(0xFF1F201E),
    surfaceContainerHigh = Color(0xFF2A2A28),
    surfaceContainerHighest = Color(0xFF353533),
)

/** Weiche, einheitliche Rundungen: Chips/Felder klein, Karten mittel/groß, Sheets/Dialoge sehr groß. */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val Base = Typography()

/** System-Sans; Überschriften etwas kräftiger und enger, Fließtext mit ruhigem Zeilenabstand. */
private val AppTypography = Typography(
    displayLarge = Base.displayLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    displayMedium = Base.displayMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
    displaySmall = Base.displaySmall.copy(fontWeight = FontWeight.SemiBold),
    headlineLarge = Base.headlineLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
    headlineMedium = Base.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = Base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    bodyLarge = Base.bodyLarge.copy(lineHeight = 26.sp),
    bodyMedium = Base.bodyMedium.copy(lineHeight = 22.sp),
    bodySmall = Base.bodySmall,
    labelLarge = Base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    labelMedium = Base.labelMedium,
    labelSmall = Base.labelSmall,
)

/** Semantische Statusfarben (Netzwerkstufe, Domain-Status), abgestimmt auf die CI-Palette. */
@Immutable
data class StatusColors(
    val ok: Color,
    val warn: Color,
    val bad: Color,
    val neutral: Color,
    /** Tor: Violett, klar unterscheidbar vom Blau der Akzentfarbe. */
    val tor: Color,
)

private val LightStatus = StatusColors(
    ok = Color(0xFF2E6B3A), warn = Color(0xFF7A5900), bad = Color(0xFFBA1A1A),
    neutral = Color(0xFF4A4741), tor = Color(0xFF6B4FA0),
)
private val DarkStatus = StatusColors(
    ok = Color(0xFF8DD69A), warn = Color(0xFFE9C46A), bad = Color(0xFFFFB4AB),
    neutral = Color(0xFFC9C5BD), tor = Color(0xFFD0BCFF),
)

val LocalStatusColors = staticCompositionLocalOf { DarkStatus }

/** Ob die App für [appearance] dunkel erscheint ([Appearance.SYSTEM] folgt dem Gerät). */
@Composable
fun isAppInDarkTheme(appearance: Appearance): Boolean = when (appearance) {
    Appearance.LIGHT -> false
    Appearance.DARK -> true
    Appearance.SYSTEM -> isSystemInDarkTheme()
}

@Composable
fun ArchiveGateTheme(
    appearance: Appearance = Appearance.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = isAppInDarkTheme(appearance)

    // Symbole von Status- und Navigationsleiste folgen dem Erscheinungsbild der App, nicht nur dem System.
    val view = LocalView.current
    if (!LocalInspectionMode.current) {
        SideEffect {
            var ctx = view.context
            while (ctx is ContextWrapper && ctx !is Activity) ctx = ctx.baseContext
            (ctx as? Activity)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }

    CompositionLocalProvider(LocalStatusColors provides if (dark) DarkStatus else LightStatus) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            shapes = AppShapes,
            typography = AppTypography,
            content = content,
        )
    }
}
