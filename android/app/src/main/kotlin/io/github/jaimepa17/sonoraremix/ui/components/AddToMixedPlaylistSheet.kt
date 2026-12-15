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
import androidx.compose.material3.FilterChip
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
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto

/** Modal bottom sheet letting the listener add [track] to a provider playlist or a mixed playlist. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToMixedPlaylistSheet(
    track: TrackDto,
    playlists: List<PlaylistDto>,
    providerPlaylists: List<PlaylistDto> = emptyList(),
    onSelectPlaylist: (PlaylistDto) -> Unit,
    onCreatePlaylistAndAdd: (String) -> Unit,
    onSelectProviderPlaylist: (PlaylistDto) -> Unit = {},
    onCreateProviderPlaylistAndAdd: (SourceKind, String) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    val supportsProvider = track.source == SourceKind.SPOTIFY || track.source == SourceKind.YOU_TUBE
    var createInProvider by remember(track.source) { mutableStateOf(supportsProvider) }

    val providerLabel = when (track.source) {
        SourceKind.SPOTIFY -> "Spotify"
        SourceKind.YOU_TUBE -> "YouTube Music"
        SourceKind.LOCAL -> "Local"
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Añadir a playlist",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "${track.title} · ${track.artists}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (supportsProvider) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = createInProvider,
                        onClick = { createInProvider = true },
                        label = { Text("En $providerLabel") },
                    )
                    FilterChip(
                        selected = !createInProvider,
                        onClick = { createInProvider = false },
                        label = { Text("Playlist mixta") },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = {
                        Text(
                            if (supportsProvider && createInProvider) {
                                "Nueva playlist en $providerLabel"
                            } else {
                                "Nueva playlist mixta"
                            },
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val trimmed = newName.trim()
                        if (trimmed.isNotEmpty()) {
                            if (supportsProvider && createInProvider) {
                                onCreateProviderPlaylistAndAdd(track.source, trimmed)
                            } else {
                                onCreatePlaylistAndAdd(trimmed)
                            }
                        }
                    },
                    enabled = newName.isNotBlank(),
                ) {
                    Text("Crear")
                }
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (supportsProvider && providerPlaylists.isNotEmpty()) {
                    item {
                        Text(
                            text = "Tus playlists de $providerLabel",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    items(providerPlaylists, key = { "prov_${it.source.name}_${it.id}" }) { playlist ->
                        PlaylistPickerRow(
                            playlist = playlist,
                            onClick = { onSelectProviderPlaylist(playlist) },
                        )
                    }
                    item { HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp)) }
                }

                item {
                    Text(
                        text = "Playlists mixtas",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }

                if (playlists.isEmpty()) {
                    item {
                        Text(
                            text = "Todavía no tienes playlists mixtas. Crea una arriba para mezclar pistas Locales, de Spotify y de YouTube.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                } else {
                    items(playlists, key = { "mix_${it.id}" }) { playlist ->
                        PlaylistPickerRow(
                            playlist = playlist,
                            onClick = { onSelectPlaylist(playlist) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistPickerRow(
    playlist: PlaylistDto,
    onClick: () -> Unit,
) {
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
        modifier = Modifier.clickable(onClick = onClick),
    )
}
