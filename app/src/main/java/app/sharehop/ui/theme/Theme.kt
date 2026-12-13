package app.sharehop.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import app.sharehop.data.settings.ThemeMode

private val Light = lightColorScheme(
    primary = Color(0xFF0F5C63), onPrimary = Color.White, primaryContainer = Color(0xFFB8EBF0), onPrimaryContainer = Color(0xFF001F23),
    secondary = Color(0xFF4A6366), tertiary = Color(0xFF8A5100), background = Color(0xFFF7FAFA), surface = Color(0xFFF7FAFA),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF9CCFD5), onPrimary = Color(0xFF00363B), primaryContainer = Color(0xFF004F55), onPrimaryContainer = Color(0xFFB8EBF0),
    secondary = Color(0xFFB1CBCE), tertiary = Color(0xFFFFB86B), background = Color(0xFF0E1415), surface = Color(0xFF0E1415),
)

@Composable
fun ShareHopTheme(mode: ThemeMode = ThemeMode.SYSTEM, dynamicColor: Boolean = true, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    val ctx = LocalContext.current
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
