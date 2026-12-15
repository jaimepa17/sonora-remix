package io.github.jaimepa17.sonoraremix.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ImportPlaylistDialog(
    preview: OfflinePackPreview,
    hasSpotify: Boolean,
    hasYouTube: Boolean,
    onConfirmImport: (convertSpotifyToYouTube: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val spotifyCount = remember(preview) { preview.payload.tracks.count { it.source == "SPOTIFY" } }
    val ytCount = remember(preview) { preview.payload.tracks.count { it.source == "YOU_TUBE" } }
    val localCount = remember(preview) { preview.payload.tracks.count { it.source == "LOCAL" } }
    val offerYtFallback = !preview.isOfflinePack && spotifyCount > 0 && !hasSpotify && hasYouTube
    var convertToYt by remember(preview) { mutableStateOf(offerYtFallback) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Importar playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = preview.payload.name,
                    style = MaterialTheme.typography.titleMedium,
                )
                val countLabel = if (preview.payload.tracks.size == 1) "1 canción" else "${preview.payload.tracks.size} canciones"
                Text(
                    text = "De ${preview.payload.owner} · $countLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val breakdown = buildList {
                    if (spotifyCount > 0) add("$spotifyCount Spotify")
                    if (ytCount > 0) add("$ytCount YouTube")
                    if (localCount > 0) add("$localCount Locales")
                }.joinToString(" · ")
                if (breakdown.isNotEmpty()) {
                    Text(text = breakdown, style = MaterialTheme.typography.bodySmall)
                }
                if (preview.isOfflinePack) {
                    val audioLabel = if (preview.bundledAudioCount == 1) "1 canción con audio" else "${preview.bundledAudioCount} canciones con audio"
                    Text(
                        text = "Incluye $audioLabel para escuchar sin internet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (offerYtFallback) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = convertToYt,
                            onCheckedChange = { convertToYt = it },
                        )
                        Text(
                            text = "Buscar las canciones de Spotify en YouTube Music",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirmImport(convertToYt) }) {
                Text("Importar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        },
    )
}
