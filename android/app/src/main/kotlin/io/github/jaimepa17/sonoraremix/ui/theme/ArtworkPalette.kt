package io.github.jaimepa17.sonoraremix.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * WCAG-checked color surface derived from the active artwork (or the base MaterialTheme when
 * dynamic artwork color is disabled).
 */
data class ArtworkColors(
    val accent: Color,
    val onAccent: Color,
    val backgroundTop: Color,
    val backgroundBottom: Color,
    val surfacePill: Color,
    val onSurface: Color,
    val onSurfaceMuted: Color,
)

object AppearancePrefs {
    private const val PREFS = "sonora_appearance_prefs"
    private const val KEY_DYNAMIC_ARTWORK = "dynamic_artwork_colors"
    private const val KEY_BRAND_THEME = "brand_theme"
    private const val KEY_SYNC_APP_ICON = "sync_app_icon"

    fun isDynamicArtworkEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DYNAMIC_ARTWORK, true)

    fun setDynamicArtworkEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DYNAMIC_ARTWORK, enabled)
            .apply()
    }

    fun getBrandTheme(context: Context): BrandTheme {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BRAND_THEME, BrandTheme.OBSIDIAN_CORAL.name)
        return runCatching { BrandTheme.valueOf(raw ?: "") }.getOrDefault(BrandTheme.OBSIDIAN_CORAL)
    }

    fun setBrandTheme(context: Context, theme: BrandTheme) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BRAND_THEME, theme.name)
            .apply()
    }

    fun isSyncAppIcon(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SYNC_APP_ICON, true)

    fun setSyncAppIcon(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SYNC_APP_ICON, enabled)
            .apply()
    }
}

private val paletteCache = LruCache<String, ArtworkColors>(64)

@Composable
fun rememberArtworkColors(
    coverUrl: String?,
    enabled: Boolean = true,
): ArtworkColors {
    val scheme = MaterialTheme.colorScheme
    val fallback = remember(scheme) {
        val bgTop = scheme.surfaceContainerHigh
        val bgBottom = scheme.surface
        val onSurface = ensureReadableText(scheme.onSurface, bgTop)
        val accent = ensureContrast(scheme.primary, bgTop, minRatio = 4.5)
        ArtworkColors(
            accent = accent,
            onAccent = bestOnColor(accent),
            backgroundTop = bgTop,
            backgroundBottom = bgBottom,
            surfacePill = scheme.surfaceContainerHighest.copy(alpha = 0.78f),
            onSurface = onSurface,
            onSurfaceMuted = onSurface.copy(alpha = 0.74f),
        )
    }

    var target by remember(coverUrl, enabled, fallback) {
        mutableStateOf(
            if (enabled && !coverUrl.isNullOrBlank()) {
                paletteCache.get(coverUrl) ?: fallback
            } else {
                fallback
            },
        )
    }
    val context = LocalContext.current

    LaunchedEffect(coverUrl, enabled, fallback) {
        if (!enabled || coverUrl.isNullOrBlank()) {
            target = fallback
            return@LaunchedEffect
        }
        paletteCache.get(coverUrl)?.let {
            target = it
            return@LaunchedEffect
        }
        val extracted = extractArtworkColors(context, coverUrl, fallback)
        paletteCache.put(coverUrl, extracted)
        target = extracted
    }

    val accent by animateColorAsState(target.accent, tween(500), label = "artAccent")
    val onAccent by animateColorAsState(target.onAccent, tween(500), label = "artOnAccent")
    val bgTop by animateColorAsState(target.backgroundTop, tween(500), label = "artBgTop")
    val bgBottom by animateColorAsState(target.backgroundBottom, tween(500), label = "artBgBottom")
    val pill by animateColorAsState(target.surfacePill, tween(500), label = "artPill")
    val onSurface by animateColorAsState(target.onSurface, tween(500), label = "artOnSurface")
    val onMuted by animateColorAsState(target.onSurfaceMuted, tween(500), label = "artOnMuted")

    return ArtworkColors(
        accent = accent,
        onAccent = onAccent,
        backgroundTop = bgTop,
        backgroundBottom = bgBottom,
        surfacePill = pill,
        onSurface = onSurface,
        onSurfaceMuted = onMuted,
    )
}

private suspend fun extractArtworkColors(
    context: Context,
    rawUrl: String,
    fallback: ArtworkColors,
): ArtworkColors = withContext(Dispatchers.IO) {
    val data: Any = if (rawUrl.startsWith("/")) File(rawUrl) else rawUrl
    val loader = SingletonImageLoader.get(context)
    val request = ImageRequest.Builder(context)
        .data(data)
        .size(160, 160)
        .allowHardware(false)
        .build()
    val result = runCatching { loader.execute(request) }.getOrNull() as? SuccessResult
        ?: return@withContext fallback
    val bitmap: Bitmap = runCatching { result.image.toBitmap() }.getOrNull()
        ?: return@withContext fallback

    withContext(Dispatchers.Default) {
        val palette = Palette.from(bitmap).maximumColorCount(16).generate()
        val seedInt = palette.vibrantSwatch?.rgb
            ?: palette.darkVibrantSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
            ?: palette.mutedSwatch?.rgb
            ?: palette.lightVibrantSwatch?.rgb
            ?: return@withContext fallback

        val bgSeedInt = palette.darkVibrantSwatch?.rgb
            ?: palette.darkMutedSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
            ?: seedInt

        val bgTop = deriveDarkBackdrop(bgSeedInt, targetLightness = 0.16f, maxSaturation = 0.52f)
        val bgBottom = deriveDarkBackdrop(bgSeedInt, targetLightness = 0.08f, maxSaturation = 0.42f)
        val surfacePill = deriveDarkBackdrop(bgSeedInt, targetLightness = 0.24f, maxSaturation = 0.45f)
            .copy(alpha = 0.82f)

        val onSurface = Color(0xFFF6F4FA)
        val onSurfaceMuted = Color(0xFFC8C2D6)
        val accent = ensureContrast(deriveAccent(seedInt), bgTop, minRatio = 4.6)
        val onAccent = bestOnColor(accent)

        ArtworkColors(
            accent = accent,
            onAccent = onAccent,
            backgroundTop = bgTop,
            backgroundBottom = bgBottom,
            surfacePill = surfacePill,
            onSurface = onSurface,
            onSurfaceMuted = onSurfaceMuted,
        )
    }
}

private fun deriveDarkBackdrop(rgb: Int, targetLightness: Float, maxSaturation: Float): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(rgb, hsl)
    hsl[1] = hsl[1].coerceIn(0.14f, maxSaturation)
    hsl[2] = targetLightness
    return Color(ColorUtils.HSLToColor(hsl))
}

private fun deriveAccent(rgb: Int): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(rgb, hsl)
    hsl[1] = hsl[1].coerceIn(0.38f, 0.82f)
    hsl[2] = hsl[2].coerceIn(0.56f, 0.76f)
    return Color(ColorUtils.HSLToColor(hsl))
}

private fun ensureContrast(foreground: Color, background: Color, minRatio: Double): Color {
    val bgArgb = background.toArgb()
    if (ColorUtils.calculateContrast(foreground.toArgb(), bgArgb) >= minRatio) {
        return foreground
    }
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(foreground.toArgb(), hsl)
    val lighten = background.luminance() < 0.45f
    repeat(12) {
        hsl[2] = if (lighten) (hsl[2] + 0.05f).coerceAtMost(0.95f) else (hsl[2] - 0.05f).coerceAtLeast(0.12f)
        val candidate = ColorUtils.HSLToColor(hsl)
        if (ColorUtils.calculateContrast(candidate, bgArgb) >= minRatio) {
            return Color(candidate)
        }
    }
    return if (lighten) Color(0xFFF5F3FF) else Color(0xFF141020)
}

private fun ensureReadableText(preferred: Color, background: Color): Color {
    val bgArgb = background.toArgb()
    return if (ColorUtils.calculateContrast(preferred.toArgb(), bgArgb) >= 4.5) {
        preferred
    } else {
        bestOnColor(background)
    }
}

private fun bestOnColor(background: Color): Color {
    val bgArgb = background.toArgb()
    val whiteContrast = ColorUtils.calculateContrast(android.graphics.Color.WHITE, bgArgb)
    val darkContrast = ColorUtils.calculateContrast(0xFF120E1B.toInt(), bgArgb)
    return if (whiteContrast >= darkContrast) Color.White else Color(0xFF120E1B)
}
