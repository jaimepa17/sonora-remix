package io.github.jaimepa17.sonoraremix.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

enum class BrandTheme(val label: String, val previewHex: Long) {
    OBSIDIAN_CORAL("Obsidian Coral", 0xFFFF5C77),
    HIFI_AMBER("Ámbar Hi-Fi", 0xFFF59E0B),
    STUDIO_CYAN("Cian Estudio", 0xFF2DD4BF),
    MONOCHROME("Monocromo", 0xFFF4F4F5),
}

private fun darkSchemeFor(brand: BrandTheme): ColorScheme {
    val (primary, onPrimary, container, secondary) = when (brand) {
        BrandTheme.OBSIDIAN_CORAL -> listOf(CoralPrimary, Color(0xFF1A050A), CoralContainer, CoralSecondary)
        BrandTheme.HIFI_AMBER -> listOf(AmberPrimary, Color(0xFF1A0F00), AmberContainer, AmberSecondary)
        BrandTheme.STUDIO_CYAN -> listOf(CyanPrimary, Color(0xFF021A17), CyanContainer, CyanSecondary)
        BrandTheme.MONOCHROME -> listOf(MonoPrimary, ObsidianBackground, MonoContainer, MonoSecondary)
    }
    return darkColorScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = container,
        onPrimaryContainer = ObsidianOnDark,
        secondary = secondary,
        onSecondary = ObsidianBackground,
        secondaryContainer = ObsidianSurfaceHigh,
        onSecondaryContainer = ObsidianOnDark,
        background = ObsidianBackground,
        onBackground = ObsidianOnDark,
        surface = ObsidianSurface,
        onSurface = ObsidianOnDark,
        surfaceVariant = ObsidianSurfaceContainer,
        onSurfaceVariant = ObsidianOnMutedDark,
        surfaceContainerLow = ObsidianSurface,
        surfaceContainer = ObsidianSurfaceContainer,
        surfaceContainerHigh = ObsidianSurfaceHigh,
        surfaceContainerHighest = ObsidianSurfaceHigh,
        outline = ObsidianOutlineDark,
    )
}

private fun lightSchemeFor(brand: BrandTheme): ColorScheme {
    val (primary, secondary) = when (brand) {
        BrandTheme.OBSIDIAN_CORAL -> CoralLightPrimary to CoralPrimary
        BrandTheme.HIFI_AMBER -> AmberLightPrimary to AmberPrimary
        BrandTheme.STUDIO_CYAN -> CyanLightPrimary to CyanPrimary
        BrandTheme.MONOCHROME -> MonoLightPrimary to MonoSecondary
    }
    return lightColorScheme(
        primary = primary,
        onPrimary = Color.White,
        primaryContainer = CrispSurfaceContainerLight,
        onPrimaryContainer = primary,
        secondary = secondary,
        onSecondary = Color.White,
        background = CrispBackgroundLight,
        onBackground = CrispOnLight,
        surface = CrispSurfaceLight,
        onSurface = CrispOnLight,
        surfaceVariant = CrispSurfaceContainerLight,
        onSurfaceVariant = CrispOnMutedLight,
        surfaceContainerLow = CrispSurfaceLight,
        surfaceContainer = CrispSurfaceContainerLight,
        surfaceContainerHigh = Color(0xFFE7E7EE),
        surfaceContainerHighest = Color(0xFFDDDDE6),
    )
}

@Composable
fun SonoraRemixTheme(
    brandTheme: BrandTheme = BrandTheme.OBSIDIAN_CORAL,
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> darkSchemeFor(brandTheme)
        else -> lightSchemeFor(brandTheme)
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SonoraTypography,
        content = content,
    )
}
