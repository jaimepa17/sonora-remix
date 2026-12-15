package io.github.jaimepa17.sonoraremix.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.jaimepa17.sonoraremix.BuildConfig
import io.github.jaimepa17.sonoraremix.core.SonoraCoreHolder
import io.github.jaimepa17.sonoraremix.core.readableCoreMessage
import io.github.jaimepa17.sonoraremix.local.SafLibraryImporter
import io.github.jaimepa17.sonoraremix.offline.DownloadProgress
import io.github.jaimepa17.sonoraremix.playback.SonoraMediaService
import io.github.jaimepa17.sonoraremix.update.ReleaseUpdate
import io.github.jaimepa17.sonoraremix.update.UpdateManager
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.sonora_android_core.AlbumDetailDto
import uniffi.sonora_android_core.AlbumDto
import uniffi.sonora_android_core.ArtistDetailDto
import uniffi.sonora_android_core.ArtistDto
import uniffi.sonora_android_core.AuthState
import uniffi.sonora_android_core.HubSectionDto
import uniffi.sonora_android_core.LogEntryDto
import uniffi.sonora_android_core.LogLevel
import uniffi.sonora_android_core.LyricsDto
import uniffi.sonora_android_core.PlaybackSnapshot
import uniffi.sonora_android_core.PlaybackStatus
import uniffi.sonora_android_core.PlaylistDetailDto
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.ProviderStatus
import uniffi.sonora_android_core.SafRootDto
import uniffi.sonora_android_core.SafTrackInput
import uniffi.sonora_android_core.SearchResultDto
import uniffi.sonora_android_core.SoloistStatusDto
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto
import uniffi.sonora_android_core.VaultUsageDto
import io.github.jaimepa17.sonoraremix.offline.DownloadQueue
import io.github.jaimepa17.sonoraremix.shortcuts.SonoraShortcuts
import io.github.jaimepa17.sonoraremix.ui.theme.AppearancePrefs
import io.github.jaimepa17.sonoraremix.ui.theme.BrandTheme
import io.github.jaimepa17.sonoraremix.widget.SonoraGlanceWidget

enum class AppDestination(val label: String) {
    HUB("Inicio"),
    SEARCH("Buscar"),
    LIBRARY("Biblioteca"),
    SETTINGS("Ajustes"),
}

enum class LibraryTab(val label: String) {
    SONGS("Canciones"),
    ALBUMS("Álbumes"),
    ARTISTS("Artistas"),
    PLAYLISTS("Playlists"),
    MIXED("Mixtas"),
    DOWNLOADS("Descargas"),
}

sealed interface DetailDestination {
    data class Album(val source: SourceKind, val id: String) : DetailDestination
    data class Artist(val source: SourceKind, val id: String) : DetailDestination
    data class Playlist(
        val source: SourceKind,
        val id: String,
        val mixed: Boolean,
    ) : DetailDestination
}

sealed interface DetailUiState {
    data object Loading : DetailUiState
    data class Album(val detail: AlbumDetailDto) : DetailUiState
    data class Artist(val detail: ArtistDetailDto) : DetailUiState
    data class Playlist(val detail: PlaylistDetailDto) : DetailUiState
    data class Error(val message: String) : DetailUiState
}

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val currentVersion: String) : UpdateUiState
    data class Available(val update: ReleaseUpdate) : UpdateUiState
    data class Downloading(val update: ReleaseUpdate, val progress: Float) : UpdateUiState
    data class ReadyToInstall(val update: ReleaseUpdate, val apkFile: File) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

/**
 * Shared Compose ViewModel coordinating UI navigation, provider authentication, SAF folder/file
 * imports, mixed playlists, lyrics lookups, and playback commands against [SonoraCoreHolder]
 * and [SonoraMediaService].
 */
class SonoraViewModel(application: Application) : AndroidViewModel(application) {
    val playback: StateFlow<PlaybackSnapshot> = SonoraCoreHolder.playback
    val providers: StateFlow<List<ProviderStatus>> = SonoraCoreHolder.providers

    private val _displayPositionMs = MutableStateFlow(0L)
    val displayPositionMs: StateFlow<Long> = _displayPositionMs.asStateFlow()

    private val _selectedDestination = MutableStateFlow(AppDestination.HUB)
    val selectedDestination: StateFlow<AppDestination> = _selectedDestination.asStateFlow()

    private val _hubSections = MutableStateFlow<List<HubSectionDto>>(emptyList())
    val hubSections: StateFlow<List<HubSectionDto>> = _hubSections.asStateFlow()

    private val _recentPlays = MutableStateFlow<List<TrackDto>>(emptyList())
    val recentPlays: StateFlow<List<TrackDto>> = _recentPlays.asStateFlow()

    private val _hubLoading = MutableStateFlow(true)
    val hubLoading: StateFlow<Boolean> = combine(
        _hubLoading,
        SonoraCoreHolder.sessionsRestoring,
    ) { loading, restoring -> loading || restoring }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchFilter = MutableStateFlow<SourceKind?>(null)
    val searchFilter: StateFlow<SourceKind?> = _searchFilter.asStateFlow()

    private val _searchResult = MutableStateFlow<SearchResultDto?>(null)
    val searchResult: StateFlow<SearchResultDto?> = _searchResult.asStateFlow()

    private val _searchLoading = MutableStateFlow(false)
    val searchLoading: StateFlow<Boolean> = _searchLoading.asStateFlow()

    private val _librarySource = MutableStateFlow(SourceKind.LOCAL)
    val librarySource: StateFlow<SourceKind> = _librarySource.asStateFlow()

    private val _libraryTab = MutableStateFlow(LibraryTab.SONGS)
    val libraryTab: StateFlow<LibraryTab> = _libraryTab.asStateFlow()

    private val _libraryTracks = MutableStateFlow<List<TrackDto>>(emptyList())
    val libraryTracks: StateFlow<List<TrackDto>> = _libraryTracks.asStateFlow()

    private val _libraryAlbums = MutableStateFlow<List<AlbumDto>>(emptyList())
    val libraryAlbums: StateFlow<List<AlbumDto>> = _libraryAlbums.asStateFlow()

    private val _libraryArtists = MutableStateFlow<List<ArtistDto>>(emptyList())
    val libraryArtists: StateFlow<List<ArtistDto>> = _libraryArtists.asStateFlow()

    private val _libraryPlaylists = MutableStateFlow<List<PlaylistDto>>(emptyList())
    val libraryPlaylists: StateFlow<List<PlaylistDto>> = _libraryPlaylists.asStateFlow()

    private val _mixedPlaylists = MutableStateFlow<List<PlaylistDto>>(emptyList())
    val mixedPlaylists: StateFlow<List<PlaylistDto>> = _mixedPlaylists.asStateFlow()

    private val _safRoots = MutableStateFlow<List<SafRootDto>>(emptyList())
    val safRoots: StateFlow<List<SafRootDto>> = _safRoots.asStateFlow()

    private val _libraryLoading = MutableStateFlow(false)
    val libraryLoading: StateFlow<Boolean> = _libraryLoading.asStateFlow()

    private val _detailStack = MutableStateFlow<List<DetailDestination>>(emptyList())
    val detailStack: StateFlow<List<DetailDestination>> = _detailStack.asStateFlow()

    private val _detailState = MutableStateFlow<DetailUiState?>(null)
    val detailState: StateFlow<DetailUiState?> = _detailState.asStateFlow()

    private val _lyrics = MutableStateFlow<LyricsDto?>(null)
    val lyrics: StateFlow<LyricsDto?> = _lyrics.asStateFlow()

    private val _lyricsLoading = MutableStateFlow(false)
    val lyricsLoading: StateFlow<Boolean> = _lyricsLoading.asStateFlow()

    private val _showYouTubeLogin = MutableStateFlow(false)
    val showYouTubeLogin: StateFlow<Boolean> = _showYouTubeLogin.asStateFlow()

    private val _pendingAddTrack = MutableStateFlow<TrackDto?>(null)
    val pendingAddTrack: StateFlow<TrackDto?> = _pendingAddTrack.asStateFlow()

    private val _editableProviderPlaylists = MutableStateFlow<List<PlaylistDto>>(emptyList())
    val editableProviderPlaylists: StateFlow<List<PlaylistDto>> = _editableProviderPlaylists.asStateFlow()

    private val _pendingImportPreview = MutableStateFlow<io.github.jaimepa17.sonoraremix.social.OfflinePackPreview?>(null)
    val pendingImportPreview: StateFlow<io.github.jaimepa17.sonoraremix.social.OfflinePackPreview?> = _pendingImportPreview.asStateFlow()

    val unavailableDownloadKeys: StateFlow<Set<String>> = DownloadQueue.unavailableKeys

    private val _logs = MutableStateFlow<List<LogEntryDto>>(emptyList())

    private val _soloistStatus = MutableStateFlow<SoloistStatusDto?>(null)
    val soloistStatus: StateFlow<SoloistStatusDto?> = _soloistStatus.asStateFlow()

    private val _soloistBusy = MutableStateFlow(false)
    val soloistBusy: StateFlow<Boolean> = _soloistBusy.asStateFlow()

    private val _downloadedTracks = MutableStateFlow<List<TrackDto>>(emptyList())
    val downloadedTracks: StateFlow<List<TrackDto>> = _downloadedTracks.asStateFlow()

    private val _downloadedKeys = MutableStateFlow<Set<String>>(emptySet())
    val downloadedKeys: StateFlow<Set<String>> = _downloadedKeys.asStateFlow()

    val downloadProgress: StateFlow<DownloadProgress> = DownloadQueue.progress

    private val _manualOfflineMode = MutableStateFlow(DownloadQueue.isOfflineMode(application))
    val manualOfflineMode: StateFlow<Boolean> = _manualOfflineMode.asStateFlow()

    private val _isNetworkAvailable = MutableStateFlow(checkNetworkAvailable(application))
    val isNetworkAvailable: StateFlow<Boolean> = _isNetworkAvailable.asStateFlow()

    private val _effectiveOffline = MutableStateFlow(
        _manualOfflineMode.value || !_isNetworkAvailable.value,
    )
    val effectiveOffline: StateFlow<Boolean> = _effectiveOffline.asStateFlow()

    private val connectivityManager =
        application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val _vaultUsage = MutableStateFlow<VaultUsageDto?>(null)
    val vaultUsage: StateFlow<VaultUsageDto?> = _vaultUsage.asStateFlow()

    private val _wifiOnlyDownloads = MutableStateFlow(DownloadQueue.isWifiOnly(application))
    val wifiOnlyDownloads: StateFlow<Boolean> = _wifiOnlyDownloads.asStateFlow()

    private val _dynamicArtworkColors = MutableStateFlow(AppearancePrefs.isDynamicArtworkEnabled(application))
    val dynamicArtworkColors: StateFlow<Boolean> = _dynamicArtworkColors.asStateFlow()

    private val _brandTheme = MutableStateFlow(AppearancePrefs.getBrandTheme(application))
    val brandTheme: StateFlow<BrandTheme> = _brandTheme.asStateFlow()

    private val _syncAppIcon = MutableStateFlow(AppearancePrefs.isSyncAppIcon(application))
    val syncAppIcon: StateFlow<Boolean> = _syncAppIcon.asStateFlow()

    private val _savedTrackKeys = MutableStateFlow<Set<String>>(emptySet())
    val savedTrackKeys: StateFlow<Set<String>> = _savedTrackKeys.asStateFlow()

    private val _sleepTimerMinutesLeft = MutableStateFlow<Int?>(null)
    val sleepTimerMinutesLeft: StateFlow<Int?> = _sleepTimerMinutesLeft.asStateFlow()

    private val _sleepAtTrackEnd = MutableStateFlow(false)
    val sleepAtTrackEnd: StateFlow<Boolean> = _sleepAtTrackEnd.asStateFlow()

    private var sleepTimerJob: Job? = null

    private val artworkPrefetcher = ArtworkPrefetcher(application)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().cachedHub() }
                .onSuccess { cached ->
                    if (cached.any { it.shelves.isNotEmpty() } && _hubSections.value.isEmpty()) {
                        _hubSections.value = cached
                        prefetchHubArtwork(cached)
                    }
                }
        }
        refreshSoloistStatus()
        refreshDownloads()
        syncOfflineMode()
        registerNetworkCallback()
        viewModelScope.launch {
            DownloadQueue.downloadCompletedEvents.collect {
                refreshDownloads()
            }
        }
        viewModelScope.launch {
            DownloadQueue.unavailableEvents.collect { (_, title) ->
                _snackbarMessages.tryEmit("Descarga no habilitada para \"$title\" (sin coincidencia exacta)")
            }
        }
        viewModelScope.launch {
            var lastKey: String? = null
            SonoraCoreHolder.playback.collect { snap ->
                val key = "${snap.currentTrack?.id}:${snap.status}"
                if (key != lastKey) {
                    lastKey = key
                    SonoraGlanceWidget.updateAll(getApplication())
                }
            }
        }
    }
    val logs: StateFlow<List<LogEntryDto>> = _logs.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var hubJob: Job? = null
    private var libraryJob: Job? = null
    private var lyricsJob: Job? = null
    private var detailJob: Job? = null
    private var searchJob: Job? = null

    init {
        SonoraCoreHolder.initialize(application)
        connectMediaController()
        refreshMixedAndSaf()
        refreshRecentPlays()
        checkForUpdates(silent = true)

        viewModelScope.launch {
            SonoraCoreHolder.toastEvents.collect { msg ->
                _snackbarMessages.tryEmit(msg)
            }
        }

        viewModelScope.launch {
            SonoraCoreHolder.sessionReadyEvents.collect {
                // The providers flow below reloads the hub and library when the restored set of
                // signed-in sources changes; only the local lists are left to refresh here.
                refreshRecentPlays()
                refreshMixedAndSaf()
            }
        }

        viewModelScope.launch {
            combine(
                SonoraCoreHolder.sessionsRestoring,
                SonoraCoreHolder.providers,
            ) { restoring, list -> restoring to list }
                .filter { (restoring, _) -> !restoring }
                .map { (_, list) ->
                    list.filter { it.authState == AuthState.SIGNED_IN }.map { it.source }.toSet()
                }
                .distinctUntilChanged()
                .collect {
                    refreshHub()
                    refreshLibrary()
                }
        }

        viewModelScope.launch {
            SonoraCoreHolder.positionMs.collect { pos ->
                _displayPositionMs.value = pos
            }
        }

        viewModelScope.launch {
            var lastTickAt = System.currentTimeMillis()
            while (isActive) {
                delay(250L)
                val now = System.currentTimeMillis()
                val elapsed = (now - lastTickAt).coerceIn(0L, 1000L)
                lastTickAt = now
                val snap = SonoraCoreHolder.playback.value
                if (snap.status == PlaybackStatus.PLAYING) {
                    val dur = snap.durationMs.toLong()
                    val next = _displayPositionMs.value + elapsed
                    _displayPositionMs.value = if (dur > 0L) next.coerceAtMost(dur) else next
                }
            }
        }

        viewModelScope.launch {
            SonoraCoreHolder.playback
                .map { it.currentTrack }
                .distinctUntilChanged { old, new ->
                    old?.source == new?.source && old?.id == new?.id
                }
                .collect { track ->
                    if (_sleepAtTrackEnd.value) {
                        _sleepAtTrackEnd.value = false
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching { SonoraCoreHolder.core().pause() }
                        }
                        showMessage("Reproducción pausada al finalizar la canción")
                    }
                    loadLyricsFor(track)
                    if (track != null) {
                        refreshRecentPlays()
                    }
                }
        }
    }

    override fun onCleared() {
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        controllerFuture?.let { future ->
            runCatching { MediaController.releaseFuture(future) }
        }
        controllerFuture = null
        super.onCleared()
    }

    private fun checkNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _isNetworkAvailable.value = true
                syncOfflineMode()
            }

            override fun onLost(network: Network) {
                _isNetworkAvailable.value = checkNetworkAvailable(getApplication())
                syncOfflineMode()
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                _isNetworkAvailable.value = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                syncOfflineMode()
            }
        }
        networkCallback = cb
        runCatching {
            cm.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                cb,
            )
        }
    }

    private fun syncOfflineMode() {
        val offline = _manualOfflineMode.value || !_isNetworkAvailable.value
        _effectiveOffline.value = offline
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().setOfflineMode(offline) }
        }
    }

    private fun connectMediaController() {
        if (controllerFuture != null) return
        val app = getApplication<Application>()
        val token = SessionToken(app, ComponentName(app, SonoraMediaService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        controllerFuture = future
        viewModelScope.launch {
            runCatching { future.await() }
        }
    }

    fun selectDestination(destination: AppDestination) {
        _selectedDestination.value = destination
        _detailStack.value = emptyList()
        _detailState.value = null
    }

    fun refreshAll() {
        refreshHub()
        refreshLibrary()
        refreshMixedAndSaf()
        refreshRecentPlays()
    }

    fun refreshHub() {
        hubJob?.cancel()
        hubJob = viewModelScope.launch(Dispatchers.IO) {
            val core = SonoraCoreHolder.core()
            if (_hubSections.value.isEmpty()) {
                val cached = runCatching { core.cachedHub() }.getOrDefault(emptyList())
                if (cached.isNotEmpty()) {
                    _hubSections.value = cached
                    prefetchHubArtwork(cached)
                }
            }
            // Coalesce the burst of refreshes that follows a restored session: the provider
            // flow and the session-ready signal both ask for the hub within a few milliseconds.
            delay(250L)
            if (_hubSections.value.isEmpty()) {
                _hubLoading.value = true
            }
            try {
                val result = runCatching { core.loadHub() }
                if (!isActive) return@launch
                result
                    .onSuccess { sections ->
                        _hubSections.value = sections
                        prefetchHubArtwork(sections)
                    }
                    .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
            } finally {
                if (isActive) {
                    _hubLoading.value = false
                }
            }
        }
    }

    private fun prefetchHubArtwork(sections: List<uniffi.sonora_android_core.HubSectionDto>) {
        val urls = sections.asSequence()
            .flatMap { it.shelves.asSequence() }
            .flatMap { it.items.asSequence() }
            .map { it.coverUrl }
            .asIterable()
        artworkPrefetcher.prefetch(urls, limit = 24)
    }

    fun refreshRecentPlays() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().recentPlays(20u) }
                .onSuccess { _recentPlays.value = it }
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSearchFilter(source: SourceKind?) {
        _searchFilter.value = source
        if (_searchQuery.value.isNotBlank()) {
            submitSearch()
        }
    }

    fun submitSearch() {
        val query = _searchQuery.value.trim()
        if (query.isEmpty()) {
            _searchResult.value = null
            return
        }
        searchJob?.cancel()
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            _searchLoading.value = true
            runCatching { SonoraCoreHolder.core().search(query, _searchFilter.value) }
                .onSuccess { _searchResult.value = it }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
            _searchLoading.value = false
        }
    }

    fun selectLibrarySource(source: SourceKind) {
        _librarySource.value = source
        refreshLibrary()
    }

    fun selectLibraryTab(tab: LibraryTab) {
        _libraryTab.value = tab
    }

    fun refreshLibrary() {
        val source = _librarySource.value
        libraryJob?.cancel()
        libraryJob = viewModelScope.launch(Dispatchers.IO) {
            val core = SonoraCoreHolder.core()
            val cachedTracks = runCatching { core.cachedLibraryTracks(source) }.getOrDefault(emptyList())
            val cachedAlbums = runCatching { core.cachedLibraryAlbums(source) }.getOrDefault(emptyList())
            val cachedArtists = runCatching { core.cachedLibraryArtists(source) }.getOrDefault(emptyList())
            val cachedPlaylists = runCatching { core.cachedLibraryPlaylists(source) }.getOrDefault(emptyList())
            val hasCached = cachedTracks.isNotEmpty() || cachedAlbums.isNotEmpty() ||
                cachedArtists.isNotEmpty() || cachedPlaylists.isNotEmpty()
            if (hasCached) {
                _libraryTracks.value = cachedTracks
                _libraryAlbums.value = cachedAlbums
                _libraryArtists.value = cachedArtists
                _libraryPlaylists.value = cachedPlaylists
            }
            delay(200L)
            if (!hasCached) {
                _libraryLoading.value = true
            }
            try {
                val tracks = runCatching { core.libraryTracks(source) }.getOrDefault(emptyList())
                val albums = runCatching { core.libraryAlbums(source) }.getOrDefault(emptyList())
                val artists = runCatching { core.libraryArtists(source) }.getOrDefault(emptyList())
                val playlists = runCatching { core.libraryPlaylists(source) }.getOrDefault(emptyList())
                if (!isActive) return@launch
                _libraryTracks.value = tracks
                _libraryAlbums.value = albums
                _libraryArtists.value = artists
                _libraryPlaylists.value = playlists
                refreshMixedAndSafInternal(core)
            } finally {
                if (isActive) {
                    _libraryLoading.value = false
                }
            }
        }
    }

    fun refreshMixedAndSaf() {
        viewModelScope.launch(Dispatchers.IO) {
            refreshMixedAndSafInternal(SonoraCoreHolder.core())
        }
    }

    private fun refreshMixedAndSafInternal(core: uniffi.sonora_android_core.SonoraCore) {
        runCatching { core.listMixedPlaylists() }
            .onSuccess { list ->
                _mixedPlaylists.value = list
                SonoraShortcuts.publish(getApplication(), list)
            }
        runCatching { core.listSafRoots() }
            .onSuccess { _safRoots.value = it }
    }

    fun openAlbum(source: SourceKind, id: String) {
        pushDetail(DetailDestination.Album(source, id))
    }

    fun openArtist(source: SourceKind, id: String) {
        pushDetail(DetailDestination.Artist(source, id))
    }

    fun openPlaylist(source: SourceKind, id: String, mixed: Boolean = false) {
        pushDetail(DetailDestination.Playlist(source, id, mixed))
    }

    fun popDetail(): Boolean {
        val stack = _detailStack.value
        if (stack.isEmpty()) return false
        val popped = stack.dropLast(1)
        _detailStack.value = popped
        val top = popped.lastOrNull()
        if (top == null) {
            _detailState.value = null
        } else {
            loadDetail(top)
        }
        return true
    }

    private fun pushDetail(dest: DetailDestination) {
        _detailStack.value = _detailStack.value + dest
        loadDetail(dest)
    }

    private fun loadDetail(dest: DetailDestination) {
        detailJob?.cancel()
        detailJob = viewModelScope.launch(Dispatchers.IO) {
            val core = SonoraCoreHolder.core()
            val cachedState: DetailUiState? = when (dest) {
                is DetailDestination.Album -> runCatching { core.cachedAlbumDetail(dest.source, dest.id) }
                    .getOrNull()?.let { DetailUiState.Album(it) }
                is DetailDestination.Artist -> runCatching { core.cachedArtistDetail(dest.source, dest.id) }
                    .getOrNull()?.let { DetailUiState.Artist(it) }
                is DetailDestination.Playlist -> if (!dest.mixed) {
                    runCatching { core.cachedPlaylistDetail(dest.source, dest.id) }
                        .getOrNull()?.let { DetailUiState.Playlist(it) }
                } else {
                    null
                }
            }
            _detailState.value = cachedState ?: DetailUiState.Loading
            val result = runCatching {
                when (dest) {
                    is DetailDestination.Album ->
                        DetailUiState.Album(core.albumDetail(dest.source, dest.id))

                    is DetailDestination.Artist ->
                        DetailUiState.Artist(core.artistDetail(dest.source, dest.id))

                    is DetailDestination.Playlist ->
                        DetailUiState.Playlist(core.playlistDetail(dest.source, dest.id))
                }
            }
            _detailState.value = result.getOrElse { error ->
                DetailUiState.Error(error.readableCoreMessage())
            }
        }
    }

    fun playTracks(tracks: List<TrackDto>, startIndex: Int) {
        if (tracks.isEmpty()) return
        connectMediaController()
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex).toUInt()
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().playTracks(tracks, safeIndex)
        }
    }

    fun playRadio(track: TrackDto) {
        connectMediaController()
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().playRadio(track)
        }
    }

    fun loadMoreRadio() {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().loadMoreRadio()
            showMessage("Buscando más canciones similares...")
        }
    }

    fun toggleTrackSaved(track: TrackDto) {
        if (track.source == SourceKind.LOCAL) return
        val key = DownloadQueue.trackKey(track.source, track.id)
        val currentlySaved = key in _savedTrackKeys.value
        val targetSaved = !currentlySaved
        _savedTrackKeys.value = if (targetSaved) {
            _savedTrackKeys.value + key
        } else {
            _savedTrackKeys.value - key
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                SonoraCoreHolder.core().setTrackSaved(track.source, track.id, targetSaved)
            }.onSuccess {
                showMessage(
                    if (targetSaved) "Guardada en tu biblioteca" else "Quitada de tu biblioteca",
                )
            }.onFailure { err ->
                _savedTrackKeys.value = if (currentlySaved) {
                    _savedTrackKeys.value + key
                } else {
                    _savedTrackKeys.value - key
                }
                showMessage(err.readableCoreMessage())
            }
        }
    }

    fun setSleepTimerMinutes(minutes: Int?) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepAtTrackEnd.value = false
        if (minutes == null || minutes <= 0) {
            _sleepTimerMinutesLeft.value = null
            return
        }
        _sleepTimerMinutesLeft.value = minutes
        sleepTimerJob = viewModelScope.launch {
            var remaining = minutes
            while (remaining > 0) {
                delay(60_000L)
                remaining -= 1
                _sleepTimerMinutesLeft.value = remaining.takeIf { it > 0 }
            }
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { SonoraCoreHolder.core().pause() }
            }
            showMessage("Temporizador finalizado · Reproducción pausada")
        }
    }

    fun setSleepAtTrackEnd(enabled: Boolean) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimerMinutesLeft.value = null
        _sleepAtTrackEnd.value = enabled
        if (enabled) {
            showMessage("Se pausará al finalizar esta canción")
        }
    }

    fun enqueueNext(track: TrackDto) {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().enqueueNext(track)
            _snackbarMessages.tryEmit("Se reproducirá después: ${track.title}")
        }
    }

    fun enqueueTail(track: TrackDto) {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().enqueueTail(track)
            _snackbarMessages.tryEmit("Añadida a la cola: ${track.title}")
        }
    }

    fun jumpToQueueIndex(index: Int) {
        if (index < 0) return
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().jumpToQueueIndex(index.toUInt())
        }
    }

    fun removeQueueIndex(index: Int) {
        if (index < 0) return
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().removeQueueIndex(index.toUInt())
        }
    }

    fun togglePlayPause() {
        connectMediaController()
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().togglePlayPause()
        }
    }

    fun nextTrack() {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().nextTrack()
        }
    }

    fun previousTrack() {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().previousTrack()
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _displayPositionMs.value = clamped
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().seekTo(clamped.toULong())
        }
    }

    fun toggleShuffle() {
        val next = !playback.value.shuffle
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().setShuffle(next)
        }
    }

    fun cycleRepeat() {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().cycleRepeat()
        }
    }

    fun setNormalization(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().setNormalization(enabled)
        }
    }

    fun setEqualizer(enabled: Boolean, bandsDb: List<Float>) {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().setEqualizer(enabled, bandsDb)
        }
    }

    fun djNextSection() {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().djNextSection()
        }
    }

    fun signInSpotify() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().signInSpotify() }
                .onSuccess {
                    _snackbarMessages.tryEmit("Spotify conectado")
                    refreshHub()
                    refreshLibrary()
                }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun cancelSpotifySignIn() {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().cancelSpotifySignIn()
        }
    }

    fun openYouTubeSignIn() {
        _showYouTubeLogin.value = true
    }

    fun dismissYouTubeSignIn() {
        _showYouTubeLogin.value = false
    }

    fun submitYouTubeCookies(cookies: String) {
        _showYouTubeLogin.value = false
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().signInYoutubeCookies(cookies) }
                .onSuccess {
                    _snackbarMessages.tryEmit("YouTube Music conectado")
                    refreshHub()
                    refreshLibrary()
                }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun signOut(source: SourceKind) {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().signOut(source)
            if (source == SourceKind.YOU_TUBE) {
                SonoraCoreHolder.releasePoTokenMinter()
            }
            refreshHub()
            refreshLibrary()
        }
    }

    fun importSafTree(treeUri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val batch = SafLibraryImporter.importTree(app, treeUri)
                val inputs = batch.tracks.map { track ->
                    SafTrackInput(
                        uri = track.uri,
                        rootUri = track.rootUri,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        durationMs = track.durationMs.coerceAtLeast(0L).toULong(),
                        trackNumber = track.trackNumber?.toUInt(),
                        coverPath = track.coverPath,
                    )
                }
                SonoraCoreHolder.core().importSafTracks(batch.rootUri, batch.rootLabel, inputs)
            }.onSuccess { imported ->
                _snackbarMessages.tryEmit("Importadas $imported canciones locales")
                refreshHub()
                refreshLibrary()
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun importSafDocuments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val batch = SafLibraryImporter.importDocuments(app, uris)
                val inputs = batch.tracks.map { track ->
                    SafTrackInput(
                        uri = track.uri,
                        rootUri = track.rootUri,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        durationMs = track.durationMs.coerceAtLeast(0L).toULong(),
                        trackNumber = track.trackNumber?.toUInt(),
                        coverPath = track.coverPath,
                    )
                }
                SonoraCoreHolder.core().importSafTracks(batch.rootUri, batch.rootLabel, inputs)
            }.onSuccess { imported ->
                _snackbarMessages.tryEmit("Importadas $imported canciones seleccionadas")
                refreshHub()
                refreshLibrary()
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun removeSafRoot(rootUri: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().removeSafRoot(rootUri) }
                .onSuccess {
                    _snackbarMessages.tryEmit("Carpeta local eliminada")
                    refreshHub()
                    refreshLibrary()
                }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun requestAddToMixedPlaylist(track: TrackDto) {
        _pendingAddTrack.value = track
        refreshMixedAndSaf()
        if (track.source == SourceKind.SPOTIFY || track.source == SourceKind.YOU_TUBE) {
            viewModelScope.launch(Dispatchers.IO) {
                val core = SonoraCoreHolder.core()
                val cached = runCatching {
                    core.cachedLibraryPlaylists(track.source).filter { it.editable }
                }.getOrDefault(emptyList())
                if (cached.isNotEmpty()) {
                    _editableProviderPlaylists.value = cached
                }
                val fresh = runCatching {
                    core.libraryPlaylists(track.source).filter { it.editable }
                }.getOrDefault(cached)
                _editableProviderPlaylists.value = fresh
            }
        } else {
            _editableProviderPlaylists.value = emptyList()
        }
    }

    fun dismissAddToMixedPlaylist() {
        _pendingAddTrack.value = null
        _editableProviderPlaylists.value = emptyList()
    }

    fun dismissImportPreview() {
        _pendingImportPreview.value = null
    }

    fun handleIncomingShareUri(uri: android.net.Uri) {
        val scheme = uri.scheme?.lowercase()
        if (scheme == "http" || scheme == "https" || scheme == "sonoraremix") {
            handleIncomingShareUrl(uri.toString())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                io.github.jaimepa17.sonoraremix.social.PlaylistPackager.inspectFileUri(getApplication(), uri)
            }.onSuccess { preview ->
                _pendingImportPreview.value = preview
            }.onFailure { err ->
                _snackbarMessages.tryEmit(err.message ?: "No se pudo abrir la playlist compartida")
            }
        }
    }

    fun handleIncomingShareUrl(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val uri = android.net.Uri.parse(trimmed)
                val fragment = uri.fragment.orEmpty()
                val queryD = uri.getQueryParameter("d")
                val idParam = uri.getQueryParameter("id")
                val pathSegments = uri.pathSegments
                val payload = when {
                    fragment.startsWith("d=") ->
                        io.github.jaimepa17.sonoraremix.social.SharedPlaylistPayload.decodeStatelessParam(
                            fragment.removePrefix("d="),
                        )
                    !queryD.isNullOrBlank() ->
                        io.github.jaimepa17.sonoraremix.social.SharedPlaylistPayload.decodeStatelessParam(queryD)
                    !idParam.isNullOrBlank() ->
                        io.github.jaimepa17.sonoraremix.social.ShareApiClient.fetchSharedPlaylist(idParam).getOrThrow()
                    pathSegments.size >= 2 && pathSegments[0] == "s" ->
                        io.github.jaimepa17.sonoraremix.social.ShareApiClient.fetchSharedPlaylist(pathSegments[1]).getOrThrow()
                    else -> error("Enlace de playlist no reconocido")
                }
                io.github.jaimepa17.sonoraremix.social.OfflinePackPreview(
                    payload = payload,
                    isOfflinePack = false,
                    bundledAudioCount = 0,
                    sourceUri = null,
                )
            }.onSuccess { preview ->
                _pendingImportPreview.value = preview
            }.onFailure { err ->
                _snackbarMessages.tryEmit(err.message ?: "No se pudo cargar la playlist compartida")
            }
        }
    }

    fun confirmImportPlaylist(convertSpotifyToYouTube: Boolean) {
        val preview = _pendingImportPreview.value ?: return
        _pendingImportPreview.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val core = SonoraCoreHolder.core()
                val (tracks, lyrics) = if (preview.isOfflinePack && preview.sourceUri != null) {
                    io.github.jaimepa17.sonoraremix.social.PlaylistPackager.extractOfflinePack(
                        getApplication(),
                        preview.sourceUri,
                        preview.payload,
                    )
                } else {
                    val mapped = preview.payload.tracks.map { shared ->
                        val dto = shared.toTrackDto()
                        if (convertSpotifyToYouTube && dto.source == SourceKind.SPOTIFY) {
                            runCatching { core.resolveYoutubeMatch(dto) }.getOrNull() ?: dto
                        } else {
                            dto
                        }
                    }
                    mapped to emptyList()
                }
                core.importSharedPlaylist(preview.payload.name, tracks, lyrics)
            }.onSuccess { created ->
                _snackbarMessages.tryEmit("Playlist \"${created.name}\" importada")
                refreshLibrary()
                refreshHub()
                openPlaylist(created.source, created.id, created.mixed)
            }.onFailure { err ->
                _snackbarMessages.tryEmit(err.readableCoreMessage())
            }
        }
    }

    fun buildOfflinePack(
        playlist: PlaylistDto,
        tracks: List<TrackDto>,
        onProgress: (Int, Int) -> Unit,
    ): java.io.File = io.github.jaimepa17.sonoraremix.social.PlaylistPackager.buildOfflinePack(
        context = getApplication(),
        core = SonoraCoreHolder.core(),
        playlist = playlist,
        tracks = tracks,
        onProgress = onProgress,
    )

    fun createProviderPlaylist(source: SourceKind, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().createProviderPlaylist(source, name) }
                .onSuccess { created ->
                    _snackbarMessages.tryEmit("Playlist \"${created.name}\" creada")
                    refreshLibrary()
                    refreshHub()
                }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun createProviderPlaylistAndAdd(source: SourceKind, name: String, track: TrackDto) {
        _pendingAddTrack.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val core = SonoraCoreHolder.core()
                val created = core.createProviderPlaylist(source, name)
                core.addTrackToProviderPlaylist(source, created.id, track)
                created
            }.onSuccess { created ->
                _snackbarMessages.tryEmit("Añadida a \"${created.name}\"")
                refreshLibrary()
                refreshHub()
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun addTrackToProviderPlaylist(source: SourceKind, playlistId: String, track: TrackDto) {
        _pendingAddTrack.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                SonoraCoreHolder.core().addTrackToProviderPlaylist(source, playlistId, track)
            }.onSuccess {
                _snackbarMessages.tryEmit("Añadida \"${track.title}\" a la playlist")
                refreshLibrary()
                val top = _detailStack.value.lastOrNull()
                if (top is DetailDestination.Playlist && top.id == playlistId && top.source == source) {
                    loadDetail(top)
                }
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun removeTrackFromProviderPlaylist(source: SourceKind, playlistId: String, track: TrackDto) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                SonoraCoreHolder.core()
                    .removeTrackFromProviderPlaylist(source, playlistId, track.id)
            }.onSuccess {
                refreshLibrary()
                val top = _detailStack.value.lastOrNull()
                if (top is DetailDestination.Playlist && top.id == playlistId && top.source == source) {
                    loadDetail(top)
                }
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun renameProviderPlaylist(source: SourceKind, playlistId: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                SonoraCoreHolder.core().renameProviderPlaylist(source, playlistId, name)
            }.onSuccess {
                refreshLibrary()
                refreshHub()
                val top = _detailStack.value.lastOrNull()
                if (top is DetailDestination.Playlist && top.id == playlistId && top.source == source) {
                    loadDetail(top)
                }
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun deleteProviderPlaylist(source: SourceKind, playlistId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().deleteProviderPlaylist(source, playlistId) }
                .onSuccess {
                    _snackbarMessages.tryEmit("Playlist eliminada")
                    val top = _detailStack.value.lastOrNull()
                    if (top is DetailDestination.Playlist && top.id == playlistId && top.source == source) {
                        popDetail()
                    }
                    refreshLibrary()
                    refreshHub()
                }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun createMixedPlaylist(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().createMixedPlaylist(name) }
                .onSuccess { created ->
                    _snackbarMessages.tryEmit("Playlist \"${created.name}\" creada")
                    refreshLibrary()
                    refreshHub()
                }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun renameMixedPlaylist(id: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().renameMixedPlaylist(id, name) }
                .onSuccess {
                    refreshLibrary()
                    refreshHub()
                    val top = _detailStack.value.lastOrNull()
                    if (top is DetailDestination.Playlist && top.id == id) {
                        loadDetail(top)
                    }
                }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun deleteMixedPlaylist(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().deleteMixedPlaylist(id) }
                .onSuccess {
                    _snackbarMessages.tryEmit("Playlist eliminada")
                    val top = _detailStack.value.lastOrNull()
                    if (top is DetailDestination.Playlist && top.id == id) {
                        popDetail()
                    }
                    refreshLibrary()
                    refreshHub()
                }
                .onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun addTrackToMixedPlaylist(playlistId: String, track: TrackDto) {
        _pendingAddTrack.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                SonoraCoreHolder.core().addTracksToMixedPlaylist(playlistId, listOf(track))
            }.onSuccess {
                _snackbarMessages.tryEmit("Añadida \"${track.title}\" a la playlist")
                refreshLibrary()
                refreshHub()
                val top = _detailStack.value.lastOrNull()
                if (top is DetailDestination.Playlist && top.id == playlistId) {
                    loadDetail(top)
                }
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun createMixedPlaylistAndAdd(name: String, track: TrackDto) {
        _pendingAddTrack.value = null
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val core = SonoraCoreHolder.core()
                val created = core.createMixedPlaylist(name)
                core.addTracksToMixedPlaylist(created.id, listOf(track))
                created
            }.onSuccess { created ->
                _snackbarMessages.tryEmit("Añadida a \"${created.name}\"")
                refreshLibrary()
                refreshHub()
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    fun removeTrackFromMixedPlaylist(playlistId: String, track: TrackDto) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                SonoraCoreHolder.core()
                    .removeTrackFromMixedPlaylist(playlistId, track.source, track.id)
            }.onSuccess {
                refreshLibrary()
                val top = _detailStack.value.lastOrNull()
                if (top is DetailDestination.Playlist && top.id == playlistId) {
                    loadDetail(top)
                }
            }.onFailure { _snackbarMessages.tryEmit(it.readableCoreMessage()) }
        }
    }

    private fun loadLyricsFor(track: TrackDto?) {
        lyricsJob?.cancel()
        if (track == null) {
            _lyrics.value = null
            _lyricsLoading.value = false
            return
        }
        lyricsJob = viewModelScope.launch(Dispatchers.IO) {
            _lyricsLoading.value = true
            _lyrics.value = runCatching { SonoraCoreHolder.core().loadLyrics(track) }.getOrNull()
            _lyricsLoading.value = false
        }
    }

    fun showMessage(message: String) {
        _snackbarMessages.tryEmit(message)
    }

    fun refreshLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().recentLogs() }
                .onSuccess { _logs.value = it }
        }
    }

    fun refreshSoloistStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().soloistStatus() }
                .onSuccess { _soloistStatus.value = it }
        }
    }

    fun setupSoloist(apiKey: String) {
        if (_soloistBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _soloistBusy.value = true
            try {
                runCatching { SonoraCoreHolder.core().soloistSetup(apiKey) }
                    .onSuccess { _soloistStatus.value = it }
                    .onFailure { showMessage(it.readableCoreMessage()) }
            } finally {
                _soloistBusy.value = false
            }
        }
    }

    fun setSoloistEnabled(enabled: Boolean) {
        if (_soloistBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _soloistBusy.value = true
            try {
                runCatching { SonoraCoreHolder.core().soloistSetEnabled(enabled) }
                    .onSuccess { _soloistStatus.value = it }
                    .onFailure { showMessage(it.readableCoreMessage()) }
            } finally {
                _soloistBusy.value = false
            }
        }
    }

    fun removeSoloist() {
        if (_soloistBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _soloistBusy.value = true
            try {
                runCatching { SonoraCoreHolder.core().soloistRemove() }
                    .onSuccess {
                        _soloistStatus.value = it
                        showMessage("Spotify Soloist desinstalado")
                    }
                    .onFailure { showMessage(it.readableCoreMessage()) }
            } finally {
                _soloistBusy.value = false
            }
        }
    }

    fun refreshDownloads() {
        viewModelScope.launch(Dispatchers.IO) {
            val core = SonoraCoreHolder.core()
            runCatching { core.downloadedTracks() }.onSuccess { list ->
                _downloadedTracks.value = list
                _downloadedKeys.value = list.mapTo(hashSetOf()) {
                    DownloadQueue.trackKey(it.source, it.id)
                }
            }
            runCatching { core.vaultUsage() }.onSuccess { _vaultUsage.value = it }
        }
    }

    fun downloadTrack(track: TrackDto) {
        downloadTracks(listOf(track), track.title)
    }

    fun removeDownload(track: TrackDto) {
        removeDownload(track.source, track.id)
        showMessage("Descarga eliminada: ${track.title}")
    }

    fun downloadTracks(tracks: List<TrackDto>) {
        if (tracks.isEmpty()) return
        DownloadQueue.enqueue(getApplication(), tracks)
        showMessage("Descarga encolada (${tracks.size})")
    }

    fun removeDownload(source: SourceKind, trackId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().removeDownload(source, trackId) }
                .onSuccess { refreshDownloads() }
                .onFailure { showMessage(it.readableCoreMessage()) }
        }
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        DownloadQueue.setWifiOnly(getApplication(), enabled)
        _wifiOnlyDownloads.value = enabled
    }

    fun setManualOfflineMode(enabled: Boolean) {
        DownloadQueue.setOfflineMode(getApplication(), enabled)
        _manualOfflineMode.value = enabled
        syncOfflineMode()
        showMessage(
            if (enabled) "Modo sin conexión activado"
            else "Modo sin conexión desactivado",
        )
    }

    fun downloadTracks(tracks: List<TrackDto>, label: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val core = SonoraCoreHolder.core()
            val supported = tracks.filter { core.sourceSupportsDownloads(it.source) }
            if (supported.isEmpty()) {
                showMessage("Conecta YouTube Music para habilitar descargas (incluyendo Spotify por coincidencia exacta)")
                return@launch
            }
            val already = _downloadedKeys.value
            val pending = supported.filterNot {
                DownloadQueue.trackKey(it.source, it.id) in already
            }
            if (pending.isEmpty()) {
                showMessage("Ya está todo descargado")
                return@launch
            }
            DownloadQueue.enqueue(getApplication(), pending)
            showMessage("Descargando ${pending.size} canciones de $label")
        }
    }

    fun setDynamicArtworkColors(enabled: Boolean) {
        AppearancePrefs.setDynamicArtworkEnabled(getApplication(), enabled)
        _dynamicArtworkColors.value = enabled
    }

    fun setBrandTheme(theme: BrandTheme) {
        AppearancePrefs.setBrandTheme(getApplication(), theme)
        _brandTheme.value = theme
        if (_syncAppIcon.value) {
            io.github.jaimepa17.sonoraremix.ui.theme.AppIconManager.applyForTheme(getApplication(), theme)
        }
    }

    fun setSyncAppIcon(enabled: Boolean) {
        AppearancePrefs.setSyncAppIcon(getApplication(), enabled)
        _syncAppIcon.value = enabled
        if (enabled) {
            io.github.jaimepa17.sonoraremix.ui.theme.AppIconManager.applyForTheme(
                getApplication(),
                _brandTheme.value,
            )
        }
    }

    fun clearAudioCache() {
        viewModelScope.launch(Dispatchers.IO) {
            SonoraCoreHolder.core().clearAudioCache()
            refreshDownloads()
            showMessage("Caché de audio liberada")
        }
    }

    fun clearDownloads() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().clearDownloads() }
                .onSuccess {
                    refreshDownloads()
                    showMessage("Descargas eliminadas")
                }
                .onFailure { showMessage(it.readableCoreMessage()) }
        }
    }

    fun handleShortcutTarget(target: String) {
        when {
            target == SonoraShortcuts.NAV_SEARCH -> selectDestination(AppDestination.SEARCH)
            target == SonoraShortcuts.NAV_DOWNLOADS -> {
                selectDestination(AppDestination.LIBRARY)
                selectLibraryTab(LibraryTab.DOWNLOADS)
            }
            target.startsWith("${SonoraShortcuts.NAV_MIXED}:") -> {
                val id = target.substringAfter(':')
                selectDestination(AppDestination.LIBRARY)
                openPlaylist(SourceKind.LOCAL, id, mixed = true)
            }
        }
    }

    fun clearLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().clearLogs() }
            _logs.value = emptyList()
        }
    }

    fun appendLog(level: LogLevel, tag: String, message: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().appendLog(level, tag, message) }
            refreshLogs()
        }
    }

    fun checkForUpdates(silent: Boolean = false) {
        if (_updateState.value is UpdateUiState.Checking ||
            _updateState.value is UpdateUiState.Downloading
        ) {
            return
        }
        viewModelScope.launch {
            if (!silent) {
                _updateState.value = UpdateUiState.Checking
            }
            val current = BuildConfig.VERSION_NAME
            runCatching { UpdateManager.checkForUpdate(current) }
                .onSuccess { update ->
                    if (update != null) {
                        _updateState.value = UpdateUiState.Available(update)
                        if (silent) {
                            _snackbarMessages.tryEmit("Nueva versión disponible: v${update.version}")
                        }
                    } else if (!silent) {
                        _updateState.value = UpdateUiState.UpToDate(current)
                    }
                }
                .onFailure { err ->
                    val msg = err.message ?: "No se pudo buscar actualizaciones"
                    appendLog(LogLevel.WARN, "updater", msg)
                    if (!silent) {
                        _updateState.value = UpdateUiState.Error(msg)
                    }
                }
        }
    }

    fun downloadAndInstallUpdate() {
        val current = _updateState.value
        val update = when (current) {
            is UpdateUiState.Available -> current.update
            is UpdateUiState.Error -> return
            else -> return
        }
        viewModelScope.launch {
            _updateState.value = UpdateUiState.Downloading(update, 0f)
            runCatching {
                UpdateManager.downloadApk(getApplication(), update) { progress ->
                    _updateState.value = UpdateUiState.Downloading(update, progress)
                }
            }.onSuccess { apkFile ->
                _updateState.value = UpdateUiState.ReadyToInstall(update, apkFile)
                val launched = runCatching {
                    UpdateManager.installApk(getApplication(), apkFile)
                }.getOrElse { err ->
                    appendLog(LogLevel.ERROR, "updater", "installApk failed: ${err.message}")
                    _snackbarMessages.tryEmit("No se pudo abrir el instalador: ${err.message}")
                    false
                }
                if (!launched) {
                    _snackbarMessages.tryEmit(
                        "Activa 'Instalar aplicaciones desconocidas' y vuelve a pulsar Instalar",
                    )
                }
            }.onFailure { err ->
                val msg = err.message ?: "Error al descargar la actualización"
                appendLog(LogLevel.ERROR, "updater", msg)
                _updateState.value = UpdateUiState.Error(msg)
            }
        }
    }

    fun installPendingUpdate() {
        val ready = _updateState.value as? UpdateUiState.ReadyToInstall ?: return
        runCatching {
            val launched = UpdateManager.installApk(getApplication(), ready.apkFile)
            if (!launched) {
                _snackbarMessages.tryEmit(
                    "Activa 'Instalar aplicaciones desconocidas' y vuelve a pulsar Instalar",
                )
            }
        }.onFailure { err ->
            appendLog(LogLevel.ERROR, "updater", "installPendingUpdate failed: ${err.message}")
            _snackbarMessages.tryEmit("No se pudo abrir el instalador: ${err.message}")
        }
    }
}
