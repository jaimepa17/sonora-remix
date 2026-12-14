package io.github.jaimepa17.sonoraremix.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.jaimepa17.sonoraremix.ui.components.ArtworkImage
import io.github.jaimepa17.sonoraremix.ui.components.HubLoadingSkeleton
import io.github.jaimepa17.sonoraremix.ui.components.SourceBadge
import io.github.jaimepa17.sonoraremix.ui.theme.SonoraRemixTheme
import uniffi.sonora_android_core.AlbumDto
import uniffi.sonora_android_core.ArtistDto
import uniffi.sonora_android_core.HubItemDto
import uniffi.sonora_android_core.HubItemKind
import uniffi.sonora_android_core.HubSectionDto
import uniffi.sonora_android_core.HubShelfDto
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto

private fun hubShelfTitle(raw: String): String =
    when (raw) {
        "home-quick-picks" -> "Selección rápida"
        "home-recently-played" -> "Escuchado recientemente"
        else -> raw
    }

/** Multi-source discovery hub showing recent plays and Local, Spotify, and YouTube Music shelves. */
@Composable
fun HubScreen(
    sections: List<HubSectionDto>,
    recentPlays: List<TrackDto>,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onPlayTracks: (List<TrackDto>, Int) -> Unit,
    onPlayRadio: (TrackDto) -> Unit,
    onOpenAlbum: (AlbumDto) -> Unit,
    onOpenArtist: (ArtistDto) -> Unit,
    onOpenPlaylist: (PlaylistDto) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasAnyContent = recentPlays.isNotEmpty() || sections.any { it.shelves.isNotEmpty() }
    var selectedFilter by remember { mutableStateOf<SourceKind?>(null) }
    val visibleSections = remember(sections, selectedFilter) {
        if (selectedFilter == null) sections else sections.filter { it.source == selectedFilter }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "hub_header", contentType = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Sonora Remix",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = "Todo tu audio en un mismo lugar",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onRefresh, enabled = !isLoading) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Actualizar inicio")
                    }
                }
            }
        }

        if (!hasAnyContent && isLoading) {
            item(key = "hub_skeleton", contentType = "skeleton") {
                HubLoadingSkeleton()
            }
        } else if (!hasAnyContent && !isLoading) {
            item(key = "hub_empty", contentType = "empty") {
                HubEmptyState(
                    onOpenSettings = onOpenSettings,
                    onRefresh = onRefresh,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
        }

        if (hasAnyContent) {
            item(key = "hub_filters", contentType = "filters") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = selectedFilter == null,
                        onClick = { selectedFilter = null },
                        label = { Text("Todo") },
                    )
                    listOf(
                        SourceKind.SPOTIFY to "Spotify",
                        SourceKind.YOU_TUBE to "YouTube",
                        SourceKind.LOCAL to "Local",
                    ).forEach { (kind, label) ->
                        FilterChip(
                            selected = selectedFilter == kind,
                            onClick = { selectedFilter = if (selectedFilter == kind) null else kind },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }

        if (recentPlays.isNotEmpty() && selectedFilter == null) {
            item(key = "hub_quick_picks", contentType = "quick_picks") {
                val quickTracks = remember(recentPlays) { recentPlays.take(6) }
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Acceso rápido",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    )
                    quickTracks.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            pair.forEach { track ->
                                val idx = recentPlays.indexOf(track).coerceAtLeast(0)
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainer)
                                        .clickable {
                                            if (track.source != SourceKind.LOCAL) {
                                                onPlayRadio(track)
                                            } else {
                                                onPlayTracks(recentPlays, idx)
                                            }
                                        }
                                        .padding(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ArtworkImage(
                                        url = track.coverUrl,
                                        contentDescription = track.title,
                                        modifier = Modifier.size(44.dp),
                                        cornerRadius = 8.dp,
                                    )
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        for (section in visibleSections) {
            if (section.shelves.isEmpty() && section.error.isNullOrBlank()) continue
            item(key = "section_header_${section.source.name}", contentType = "section_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = section.name,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    SourceBadge(source = section.source)
                }
            }

            if (!section.error.isNullOrBlank()) {
                item(key = "section_err_${section.source.name}", contentType = "section_error") {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                    ) {
                        Text(
                            text = section.error ?: "",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }

            items(
                items = section.shelves,
                key = { shelf -> "shelf_${section.source.name}_${shelf.title}" },
                contentType = { "shelf" },
            ) { shelf ->
                HubShelfRow(
                    shelf = shelf,
                    onPlayTracks = onPlayTracks,
                    onPlayRadio = onPlayRadio,
                    onOpenAlbum = onOpenAlbum,
                    onOpenArtist = onOpenArtist,
                    onOpenPlaylist = onOpenPlaylist,
                )
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
fun HubEmptyState(
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Empieza conectando tus fuentes",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "Inicia sesión en Spotify o YouTube Music, o importa una carpeta de música local desde Ajustes o Biblioteca.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onOpenSettings) {
                    Text("Ir a Ajustes")
                }
                OutlinedButton(onClick = onRefresh) {
                    Text("Reintentar")
                }
            }
        }
    }
}

@Composable
private fun HubShelfRow(
    shelf: HubShelfDto,
    onPlayTracks: (List<TrackDto>, Int) -> Unit,
    onPlayRadio: (TrackDto) -> Unit,
    onOpenAlbum: (AlbumDto) -> Unit,
    onOpenArtist: (ArtistDto) -> Unit,
    onOpenPlaylist: (PlaylistDto) -> Unit,
) {
    val shelfTracks = remember(shelf.items) { shelf.items.mapNotNull { it.track } }
    val isQuickPicksDeck = shelf.title == "home-quick-picks" &&
        shelfTracks.isNotEmpty() &&
        shelfTracks.size == shelf.items.size
    if (isQuickPicksDeck) {
        val columns = remember(shelfTracks) { shelfTracks.chunked(4) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                Text(
                    text = hubShelfTitle(shelf.title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Toca una canción para iniciar su radio",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(
                    columns,
                    key = { colIdx, _ -> "qp_col_${shelf.source.name}_$colIdx" },
                ) { _, columnTracks ->
                    Column(
                        modifier = Modifier.width(276.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        columnTracks.forEach { track ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        if (track.source != SourceKind.LOCAL) {
                                            onPlayRadio(track)
                                        } else {
                                            val pos = shelfTracks.indexOfFirst {
                                                it.id == track.id && it.source == track.source
                                            }.coerceAtLeast(0)
                                            onPlayTracks(shelfTracks, pos)
                                        }
                                    }
                                    .padding(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                ArtworkImage(
                                    url = track.coverUrl,
                                    contentDescription = track.title,
                                    modifier = Modifier.size(48.dp),
                                    cornerRadius = 8.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = track.artists.ifBlank { "Artista desconocido" },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = hubShelfTitle(shelf.title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(
                shelf.items,
                key = { idx, item ->
                    val stableId = item.track?.id ?: item.album?.id ?: item.artist?.id ?: item.playlist?.id ?: "none"
                    "card_${shelf.source.name}_${shelf.title}_${item.kind.name}_${stableId}_$idx"
                },
                contentType = { _, _ -> "hub_card" },
            ) { _, item ->
                HubCard(
                    item = item,
                    onClick = {
                        when (item.kind) {
                            HubItemKind.TRACK -> {
                                val track = item.track ?: return@HubCard
                                if (track.source != SourceKind.LOCAL) {
                                    onPlayRadio(track)
                                } else {
                                    val pos = shelfTracks.indexOfFirst { it.id == track.id && it.source == track.source }
                                    if (pos >= 0) {
                                        onPlayTracks(shelfTracks, pos)
                                    } else {
                                        onPlayTracks(listOf(track), 0)
                                    }
                                }
                            }

                            HubItemKind.ALBUM -> item.album?.let(onOpenAlbum)
                            HubItemKind.ARTIST -> item.artist?.let(onOpenArtist)
                            HubItemKind.PLAYLIST -> item.playlist?.let(onOpenPlaylist)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun HubTrackCard(
    track: TrackDto,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(136.dp)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ArtworkImage(
            url = track.coverUrl,
            contentDescription = track.title,
            modifier = Modifier.size(136.dp),
            cornerRadius = 12.dp,
        )
        Text(
            text = track.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SourceBadge(source = track.source)
            Text(
                text = track.artists,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HubCard(
    item: HubItemDto,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(140.dp)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ArtworkImage(
            url = item.coverUrl,
            contentDescription = item.title,
            modifier = Modifier.size(140.dp),
            cornerRadius = if (item.kind == HubItemKind.ARTIST) 70.dp else 12.dp,
        )
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val subtitleText = item.subtitle.ifBlank {
            when (item.kind) {
                HubItemKind.ARTIST -> "Artista"
                HubItemKind.ALBUM -> "Álbum"
                else -> ""
            }
        }
        if (subtitleText.isNotBlank()) {
            Text(
                text = subtitleText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun HubEmptyStatePreview() {
    SonoraRemixTheme(darkTheme = true) {
        Box(modifier = Modifier.padding(16.dp)) {
            HubEmptyState(onOpenSettings = {}, onRefresh = {})
        }
    }
}
