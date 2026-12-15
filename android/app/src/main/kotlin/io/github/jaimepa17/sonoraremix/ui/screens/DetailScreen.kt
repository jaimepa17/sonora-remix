package io.github.jaimepa17.sonoraremix.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jaimepa17.sonoraremix.ui.DetailUiState
import io.github.jaimepa17.sonoraremix.offline.DownloadQueue
import io.github.jaimepa17.sonoraremix.ui.components.ArtworkImage
import io.github.jaimepa17.sonoraremix.ui.components.SourceBadge
import io.github.jaimepa17.sonoraremix.ui.components.TrackRow
import uniffi.sonora_android_core.AlbumDto
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto

/** Drill-down screen for Album, Artist, or Playlist details (including removable Mixed Playlist tracks). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    state: DetailUiState,
    activeTrack: TrackDto?,
    onBack: () -> Unit,
    onPlayTracks: (List<TrackDto>, Int) -> Unit,
    onPlayShuffled: (List<TrackDto>) -> Unit,
    onPlayNext: (TrackDto) -> Unit,
    onEnqueueTail: (TrackDto) -> Unit,
    onAddToMixedPlaylist: (TrackDto) -> Unit,
    onRemoveFromMixedPlaylist: (playlistId: String, TrackDto) -> Unit,
    onRenameMixedPlaylist: (playlistId: String, newName: String) -> Unit,
    onRemoveFromProviderPlaylist: (SourceKind, String, TrackDto) -> Unit = { _, _, _ -> },
    onRenameProviderPlaylist: (SourceKind, String, String) -> Unit = { _, _, _ -> },
    onDeleteProviderPlaylist: (SourceKind, String) -> Unit = { _, _ -> },
    onSharePlaylist: (PlaylistDto, List<TrackDto>) -> Unit = { _, _ -> },
    onOpenAlbum: (AlbumDto) -> Unit,
    onPlayRadio: (TrackDto) -> Unit = {},
    downloadedKeys: Set<String> = emptySet(),
    downloadingKeys: Set<String> = emptySet(),
    unavailableDownloadKeys: Set<String> = emptySet(),
    onDownloadTrack: (TrackDto) -> Unit = {},
    onDownloadCollection: (List<TrackDto>, String) -> Unit = { _, _ -> },
    onRemoveDownload: (TrackDto) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    val title = when (state) {
                        is DetailUiState.Album -> state.detail.album.name
                        is DetailUiState.Artist -> state.detail.artist.name
                        is DetailUiState.Playlist -> state.detail.playlist.name
                        DetailUiState.Loading -> "Cargando…"
                        is DetailUiState.Error -> "Detalle"
                    }
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Volver",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        when (state) {
            DetailUiState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            is DetailUiState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = state.message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }

            is DetailUiState.Album -> {
                val detail = state.detail
                TrackCollectionDetailList(
                    coverUrl = detail.album.coverUrl,
                    title = detail.album.name,
                    subtitle = buildString {
                        append(detail.album.artists)
                        if (detail.album.year > 0) append(" · ${detail.album.year}")
                    },
                    source = detail.album.source,
                    tracks = detail.tracks,
                    activeTrack = activeTrack,
                    onPlayTracks = onPlayTracks,
                    onPlayShuffled = onPlayShuffled,
                    onPlayNext = onPlayNext,
                    onEnqueueTail = onEnqueueTail,
                    onAddToMixedPlaylist = onAddToMixedPlaylist,
                    onPlayRadio = onPlayRadio,
                    downloadedKeys = downloadedKeys,
                    downloadingKeys = downloadingKeys,
                    unavailableDownloadKeys = unavailableDownloadKeys,
                    onDownloadTrack = onDownloadTrack,
                    onDownloadCollection = onDownloadCollection,
                    onRemoveDownload = onRemoveDownload,
                    onRemoveFromPlaylist = null,
                    trailingExtraAction = null,
                    contentPadding = innerPadding,
                )
            }

            is DetailUiState.Playlist -> {
                val detail = state.detail
                var showRename by remember(detail.playlist.id) { mutableStateOf(false) }
                var renamedText by remember(detail.playlist.id) { mutableStateOf(detail.playlist.name) }
                var showDeleteConfirm by remember(detail.playlist.id) { mutableStateOf(false) }
                val canEditPlaylist = detail.playlist.mixed || detail.playlist.editable

                if (showRename) {
                    AlertDialog(
                        onDismissRequest = { showRename = false },
                        title = { Text("Renombrar playlist") },
                        text = {
                            OutlinedTextField(
                                value = renamedText,
                                onValueChange = { renamedText = it },
                                singleLine = true,
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    val trimmed = renamedText.trim()
                                    if (trimmed.isNotEmpty()) {
                                        if (detail.playlist.mixed) {
                                            onRenameMixedPlaylist(detail.playlist.id, trimmed)
                                        } else {
                                            onRenameProviderPlaylist(detail.playlist.source, detail.playlist.id, trimmed)
                                        }
                                        showRename = false
                                    }
                                },
                                enabled = renamedText.isNotBlank(),
                            ) {
                                Text("Guardar")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showRename = false }) {
                                Text("Cancelar")
                            }
                        },
                    )
                }

                if (showDeleteConfirm) {
                    AlertDialog(
                        onDismissRequest = { showDeleteConfirm = false },
                        title = { Text("Eliminar playlist") },
                        text = { Text("¿Seguro que quieres eliminar \"${detail.playlist.name}\"?") },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showDeleteConfirm = false
                                    onDeleteProviderPlaylist(detail.playlist.source, detail.playlist.id)
                                },
                            ) {
                                Text("Eliminar")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showDeleteConfirm = false }) {
                                Text("Cancelar")
                            }
                        },
                    )
                }

                val countLabel = if (detail.tracks.size == 1) "1 canción" else "${detail.tracks.size} canciones"
                TrackCollectionDetailList(
                    coverUrl = detail.playlist.coverUrl,
                    title = detail.playlist.name,
                    subtitle = "$countLabel · ${detail.playlist.owner.ifBlank { "Sonora" }}",
                    source = detail.playlist.source,
                    tracks = detail.tracks,
                    activeTrack = activeTrack,
                    onPlayTracks = onPlayTracks,
                    onPlayShuffled = onPlayShuffled,
                    onPlayNext = onPlayNext,
                    onEnqueueTail = onEnqueueTail,
                    onAddToMixedPlaylist = onAddToMixedPlaylist,
                    onPlayRadio = onPlayRadio,
                    downloadedKeys = downloadedKeys,
                    downloadingKeys = downloadingKeys,
                    unavailableDownloadKeys = unavailableDownloadKeys,
                    onDownloadTrack = onDownloadTrack,
                    onDownloadCollection = onDownloadCollection,
                    onRemoveDownload = onRemoveDownload,
                    onRemoveFromPlaylist = if (canEditPlaylist) {
                        { track ->
                            if (detail.playlist.mixed) {
                                onRemoveFromMixedPlaylist(detail.playlist.id, track)
                            } else {
                                onRemoveFromProviderPlaylist(detail.playlist.source, detail.playlist.id, track)
                            }
                        }
                    } else {
                        null
                    },
                    trailingExtraAction = {
                        Row {
                            IconButton(onClick = { onSharePlaylist(detail.playlist, detail.tracks) }) {
                                Icon(Icons.Rounded.Share, contentDescription = "Compartir playlist")
                            }
                            if (canEditPlaylist) {
                                IconButton(onClick = { showRename = true }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Renombrar playlist")
                                }
                                if (!detail.playlist.mixed) {
                                    IconButton(onClick = { showDeleteConfirm = true }) {
                                        Icon(Icons.Rounded.Delete, contentDescription = "Eliminar playlist")
                                    }
                                }
                            }
                        }
                    },
                    contentPadding = innerPadding,
                )
            }

            is DetailUiState.Artist -> {
                val detail = state.detail
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ArtworkImage(
                                url = detail.artist.coverUrl ?: detail.bannerUrl,
                                contentDescription = detail.artist.name,
                                modifier = Modifier.size(96.dp),
                                cornerRadius = 48.dp,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(detail.artist.name, style = MaterialTheme.typography.titleLarge)
                                SourceBadge(source = detail.artist.source)
                                if (detail.topTracks.isNotEmpty()) {
                                    Button(onClick = { onPlayTracks(detail.topTracks, 0) }) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                        Text(" Reproducir")
                                    }
                                }
                            }
                        }
                    }

                    if (!detail.biography.isNullOrBlank()) {
                        item {
                            Text(
                                text = detail.biography ?: "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp),
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (detail.topTracks.isNotEmpty()) {
                        item {
                            Text(
                                text = "Canciones populares",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                        itemsIndexed(
                            detail.topTracks,
                            key = { idx, t -> "at_${t.source.name}_${t.id}_$idx" },
                        ) { idx, track ->
                            TrackRow(
                                track = track,
                                isPlaying = activeTrack?.id == track.id && activeTrack.source == track.source,
                                onPlay = { onPlayTracks(detail.topTracks, idx) },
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

                    if (detail.albums.isNotEmpty()) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "Álbumes",
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(detail.albums, key = { "aal_${it.source.name}_${it.id}" }) { album ->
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
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item { Spacer(modifier = Modifier.height(16.dp)) }
                }
            }
        }
    }
}

@Composable
private fun TrackCollectionDetailList(
    coverUrl: String?,
    title: String,
    subtitle: String,
    source: SourceKind,
    tracks: List<TrackDto>,
    activeTrack: TrackDto?,
    onPlayTracks: (List<TrackDto>, Int) -> Unit,
    onPlayShuffled: (List<TrackDto>) -> Unit,
    onPlayNext: (TrackDto) -> Unit,
    onEnqueueTail: (TrackDto) -> Unit,
    onAddToMixedPlaylist: (TrackDto) -> Unit,
    onPlayRadio: (TrackDto) -> Unit = {},
    downloadedKeys: Set<String> = emptySet(),
    downloadingKeys: Set<String> = emptySet(),
    unavailableDownloadKeys: Set<String> = emptySet(),
    onDownloadTrack: (TrackDto) -> Unit = {},
    onDownloadCollection: (List<TrackDto>, String) -> Unit = { _, _ -> },
    onRemoveDownload: (TrackDto) -> Unit = {},
    onRemoveFromPlaylist: ((TrackDto) -> Unit)?,
    trailingExtraAction: (@Composable () -> Unit)?,
    contentPadding: PaddingValues,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtworkImage(
                        url = coverUrl,
                        contentDescription = title,
                        modifier = Modifier.size(112.dp),
                        cornerRadius = 14.dp,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(title, style = MaterialTheme.typography.titleLarge)
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SourceBadge(source = source)
                            if (trailingExtraAction != null) {
                                trailingExtraAction()
                            }
                        }
                    }
                }
                if (tracks.isNotEmpty()) {
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = { onPlayTracks(tracks, 0) }) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Text(" Reproducir", maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(onClick = { onPlayShuffled(tracks) }) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                text = " Aleatorio",
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                        val downloadable = remember(tracks) {
                            tracks.filter { it.source == SourceKind.YOU_TUBE || it.source == SourceKind.SPOTIFY }
                        }
                        if (downloadable.isNotEmpty()) {
                            val allDone = downloadable.all {
                                DownloadQueue.trackKey(it.source, it.id) in downloadedKeys
                            }
                            val anyBusy = downloadable.any {
                                DownloadQueue.trackKey(it.source, it.id) in downloadingKeys
                            }
                            OutlinedButton(
                                onClick = { onDownloadCollection(downloadable, title) },
                                enabled = !allDone && !anyBusy,
                            ) {
                                Icon(
                                    imageVector = if (allDone) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = when {
                                        allDone -> "Descargado"
                                        anyBusy -> "Descargando..."
                                        else -> "Descargar"
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        itemsIndexed(
            tracks,
            key = { idx, t -> "det_${t.source.name}_${t.id}_$idx" },
        ) { idx, track ->
            TrackRow(
                track = track,
                isPlaying = activeTrack?.id == track.id && activeTrack.source == track.source,
                onPlay = { onPlayTracks(tracks, idx) },
                onPlayNext = { onPlayNext(track) },
                onEnqueueTail = { onEnqueueTail(track) },
                onAddToMixedPlaylist = { onAddToMixedPlaylist(track) },
                onStartRadio = { onPlayRadio(track) },
                isDownloaded = DownloadQueue.trackKey(track.source, track.id) in downloadedKeys,
                isDownloading = DownloadQueue.trackKey(track.source, track.id) in downloadingKeys,
                isDownloadUnavailable = DownloadQueue.trackKey(track.source, track.id) in unavailableDownloadKeys,
                onDownload = { onDownloadTrack(track) },
                onRemoveDownload = { onRemoveDownload(track) },
                onRemoveFromPlaylist = onRemoveFromPlaylist?.let { cb -> { cb(track) } },
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}
