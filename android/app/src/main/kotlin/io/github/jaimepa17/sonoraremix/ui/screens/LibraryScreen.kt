package io.github.jaimepa17.sonoraremix.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jaimepa17.sonoraremix.ui.LibraryTab
import io.github.jaimepa17.sonoraremix.ui.components.ArtworkImage
import io.github.jaimepa17.sonoraremix.ui.components.SourceBadge
import io.github.jaimepa17.sonoraremix.ui.components.TrackRow
import io.github.jaimepa17.sonoraremix.ui.components.sourceDisplayName
import uniffi.sonora_android_core.AlbumDto
import uniffi.sonora_android_core.ArtistDto
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.SafRootDto
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto

/**
 * Multi-source Library browser supporting Local SAF files/folders, Spotify, YouTube Music, and
 * cross-source Mixed Playlists.
 */
@Composable
fun LibraryScreen(
    source: SourceKind,
    tab: LibraryTab,
    tracks: List<TrackDto>,
    albums: List<AlbumDto>,
    artists: List<ArtistDto>,
    playlists: List<PlaylistDto>,
    mixedPlaylists: List<PlaylistDto>,
    safRoots: List<SafRootDto>,
    isLoading: Boolean,
    activeTrack: TrackDto?,
    onSelectSource: (SourceKind) -> Unit,
    onSelectTab: (LibraryTab) -> Unit,
    onPlayTracks: (List<TrackDto>, Int) -> Unit,
    onPlayNext: (TrackDto) -> Unit,
    onEnqueueTail: (TrackDto) -> Unit,
    onAddToMixedPlaylist: (TrackDto) -> Unit,
    onOpenAlbum: (AlbumDto) -> Unit,
    onOpenArtist: (ArtistDto) -> Unit,
    onOpenPlaylist: (PlaylistDto) -> Unit,
    onPickSafFolder: () -> Unit,
    onPickSafFiles: () -> Unit,
    onRemoveSafRoot: (String) -> Unit,
    onCreateMixedPlaylist: (String) -> Unit,
    onDeleteMixedPlaylist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Nueva playlist mixta") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    placeholder = { Text("Nombre de la playlist") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val name = newPlaylistName.trim()
                        if (name.isNotEmpty()) {
                            onCreateMixedPlaylist(name)
                            newPlaylistName = ""
                            showCreateDialog = false
                        }
                    },
                    enabled = newPlaylistName.isNotBlank(),
                ) {
                    Text("Crear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text("Cancelar")
                }
            },
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Tu Biblioteca",
                style = MaterialTheme.typography.headlineSmall,
            )
            if (tab != LibraryTab.MIXED) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (candidate in listOf(SourceKind.LOCAL, SourceKind.SPOTIFY, SourceKind.YOU_TUBE)) {
                        FilterChip(
                            selected = source == candidate,
                            onClick = { onSelectSource(candidate) },
                            label = { Text(sourceDisplayName(candidate)) },
                        )
                    }
                }
            }

            if (source == SourceKind.LOCAL && tab != LibraryTab.MIXED) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onPickSafFolder) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(" Añadir carpeta", modifier = Modifier.padding(start = 6.dp))
                    }
                    OutlinedButton(onClick = onPickSafFiles) {
                        Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(" Añadir archivos", modifier = Modifier.padding(start = 6.dp))
                    }
                }
                if (safRoots.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (root in safRoots) {
                            InputChip(
                                selected = false,
                                onClick = {},
                                label = { Text("${root.label} (${root.trackCount})") },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Quitar carpeta ${root.label}",
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clickable { onRemoveSafRoot(root.uri) },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        val tabs = LibraryTab.entries
        PrimaryScrollableTabRow(
            selectedTabIndex = tabs.indexOf(tab).coerceAtLeast(0),
            edgePadding = 16.dp,
        ) {
            tabs.forEach { entry ->
                Tab(
                    selected = tab == entry,
                    onClick = { onSelectTab(entry) },
                    text = { Text(entry.label) },
                )
            }
        }

        if (isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (tab) {
                LibraryTab.SONGS -> {
                    if (tracks.isEmpty() && !isLoading) {
                        item {
                            EmptyLibraryNote(
                                text = if (source == SourceKind.LOCAL) {
                                    "Aún no importaste música local. Pulsa \"Añadir carpeta\" o \"Añadir archivos\" arriba."
                                } else {
                                    "No hay canciones cargadas para ${sourceDisplayName(source)}."
                                },
                            )
                        }
                    } else {
                        itemsIndexed(
                            tracks,
                            key = { idx, t -> "lib_${t.source.name}_${t.id}_$idx" },
                        ) { idx, track ->
                            TrackRow(
                                track = track,
                                isPlaying = activeTrack?.id == track.id && activeTrack.source == track.source,
                                onPlay = { onPlayTracks(tracks, idx) },
                                onPlayNext = { onPlayNext(track) },
                                onEnqueueTail = { onEnqueueTail(track) },
                                onAddToMixedPlaylist = { onAddToMixedPlaylist(track) },
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                    }
                }

                LibraryTab.ALBUMS -> {
                    if (albums.isEmpty() && !isLoading) {
                        item { EmptyLibraryNote("No hay álbumes en esta fuente.") }
                    } else {
                        items(albums, key = { "la_${it.source.name}_${it.id}" }) { album ->
                            ListItem(
                                headlineContent = { Text(album.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text(album.artists, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingContent = {
                                    ArtworkImage(
                                        url = album.coverUrl,
                                        contentDescription = album.name,
                                        modifier = Modifier.size(48.dp),
                                    )
                                },
                                trailingContent = { SourceBadge(source = album.source) },
                                modifier = Modifier.clickable { onOpenAlbum(album) },
                            )
                        }
                    }
                }

                LibraryTab.ARTISTS -> {
                    if (artists.isEmpty() && !isLoading) {
                        item { EmptyLibraryNote("No hay artistas guardados en esta fuente.") }
                    } else {
                        items(artists, key = { "lar_${it.source.name}_${it.id}" }) { artist ->
                            ListItem(
                                headlineContent = { Text(artist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingContent = {
                                    ArtworkImage(
                                        url = artist.coverUrl,
                                        contentDescription = artist.name,
                                        modifier = Modifier.size(48.dp),
                                        cornerRadius = 24.dp,
                                    )
                                },
                                trailingContent = { SourceBadge(source = artist.source) },
                                modifier = Modifier.clickable { onOpenArtist(artist) },
                            )
                        }
                    }
                }

                LibraryTab.PLAYLISTS -> {
                    if (playlists.isEmpty() && !isLoading) {
                        item { EmptyLibraryNote("No hay playlists en esta fuente.") }
                    } else {
                        items(playlists, key = { "lp_${it.source.name}_${it.id}" }) { playlist ->
                            ListItem(
                                headlineContent = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text("${playlist.trackCount} canciones") },
                                leadingContent = {
                                    ArtworkImage(
                                        url = playlist.coverUrl,
                                        contentDescription = playlist.name,
                                        modifier = Modifier.size(48.dp),
                                    )
                                },
                                trailingContent = { SourceBadge(source = playlist.source) },
                                modifier = Modifier.clickable { onOpenPlaylist(playlist) },
                            )
                        }
                    }
                }

                LibraryTab.MIXED -> {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Combina pistas Locales, Spotify y YouTube",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Button(onClick = { showCreateDialog = true }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(" Nueva", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                    }
                    if (mixedPlaylists.isEmpty()) {
                        item {
                            EmptyLibraryNote("No tienes playlists mixtas todavía. Crea una para juntar canciones de cualquier fuente.")
                        }
                    } else {
                        items(mixedPlaylists, key = { "mix_${it.id}" }) { playlist ->
                            ListItem(
                                headlineContent = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { Text("${playlist.trackCount} pistas mixtas") },
                                leadingContent = {
                                    ArtworkImage(
                                        url = playlist.coverUrl,
                                        contentDescription = playlist.name,
                                        modifier = Modifier.size(48.dp),
                                    )
                                },
                                trailingContent = {
                                    IconButton(onClick = { onDeleteMixedPlaylist(playlist.id) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = "Eliminar playlist",
                                        )
                                    }
                                },
                                modifier = Modifier.clickable { onOpenPlaylist(playlist) },
                            )
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun EmptyLibraryNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
    )
}
