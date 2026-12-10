package io.github.jaimepa17.sonoraremix.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.TrackDto

/** Modal bottom sheet letting the listener pick or create a mixed playlist for [track]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToMixedPlaylistSheet(
    track: TrackDto,
    playlists: List<PlaylistDto>,
    onSelectPlaylist: (PlaylistDto) -> Unit,
    onCreatePlaylistAndAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Añadir a playlist mixta",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "${track.title} · ${track.artists}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("Nueva playlist mixta") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val trimmed = newName.trim()
                        if (trimmed.isNotEmpty()) {
                            onCreatePlaylistAndAdd(trimmed)
                        }
                    },
                    enabled = newName.isNotBlank(),
                ) {
                    Text("Crear")
                }
            }

            HorizontalDivider()

            if (playlists.isEmpty()) {
                Text(
                    text = "Todavía no tienes playlists mixtas. Crea una arriba para mezclar pistas Locales, de Spotify y de YouTube.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(playlists, key = { it.id }) { playlist ->
                        ListItem(
                            headlineContent = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text("${playlist.trackCount} canciones") },
                            leadingContent = {
                                if (!playlist.coverUrl.isNullOrBlank()) {
                                    ArtworkImage(
                                        url = playlist.coverUrl,
                                        contentDescription = playlist.name,
                                        modifier = Modifier.size(40.dp),
                                        cornerRadius = 6.dp,
                                    )
                                } else {
                                    Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null)
                                }
                            },
                            modifier = Modifier.clickable { onSelectPlaylist(playlist) },
                        )
                    }
                }
            }
        }
    }
}
