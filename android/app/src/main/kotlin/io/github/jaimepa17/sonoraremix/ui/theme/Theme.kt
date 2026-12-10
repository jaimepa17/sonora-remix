package io.github.jaimepa17.sonoraremix.ui.theme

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

private val DarkColorScheme = darkColorScheme(
    primary = SonoraVioletPrimary,
    onPrimary = SonoraBackgroundDark,
    primaryContainer = SonoraVioletContainer,
    onPrimaryContainer = SonoraOnDark,
    secondary = SonoraRoseAccent,
    onSecondary = SonoraBackgroundDark,
    secondaryContainer = SonoraRoseContainer,
    onSecondaryContainer = SonoraOnDark,
    background = SonoraBackgroundDark,
    onBackground = SonoraOnDark,
    surface = SonoraSurfaceDark,
    onSurface = SonoraOnDark,
    surfaceVariant = SonoraSurfaceContainerDark,
    onSurfaceVariant = SonoraOnMutedDark,
    surfaceContainerLow = SonoraSurfaceDark,
    surfaceContainer = SonoraSurfaceContainerDark,
    surfaceContainerHigh = SonoraSurfaceHighDark,
    outline = SonoraOutlineDark,
)

private val LightColorScheme = lightColorScheme(
    primary = SonoraVioletLightPrimary,
    onPrimary = Color.White,
    primaryContainer = SonoraSurfaceContainerLight,
    onPrimaryContainer = SonoraVioletContainer,
    secondary = SonoraRoseLightSecondary,
    onSecondary = Color.White,
    background = SonoraBackgroundLight,
    onBackground = Color(0xFF1A1525),
    surface = SonoraSurfaceLight,
    onSurface = Color(0xFF1A1525),
    surfaceVariant = SonoraSurfaceContainerLight,
    onSurfaceVariant = Color(0xFF544B69),
)

@Composable
fun SonoraRemixTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SonoraTypography,
        content = content,
    )
}
