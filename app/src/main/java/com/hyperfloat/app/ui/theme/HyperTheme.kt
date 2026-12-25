package com.hyperfloat.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val HyperBlue = Color(0xFF0D84FF)
val HyperBlueSoft = Color(0x260D84FF)
val HyperGreen = Color(0xFF30D158)
val HyperOrange = Color(0xFFFF9F0A)
val HyperRed = Color(0xFFFF453A)

private val HyperDarkColors = darkColorScheme(
    primary = HyperBlue,
    onPrimary = Color.White,
    secondary = Color(0xFF5E9EFF),
    background = Color(0xFF0B0C10),
    surface = Color(0xFF161820),
    surfaceVariant = Color(0xFF21242F),
    onBackground = Color(0xFFF3F5FA),
    onSurface = Color(0xFFF3F5FA),
    onSurfaceVariant = Color(0xFF9BA2B2)
)

private val HyperLightColors = lightColorScheme(
    primary = HyperBlue,
    onPrimary = Color.White,
    secondary = Color(0xFF0066D6),
    background = Color(0xFFF3F5FA),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE9EEF7),
    onBackground = Color(0xFF14171F),
    onSurface = Color(0xFF14171F),
    onSurfaceVariant = Color(0xFF5F6878)
)

@Composable
fun HyperFloatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) HyperDarkColors else HyperLightColors,
        content = content
    )
}
