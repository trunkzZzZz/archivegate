package de.archivegate.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF00315F),
    secondary = Color(0xFFB8C7DA),
    tertiary = Color(0xFFD7BDE4),
    background = Color(0xFF111318),
    surface = Color(0xFF111318),
    surfaceContainer = Color(0xFF1D2024),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF2B5FA8),
    secondary = Color(0xFF545F70),
    tertiary = Color(0xFF6E5676),
)

/** Semantische Statusfarben, unabhängig vom (ggf. dynamischen) Farbschema. */
@Immutable
data class StatusColors(
    val ok: Color,
    val warn: Color,
    val bad: Color,
    val neutral: Color,
    val tor: Color,
)

private val DarkStatus = StatusColors(
    ok = Color(0xFF6DD58C), warn = Color(0xFFF2C94C), bad = Color(0xFFFF8A80),
    neutral = Color(0xFF9AA0A6), tor = Color(0xFFC58AF9),
)
private val LightStatus = StatusColors(
    ok = Color(0xFF1E7B34), warn = Color(0xFF8A6100), bad = Color(0xFFB3261E),
    neutral = Color(0xFF5F6368), tor = Color(0xFF7B1FA2),
)

val LocalStatusColors = staticCompositionLocalOf { DarkStatus }

@Composable
fun ArchiveGateTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalStatusColors provides if (darkTheme) DarkStatus else LightStatus,
    ) {
        MaterialTheme(colorScheme = colorScheme, typography = Typography(), content = content)
    }
}
