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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jaimepa17.sonoraremix.offline.DownloadQueue
import io.github.jaimepa17.sonoraremix.ui.components.ArtworkImage
import io.github.jaimepa17.sonoraremix.ui.components.SourceBadge
import io.github.jaimepa17.sonoraremix.ui.components.TrackRow
import io.github.jaimepa17.sonoraremix.ui.components.sourceDisplayName
import uniffi.sonora_android_core.AlbumDto
import uniffi.sonora_android_core.ArtistDto
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.SearchResultDto
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto

/** Cross-source search screen across Local SAF tracks, Spotify, and YouTube Music. */
@Composable
fun SearchScreen(
    query: String,
    filter: SourceKind?,
    result: SearchResultDto?,
    isLoading: Boolean,
    activeTrack: TrackDto?,
    onQueryChange: (String) -> Unit,
    onFilterChange: (SourceKind?) -> Unit,
    onSubmit: () -> Unit,
    onPlayTracks: (List<TrackDto>, Int) -> Unit,
    onPlayRadio: (TrackDto) -> Unit = {},
    downloadedKeys: Set<String> = emptySet(),
    downloadingKeys: Set<String> = emptySet(),
    onDownloadTrack: (TrackDto) -> Unit = {},
    onRemoveDownload: (TrackDto) -> Unit = {},
    onPlayNext: (TrackDto) -> Unit,
    onEnqueueTail: (TrackDto) -> Unit,
    onAddToMixedPlaylist: (TrackDto) -> Unit,
    onOpenAlbum: (AlbumDto) -> Unit,
    onOpenArtist: (ArtistDto) -> Unit,
    onOpenPlaylist: (PlaylistDto) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Buscar",
                style = MaterialTheme.typography.headlineSmall,
            )
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Canciones, álbumes, artistas o playlists") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Limpiar búsqueda")
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    onSubmit()
                }),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = filter == null,
                    onClick = { onFilterChange(null) },
                    label = { Text("Todo") },
                )
                for (source in listOf(SourceKind.SPOTIFY, SourceKind.YOU_TUBE, SourceKind.LOCAL)) {
                    FilterChip(
                        selected = filter == source,
                        onClick = { onFilterChange(source) },
                        label = { Text(sourceDisplayName(source)) },
                    )
                }
            }
        }

        if (isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (result == null) {
                item {
                    Text(
                        text = "Escribe y pulsa buscar para consultar tus bibliotecas conectadas.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                    )
                }
            } else {
                if (result.errors.isNotEmpty()) {
                    item {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                        ) {
                            Text(
                                text = result.errors.joinToString("\n"),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }

                if (result.tracks.isEmpty() &&
                    result.albums.isEmpty() &&
                    result.artists.isEmpty() &&
                    result.playlists.isEmpty()
                ) {
                    item {
                        Text(
                            text = "Sin resultados para \"$query\".",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                        )
                    }
                }

                if (result.tracks.isNotEmpty()) {
                    item {
                        Text(
                            text = "Canciones",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                    itemsIndexed(
                        result.tracks,
                        key = { idx, t -> "st_${t.source.name}_${t.id}_$idx" },
                    ) { idx, track ->
                        TrackRow(
                            track = track,
                            isPlaying = activeTrack?.id == track.id && activeTrack.source == track.source,
                            onPlay = {
                                if (track.source != SourceKind.LOCAL) {
                                    onPlayRadio(track)
                                } else {
                                    onPlayTracks(result.tracks, idx)
                                }
                            },
                            onPlayNext = { onPlayNext(track) },
                            onEnqueueTail = { onEnqueueTail(track) },
                            onAddToMixedPlaylist = { onAddToMixedPlaylist(track) },
                            onStartRadio = { onPlayRadio(track) },
                            isDownloaded = DownloadQueue.trackKey(track.source, track.id) in downloadedKeys,
                            isDownloading = DownloadQueue.trackKey(track.source, track.id) in downloadingKeys,
                            onDownload = { onDownloadTrack(track) },
                            onRemoveDownload = { onRemoveDownload(track) },
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }

                if (result.albums.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Álbumes",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(result.albums, key = { "sa_${it.source.name}_${it.id}" }) { album ->
                                    Column(
                                        modifier = Modifier
                                            .width(132.dp)
                                            .clickable { onOpenAlbum(album) },
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        ArtworkImage(
                                            url = album.coverUrl,
                                            contentDescription = album.name,
                                            modifier = Modifier.size(132.dp),
                                        )
                                        Text(
                                            text = album.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        SourceBadge(source = album.source)
                                    }
                                }
                            }
                        }
                    }
                }

                if (result.artists.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Artistas",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(result.artists, key = { "sar_${it.source.name}_${it.id}" }) { artist ->
                                    Column(
                                        modifier = Modifier
                                            .width(116.dp)
                                            .clickable { onOpenArtist(artist) },
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        ArtworkImage(
                                            url = artist.coverUrl,
                                            contentDescription = artist.name,
                                            modifier = Modifier.size(116.dp),
                                            cornerRadius = 58.dp,
                                        )
                                        Text(
                                            text = artist.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (result.playlists.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Playlists",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(result.playlists, key = { "sp_${it.source.name}_${it.id}" }) { pl ->
                                    Column(
                                        modifier = Modifier
                                            .width(132.dp)
                                            .clickable { onOpenPlaylist(pl) },
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        ArtworkImage(
                                            url = pl.coverUrl,
                                            contentDescription = pl.name,
                                            modifier = Modifier.size(132.dp),
                                        )
                                        Text(
                                            text = pl.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        SourceBadge(source = pl.source)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}
