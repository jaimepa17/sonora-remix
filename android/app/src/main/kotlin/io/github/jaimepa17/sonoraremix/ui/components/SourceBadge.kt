package io.github.jaimepa17.sonoraremix.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.jaimepa17.sonoraremix.ui.theme.SourceLocalColor
import io.github.jaimepa17.sonoraremix.ui.theme.SourceSpotifyColor
import io.github.jaimepa17.sonoraremix.ui.theme.SourceYouTubeColor
import uniffi.sonora_android_core.SourceKind

fun sourceDisplayName(source: SourceKind): String =
    when (source) {
        SourceKind.LOCAL -> "Local"
        SourceKind.SPOTIFY -> "Spotify"
        SourceKind.YOU_TUBE -> "YouTube"
    }

fun sourceAccentColor(source: SourceKind): Color =
    when (source) {
        SourceKind.LOCAL -> SourceLocalColor
        SourceKind.SPOTIFY -> SourceSpotifyColor
        SourceKind.YOU_TUBE -> SourceYouTubeColor
    }

/** Compact source attribution pill distinguishing Local, Spotify, and YouTube Music tracks. */
@Composable
fun SourceBadge(
    source: SourceKind,
    modifier: Modifier = Modifier,
) {
    val accent = sourceAccentColor(source)
    Text(
        text = sourceDisplayName(source),
        color = accent,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accent.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
