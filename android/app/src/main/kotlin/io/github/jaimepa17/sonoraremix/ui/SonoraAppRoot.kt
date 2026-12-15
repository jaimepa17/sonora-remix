package io.github.jaimepa17.sonoraremix.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jaimepa17.sonoraremix.auth.YouTubeSignInDialog
import io.github.jaimepa17.sonoraremix.ui.components.AddToMixedPlaylistSheet
import io.github.jaimepa17.sonoraremix.ui.components.ArtworkImage
import io.github.jaimepa17.sonoraremix.ui.components.SourceBadge
import io.github.jaimepa17.sonoraremix.ui.screens.DetailScreen
import io.github.jaimepa17.sonoraremix.ui.screens.HubScreen
import io.github.jaimepa17.sonoraremix.ui.screens.LibraryScreen
import io.github.jaimepa17.sonoraremix.ui.screens.NowPlayingSheet
import io.github.jaimepa17.sonoraremix.ui.screens.SearchScreen
import io.github.jaimepa17.sonoraremix.ui.screens.SettingsScreen
import io.github.jaimepa17.sonoraremix.ui.theme.SonoraRemixTheme
import io.github.jaimepa17.sonoraremix.ui.theme.rememberArtworkColors
import dev.chrisbanes.haze.HazeDefaults
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uniffi.sonora_android_core.PlaybackStatus
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto

private fun destinationIcon(destination: AppDestination) =
    when (destination) {
        AppDestination.HUB -> Icons.Rounded.Home
        AppDestination.SEARCH -> Icons.Rounded.Search
        AppDestination.LIBRARY -> Icons.Rounded.LibraryMusic
        AppDestination.SETTINGS -> Icons.Rounded.Settings
    }

/**
 * Adaptive top-level shell connecting navigation rail/bar, mini player bar, detail drill-downs,
 * Now Playing modal sheet, mixed playlist picker, and YouTube login dialog.
 */
@Composable
fun SonoraAppRoot(
    viewModel: SonoraViewModel,
    onPickSafFolder: () -> Unit,
    onPickSafFiles: () -> Unit,
    onPickImportFile: () -> Unit = {},
) {
    val destination by viewModel.selectedDestination.collectAsStateWithLifecycle()
    val snapshot by viewModel.playback.collectAsStateWithLifecycle()
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val hubSections by viewModel.hubSections.collectAsStateWithLifecycle()
    val recentPlays by viewModel.recentPlays.collectAsStateWithLifecycle()
    val hubLoading by viewModel.hubLoading.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchFilter by viewModel.searchFilter.collectAsStateWithLifecycle()
    val searchResult by viewModel.searchResult.collectAsStateWithLifecycle()
    val searchLoading by viewModel.searchLoading.collectAsStateWithLifecycle()
    val librarySource by viewModel.librarySource.collectAsStateWithLifecycle()
    val libraryTab by viewModel.libraryTab.collectAsStateWithLifecycle()
    val libraryTracks by viewModel.libraryTracks.collectAsStateWithLifecycle()
    val libraryAlbums by viewModel.libraryAlbums.collectAsStateWithLifecycle()
    val libraryArtists by viewModel.libraryArtists.collectAsStateWithLifecycle()
    val libraryPlaylists by viewModel.libraryPlaylists.collectAsStateWithLifecycle()
    val mixedPlaylists by viewModel.mixedPlaylists.collectAsStateWithLifecycle()
    val safRoots by viewModel.safRoots.collectAsStateWithLifecycle()
    val libraryLoading by viewModel.libraryLoading.collectAsStateWithLifecycle()
    val detailState by viewModel.detailState.collectAsStateWithLifecycle()
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val lyricsLoading by viewModel.lyricsLoading.collectAsStateWithLifecycle()
    val showYouTubeLogin by viewModel.showYouTubeLogin.collectAsStateWithLifecycle()
    val pendingAddTrack by viewModel.pendingAddTrack.collectAsStateWithLifecycle()
    val editableProviderPlaylists by viewModel.editableProviderPlaylists.collectAsStateWithLifecycle()
    val pendingImportPreview by viewModel.pendingImportPreview.collectAsStateWithLifecycle()
    var sharingTarget by remember { mutableStateOf<Pair<uniffi.sonora_android_core.PlaylistDto, List<uniffi.sonora_android_core.TrackDto>>?>(null) }
    var showImportChooser by remember { mutableStateOf(false) }
    var importUrlInput by remember { mutableStateOf("") }
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()
    val soloistStatus by viewModel.soloistStatus.collectAsStateWithLifecycle()
    val soloistBusy by viewModel.soloistBusy.collectAsStateWithLifecycle()
    val dynamicArtworkColors by viewModel.dynamicArtworkColors.collectAsStateWithLifecycle()
    val brandTheme by viewModel.brandTheme.collectAsStateWithLifecycle()
    val syncAppIcon by viewModel.syncAppIcon.collectAsStateWithLifecycle()
    val wifiOnlyDownloads by viewModel.wifiOnlyDownloads.collectAsStateWithLifecycle()
    val vaultUsage by viewModel.vaultUsage.collectAsStateWithLifecycle()
    val downloadedTracks by viewModel.downloadedTracks.collectAsStateWithLifecycle()
    val downloadedKeys by viewModel.downloadedKeys.collectAsStateWithLifecycle()
    val unavailableDownloadKeys by viewModel.unavailableDownloadKeys.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val manualOfflineMode by viewModel.manualOfflineMode.collectAsStateWithLifecycle()
    val isNetworkAvailable by viewModel.isNetworkAvailable.collectAsStateWithLifecycle()
    val effectiveOffline by viewModel.effectiveOffline.collectAsStateWithLifecycle()
    val savedTrackKeys by viewModel.savedTrackKeys.collectAsStateWithLifecycle()
    val sleepTimerMinutesLeft by viewModel.sleepTimerMinutesLeft.collectAsStateWithLifecycle()
    val sleepAtTrackEnd by viewModel.sleepAtTrackEnd.collectAsStateWithLifecycle()

    var showNowPlaying by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val hazeState = remember { HazeState() }

    LaunchedEffect(viewModel) {
        viewModel.snackbarMessages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    BackHandler(enabled = showNowPlaying) {
        showNowPlaying = false
    }
    BackHandler(enabled = !showNowPlaying && detailState != null) {
        viewModel.popDetail()
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    SharedTransitionLayout {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
        val useRail = maxWidth >= 600.dp

        Row(modifier = Modifier.fillMaxSize()) {
            if (useRail) {
                NavigationRail(modifier = Modifier.fillMaxHeight()) {
                    for (item in AppDestination.entries) {
                        NavigationRailItem(
                            selected = destination == item,
                            onClick = { viewModel.selectDestination(item) },
                            icon = { Icon(destinationIcon(item), contentDescription = item.label) },
                            label = { Text(item.label) },
                        )
                    }
                }
            }

            Scaffold(
                modifier = Modifier.weight(1f),
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                topBar = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (effectiveOffline) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Sin conexión · Descargas y caché",
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    androidx.compose.material3.TextButton(
                                        onClick = {
                                            viewModel.popDetail()
                                            viewModel.selectDestination(AppDestination.LIBRARY)
                                            viewModel.selectLibraryTab(LibraryTab.DOWNLOADS)
                                        },
                                    ) {
                                        Text("Ver descargas")
                                    }
                                }
                            }
                        }
                        if (downloadProgress.total > 0) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = "Descargando ${downloadProgress.completed + 1}/${downloadProgress.total}: ${downloadProgress.activeTitle.orEmpty()}",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                    )
                                    LinearProgressIndicator(
                                        progress = {
                                            ((downloadProgress.completed.toFloat()) / downloadProgress.total.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                },
                bottomBar = {
                    Column {
                        snapshot.currentTrack?.let { current ->
                            MiniPlayerBar(
                                track = current,
                                status = snapshot.status,
                                positionFlow = viewModel.displayPositionMs,
                                durationMs = snapshot.durationMs.toLong(),
                                dynamicArtworkColors = dynamicArtworkColors,
                                hazeState = hazeState,
                                onClick = { showNowPlaying = true },
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onNext = viewModel::nextTrack,
                                onPrevious = viewModel::previousTrack,
                            )
                        }
                        if (!useRail) {
                            NavigationBar {
                                for (item in AppDestination.entries) {
                                    NavigationBarItem(
                                        selected = destination == item,
                                        onClick = { viewModel.selectDestination(item) },
                                        icon = { Icon(destinationIcon(item), contentDescription = item.label) },
                                        label = { Text(item.label) },
                                    )
                                }
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .hazeSource(state = hazeState)
                        .padding(innerPadding),
                ) {
                    val activeDetail = detailState
                    if (activeDetail != null) {
                        DetailScreen(
                            state = activeDetail,
                            activeTrack = snapshot.currentTrack,
                            onBack = { viewModel.popDetail() },
                            onPlayTracks = viewModel::playTracks,
                            onPlayShuffled = { list ->
                                viewModel.playTracks(list.shuffled(), 0)
                            },
                            onPlayNext = viewModel::enqueueNext,
                            onEnqueueTail = viewModel::enqueueTail,
                            onAddToMixedPlaylist = viewModel::requestAddToMixedPlaylist,
                            onRemoveFromMixedPlaylist = viewModel::removeTrackFromMixedPlaylist,
                            onRenameMixedPlaylist = viewModel::renameMixedPlaylist,
                            onRemoveFromProviderPlaylist = viewModel::removeTrackFromProviderPlaylist,
                            onRenameProviderPlaylist = viewModel::renameProviderPlaylist,
                            onDeleteProviderPlaylist = viewModel::deleteProviderPlaylist,
                            onSharePlaylist = { pl, tr -> sharingTarget = pl to tr },
                            onOpenAlbum = { album -> viewModel.openAlbum(album.source, album.id) },
                            onPlayRadio = viewModel::playRadio,
                            downloadedKeys = downloadedKeys,
                            downloadingKeys = downloadProgress.downloadingKeys,
                            unavailableDownloadKeys = unavailableDownloadKeys,
                            onDownloadTrack = viewModel::downloadTrack,
                            onDownloadCollection = viewModel::downloadTracks,
                            onRemoveDownload = viewModel::removeDownload,
                        )
                    } else {
                        AnimatedContent(
                            targetState = destination,
                            transitionSpec = {
                                fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                            },
                            label = "mainDestination",
                        ) { targetDest ->
                            when (targetDest) {
                            AppDestination.HUB -> {
                                HubScreen(
                                    sections = hubSections,
                                    recentPlays = recentPlays,
                                    isLoading = hubLoading,
                                    onRefresh = viewModel::refreshAll,
                                    onPlayTracks = viewModel::playTracks,
                                    onPlayRadio = viewModel::playRadio,
                                    onOpenAlbum = { album -> viewModel.openAlbum(album.source, album.id) },
                                    onOpenArtist = { artist -> viewModel.openArtist(artist.source, artist.id) },
                                    onOpenPlaylist = { pl ->
                                        viewModel.openPlaylist(pl.source, pl.id, pl.mixed)
                                    },
                                    onOpenSettings = { viewModel.selectDestination(AppDestination.SETTINGS) },
                                )
                            }

                            AppDestination.SEARCH -> {
                                SearchScreen(
                                    query = searchQuery,
                                    filter = searchFilter,
                                    result = searchResult,
                                    isLoading = searchLoading,
                                    activeTrack = snapshot.currentTrack,
                                    onQueryChange = viewModel::updateSearchQuery,
                                    onFilterChange = viewModel::setSearchFilter,
                                    onSubmit = viewModel::submitSearch,
                                    onPlayTracks = viewModel::playTracks,
                                    onPlayRadio = viewModel::playRadio,
                                    downloadedKeys = downloadedKeys,
                                    downloadingKeys = downloadProgress.downloadingKeys,
                                    onDownloadTrack = viewModel::downloadTrack,
                                    onRemoveDownload = viewModel::removeDownload,
                                    onPlayNext = viewModel::enqueueNext,
                                    onEnqueueTail = viewModel::enqueueTail,
                                    onAddToMixedPlaylist = viewModel::requestAddToMixedPlaylist,
                                    onOpenAlbum = { album -> viewModel.openAlbum(album.source, album.id) },
                                    onOpenArtist = { artist -> viewModel.openArtist(artist.source, artist.id) },
                                    onOpenPlaylist = { pl ->
                                        viewModel.openPlaylist(pl.source, pl.id, pl.mixed)
                                    },
                                )
                            }

                            AppDestination.LIBRARY -> {
                                LibraryScreen(
                                    source = librarySource,
                                    tab = libraryTab,
                                    tracks = libraryTracks,
                                    albums = libraryAlbums,
                                    artists = libraryArtists,
                                    playlists = libraryPlaylists,
                                    mixedPlaylists = mixedPlaylists,
                                    safRoots = safRoots,
                                    isLoading = libraryLoading,
                                    activeTrack = snapshot.currentTrack,
                                    onSelectSource = viewModel::selectLibrarySource,
                                    onSelectTab = viewModel::selectLibraryTab,
                                    onPlayTracks = viewModel::playTracks,
                                    onPlayRadio = viewModel::playRadio,
                                    downloadedTracks = downloadedTracks,
                                    downloadedKeys = downloadedKeys,
                                    downloadingKeys = downloadProgress.downloadingKeys,
                                    vaultDownloadsBytes = vaultUsage?.downloadsBytes?.toLong() ?: 0L,
                                    onDownloadTrack = viewModel::downloadTrack,
                                    onRemoveDownload = viewModel::removeDownload,
                                    onPlayNext = viewModel::enqueueNext,
                                    onEnqueueTail = viewModel::enqueueTail,
                                    onAddToMixedPlaylist = viewModel::requestAddToMixedPlaylist,
                                    onOpenAlbum = { album -> viewModel.openAlbum(album.source, album.id) },
                                    onOpenArtist = { artist -> viewModel.openArtist(artist.source, artist.id) },
                                    onOpenPlaylist = { pl ->
                                        viewModel.openPlaylist(pl.source, pl.id, pl.mixed)
                                    },
                                    onPickSafFolder = onPickSafFolder,
                                    onPickSafFiles = onPickSafFiles,
                                    onRemoveSafRoot = viewModel::removeSafRoot,
                                    onCreateMixedPlaylist = viewModel::createMixedPlaylist,
                                    onDeleteMixedPlaylist = viewModel::deleteMixedPlaylist,
                                    onCreateProviderPlaylist = viewModel::createProviderPlaylist,
                                    onImportPlaylist = { showImportChooser = true },
                                )
                            }

                            AppDestination.SETTINGS -> {
                                SettingsScreen(
                                    providers = providers,
                                    safRoots = safRoots,
                                    snapshot = snapshot,
                                    logs = logs,
                                    updateState = updateState,
                                    soloistStatus = soloistStatus,
                                    soloistBusy = soloistBusy,
                                    brandTheme = brandTheme,
                                    dynamicArtworkColors = dynamicArtworkColors,
                                    syncAppIcon = syncAppIcon,
                                    wifiOnlyDownloads = wifiOnlyDownloads,
                                    manualOfflineMode = manualOfflineMode,
                                    isNetworkAvailable = isNetworkAvailable,
                                    vaultUsage = vaultUsage,
                                    onSignInSpotify = viewModel::signInSpotify,
                                    onCancelSpotify = viewModel::cancelSpotifySignIn,
                                    onOpenYouTubeSignIn = viewModel::openYouTubeSignIn,
                                    onSignOut = viewModel::signOut,
                                    onSetupSoloist = viewModel::setupSoloist,
                                    onSetSoloistEnabled = viewModel::setSoloistEnabled,
                                    onRemoveSoloist = viewModel::removeSoloist,
                                    onSelectBrandTheme = viewModel::setBrandTheme,
                                    onSetDynamicArtworkColors = viewModel::setDynamicArtworkColors,
                                    onSetSyncAppIcon = viewModel::setSyncAppIcon,
                                    onSetWifiOnlyDownloads = viewModel::setWifiOnlyDownloads,
                                    onSetManualOfflineMode = viewModel::setManualOfflineMode,
                                    onClearAudioCache = viewModel::clearAudioCache,
                                    onClearDownloads = viewModel::clearDownloads,
                                    onPickSafFolder = onPickSafFolder,
                                    onPickSafFiles = onPickSafFiles,
                                    onRemoveSafRoot = viewModel::removeSafRoot,
                                    onSetNormalization = viewModel::setNormalization,
                                    onSetEqualizer = viewModel::setEqualizer,
                                    onCheckUpdates = { viewModel.checkForUpdates(silent = false) },
                                    onDownloadUpdate = viewModel::downloadAndInstallUpdate,
                                    onInstallUpdate = viewModel::installPendingUpdate,
                                    onRefreshLogs = viewModel::refreshLogs,
                                    onClearLogs = viewModel::clearLogs,
                                    onShowMessage = viewModel::showMessage,
                                )
                            }
                        }
                        }
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = showNowPlaying,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        NowPlayingSheet(
            snapshot = snapshot,
            positionFlow = viewModel.displayPositionMs,
            lyrics = lyrics,
            lyricsLoading = lyricsLoading,
            dynamicArtworkColors = dynamicArtworkColors,
            onTogglePlayPause = viewModel::togglePlayPause,
            onPrevious = viewModel::previousTrack,
            onNext = viewModel::nextTrack,
            onSeekTo = viewModel::seekTo,
            onToggleShuffle = viewModel::toggleShuffle,
            onCycleRepeat = viewModel::cycleRepeat,
            onDjNextSection = viewModel::djNextSection,
            onJumpToQueueIndex = viewModel::jumpToQueueIndex,
            onRemoveQueueIndex = viewModel::removeQueueIndex,
            onAddToMixedPlaylist = viewModel::requestAddToMixedPlaylist,
            onStartRadio = viewModel::playRadio,
            onLoadMoreRadio = viewModel::loadMoreRadio,
            downloadedKeys = downloadedKeys,
            downloadingKeys = downloadProgress.downloadingKeys,
            savedTrackKeys = savedTrackKeys,
            sleepTimerMinutesLeft = sleepTimerMinutesLeft,
            sleepAtTrackEnd = sleepAtTrackEnd,
            onToggleTrackSaved = viewModel::toggleTrackSaved,
            onDownloadTrack = viewModel::downloadTrack,
            onRemoveDownload = viewModel::removeDownload,
            onSetSleepTimerMinutes = viewModel::setSleepTimerMinutes,
            onSetSleepAtTrackEnd = viewModel::setSleepAtTrackEnd,
            onOpenArtistOrAlbum = { track ->
                showNowPlaying = false
                if (!track.albumId.isNullOrBlank()) {
                    viewModel.openAlbum(track.source, track.albumId!!)
                } else {
                    track.artistIds.firstOrNull()?.id?.let { artistId ->
                        viewModel.openArtist(track.source, artistId)
                    }
                }
            },
            sharedTransitionScope = this@SharedTransitionLayout,
            animatedVisibilityScope = this@AnimatedVisibility,
            onDismiss = { showNowPlaying = false },
        )
    }
    }

    pendingAddTrack?.let { trackToAdd ->
        AddToMixedPlaylistSheet(
            track = trackToAdd,
            playlists = mixedPlaylists,
            providerPlaylists = editableProviderPlaylists,
            onSelectPlaylist = { pl -> viewModel.addTrackToMixedPlaylist(pl.id, trackToAdd) },
            onCreatePlaylistAndAdd = { name -> viewModel.createMixedPlaylistAndAdd(name, trackToAdd) },
            onSelectProviderPlaylist = { pl ->
                viewModel.addTrackToProviderPlaylist(pl.source, pl.id, trackToAdd)
            },
            onCreateProviderPlaylistAndAdd = { src, name ->
                viewModel.createProviderPlaylistAndAdd(src, name, trackToAdd)
            },
            onDismiss = viewModel::dismissAddToMixedPlaylist,
        )
    }

    if (showYouTubeLogin) {
        YouTubeSignInDialog(
            onCookiesCaptured = viewModel::submitYouTubeCookies,
            onDismiss = viewModel::dismissYouTubeSignIn,
        )
    }

    sharingTarget?.let { (pl, tr) ->
        io.github.jaimepa17.sonoraremix.social.SharePlaylistSheet(
            playlist = pl,
            tracks = tr,
            downloadedKeys = downloadedKeys,
            onDownloadMissing = viewModel::downloadTracks,
            onBuildOfflinePack = { onProg -> viewModel.buildOfflinePack(pl, tr, onProg) },
            onShowMessage = viewModel::showMessage,
            onDismiss = { sharingTarget = null },
        )
    }

    pendingImportPreview?.let { preview ->
        val hasSpotify = providers.any {
            it.source == uniffi.sonora_android_core.SourceKind.SPOTIFY &&
                it.authState == uniffi.sonora_android_core.AuthState.SIGNED_IN
        }
        val hasYouTube = providers.any {
            it.source == uniffi.sonora_android_core.SourceKind.YOU_TUBE &&
                it.authState == uniffi.sonora_android_core.AuthState.SIGNED_IN
        }
        io.github.jaimepa17.sonoraremix.social.ImportPlaylistDialog(
            preview = preview,
            hasSpotify = hasSpotify,
            hasYouTube = hasYouTube,
            onConfirmImport = viewModel::confirmImportPlaylist,
            onDismiss = viewModel::dismissImportPreview,
        )
    }

    if (showImportChooser) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showImportChooser = false },
            title = { Text("Importar playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            showImportChooser = false
                            onPickImportFile()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Abrir archivo (.sonora / .sonorapack)")
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = importUrlInput,
                        onValueChange = { importUrlInput = it },
                        placeholder = { Text("https://sonoraremix.jgxdigital.com/s/...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val url = importUrlInput.trim()
                        if (url.isNotEmpty()) {
                            showImportChooser = false
                            importUrlInput = ""
                            viewModel.handleIncomingShareUrl(url)
                        }
                    },
                    enabled = importUrlInput.isNotBlank(),
                ) {
                    Text("Importar enlace")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportChooser = false }) {
                    Text("Cancelar")
                }
            },
        )
    }
}

@Composable
fun MiniPlayerBar(
    track: TrackDto,
    status: PlaybackStatus,
    positionFlow: StateFlow<Long>,
    durationMs: Long,
    dynamicArtworkColors: Boolean = true,
    hazeState: HazeState? = null,
    onClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val artworkColors = rememberArtworkColors(
        coverUrl = track.coverUrl,
        enabled = dynamicArtworkColors,
    )
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(18.dp)
    val hazeStyle = remember(artworkColors.surfacePill) {
        HazeDefaults.style(
            backgroundColor = artworkColors.surfacePill.copy(alpha = 1f),
            tint = HazeTint(artworkColors.surfacePill.copy(alpha = 0.78f)),
            blurRadius = 20.dp,
        )
    }

    CompositionLocalProvider(LocalContentColor provides artworkColors.onSurface) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(shape)
                .let { base ->
                    if (hazeState != null) base.hazeEffect(state = hazeState, style = hazeStyle) else base
                }
                .pointerInput(track.id) {
                    var totalDrag = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { totalDrag = 0f },
                        onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount },
                        onDragEnd = {
                            if (totalDrag < -90f) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onNext()
                            } else if (totalDrag > 90f) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPrevious()
                            }
                        },
                    )
                }
                .clickable(onClick = onClick),
            shape = shape,
            color = if (hazeState != null) Color.Transparent else artworkColors.surfacePill,
            contentColor = artworkColors.onSurface,
            tonalElevation = 6.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ArtworkImage(
                        url = track.coverUrl,
                        contentDescription = track.title,
                        modifier = Modifier.size(44.dp),
                        cornerRadius = 10.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = artworkColors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SourceBadge(source = track.source)
                            Text(
                                text = track.artists,
                                style = MaterialTheme.typography.bodyMedium,
                                color = artworkColors.onSurfaceMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(onClick = onTogglePlayPause) {
                        if (status == PlaybackStatus.LOADING) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = artworkColors.accent,
                            )
                        } else {
                            Icon(
                                imageVector = if (status == PlaybackStatus.PLAYING) {
                                    Icons.Rounded.Pause
                                } else {
                                    Icons.Rounded.PlayArrow
                                },
                                contentDescription = "Reproducir o pausar",
                                tint = artworkColors.onSurface,
                            )
                        }
                    }
                    IconButton(onClick = onNext) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Siguiente",
                            tint = artworkColors.onSurface,
                        )
                    }
                }
                MiniPlayerProgress(
                    positionFlow = positionFlow,
                    durationMs = durationMs,
                    accentColor = artworkColors.accent,
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun MiniPlayerBarPreview() {
    SonoraRemixTheme(darkTheme = true) {
        MiniPlayerBar(
            track = TrackDto(
                id = "demo",
                source = SourceKind.SPOTIFY,
                title = "Midnight City",
                artists = "M83",
                artistIds = emptyList(),
                album = "Hurry Up, We're Dreaming",
                albumId = null,
                coverUrl = null,
                durationMs = 243_000uL,
                explicit = false,
                playable = true,
                trackNumber = 1u,
            ),
            status = PlaybackStatus.PLAYING,
            positionFlow = MutableStateFlow(95_000L),
            durationMs = 243_000L,
            onClick = {},
            onTogglePlayPause = {},
            onNext = {},
        )
    }
}

@Composable
private fun MiniPlayerProgress(
    positionFlow: StateFlow<Long>,
    durationMs: Long,
    accentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
) {
    val positionMs by positionFlow.collectAsStateWithLifecycle()
    val progress = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier.fillMaxWidth(),
        color = accentColor,
        trackColor = accentColor.copy(alpha = 0.22f),
    )
}
