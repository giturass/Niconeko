package io.ericlee.niconeko.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.ericlee.niconeko.data.AppSettings
import io.ericlee.niconeko.data.ThemeMode

private val LightColors = lightColorScheme(
    primary = Color(0xFF6950A1), onPrimary = Color.White,
    primaryContainer = Color(0xFFEBDDFF), onPrimaryContainer = Color(0xFF281348),
    secondary = Color(0xFF655B71), secondaryContainer = Color(0xFFEBDDF6),
    tertiary = Color(0xFF895020), tertiaryContainer = Color(0xFFFFDCC3),
    onTertiaryContainer = Color(0xFF301400),
    background = Color(0xFFFDF7FF), surface = Color(0xFFFDF7FF),
    surfaceContainer = Color(0xFFF1EAF5), surfaceContainerLow = Color(0xFFF7F1FA),
    surfaceContainerHigh = Color(0xFFEBE4EF), onSurface = Color(0xFF1D1A21),
    onSurfaceVariant = Color(0xFF4B4553), outlineVariant = Color(0xFFCEC5D5),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFD3BBFF), primaryContainer = Color(0xFF503787),
    onPrimaryContainer = Color(0xFFEBDDFF), secondaryContainer = Color(0xFF4D4359),
    tertiary = Color(0xFFFFB77C), tertiaryContainer = Color(0xFF6D3910),
    onTertiaryContainer = Color(0xFFFFDCC3),
    background = Color(0xFF151218), surface = Color(0xFF151218),
    surfaceContainer = Color(0xFF221E27), surfaceContainerLow = Color(0xFF1D1921),
    surfaceContainerHigh = Color(0xFF2C2832),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NicoTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val context = LocalContext.current
    val colors = if (settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) DarkColors else LightColors
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp),
            extraLarge = RoundedCornerShape(36.dp),
        ),
        content = content,
    )
}
