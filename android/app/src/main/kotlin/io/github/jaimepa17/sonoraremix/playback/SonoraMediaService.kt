package io.github.jaimepa17.sonoraremix.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.jaimepa17.sonoraremix.MainActivity
import io.github.jaimepa17.sonoraremix.R
import io.github.jaimepa17.sonoraremix.core.SonoraCoreHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import uniffi.sonora_android_core.PlaybackSnapshot
import uniffi.sonora_android_core.PlaybackStatus
import uniffi.sonora_android_core.RepeatMode
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground Media3 library service bridging Android media notifications, lock-screen controls,
 * audio focus, headphone disconnect handling, and Android Auto browse roots to Rust `SonoraCore`.
 */
@OptIn(UnstableApi::class)
class SonoraMediaService : MediaLibraryService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var audioManager: AudioManager
    private lateinit var audioFocusRequest: AudioFocusRequest
    private lateinit var player: SonoraSimplePlayer
    private var mediaLibrarySession: MediaLibrarySession? = null

    @Volatile
    private var resumeOnFocusGain = false

    @Volatile
    private var hasAudioFocus = false

    private var noisyReceiverRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var initialDeviceCallbackSeen = false
    private val routeChangeRunnable = Runnable {
        serviceScope.launch(Dispatchers.IO) {
            runCatching { SonoraCoreHolder.core().notifyAudioRouteChanged() }
        }
    }
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (!initialDeviceCallbackSeen) {
                initialDeviceCallbackSeen = true
                return
            }
            if (addedDevices.any { it.isSink }) {
                mainHandler.removeCallbacks(routeChangeRunnable)
                mainHandler.postDelayed(routeChangeRunnable, 350L)
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { it.isSink }) {
                mainHandler.removeCallbacks(routeChangeRunnable)
                mainHandler.postDelayed(routeChangeRunnable, 350L)
            }
        }
    }
    private val browseCache = ConcurrentHashMap<String, Pair<List<TrackDto>, Int>>()
    private val searchResultsCache = ConcurrentHashMap<String, List<TrackDto>>()

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                resumeOnFocusGain = false
                dispatchCore { it.pause() }
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                dispatchCore { it.pause() }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                val status = SonoraCoreHolder.playback.value.status
                val active = status == PlaybackStatus.PLAYING || status == PlaybackStatus.LOADING
                resumeOnFocusGain = active
                if (active) {
                    dispatchCore { it.pause() }
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                dispatchCore { it.setDucking(true) }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                dispatchCore { core ->
                    core.setDucking(false)
                    if (resumeOnFocusGain) {
                        resumeOnFocusGain = false
                        core.play()
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        SonoraCoreHolder.initialize(applicationContext)

        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val platformAttrs = PlatformAudioAttributes.Builder()
            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(platformAttrs)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener, Handler(Looper.getMainLooper()))
            .build()

        player = SonoraSimplePlayer(Looper.getMainLooper())

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, player, BrowseCallback())
            .setSessionActivity(sessionActivity)
            .build()

        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyReceiverRegistered = true
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val status = SonoraCoreHolder.playback.value.status
        if (status != PlaybackStatus.PLAYING && status != PlaybackStatus.LOADING) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(routeChangeRunnable)
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        abandonAudioFocus()
        mediaLibrarySession?.run {
            release()
            mediaLibrarySession = null
        }
        player.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val granted = audioManager.requestAudioFocus(audioFocusRequest) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        hasAudioFocus = granted
        return granted
    }

    private fun abandonAudioFocus() {
        runCatching { audioManager.abandonAudioFocusRequest(audioFocusRequest) }
        hasAudioFocus = false
        resumeOnFocusGain = false
    }

    private fun dispatchCore(block: (uniffi.sonora_android_core.SonoraCore) -> Unit) {
        serviceScope.launch(Dispatchers.IO) {
            runCatching { block(SonoraCoreHolder.core()) }
        }
    }

    private inner class SonoraSimplePlayer(looper: Looper) : SimpleBasePlayer(looper) {
        private val playerCommands = Player.Commands.Builder()
            .addAll(
                COMMAND_PLAY_PAUSE,
                COMMAND_PREPARE,
                COMMAND_STOP,
                COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                COMMAND_SEEK_TO_DEFAULT_POSITION,
                COMMAND_SEEK_TO_MEDIA_ITEM,
                COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                COMMAND_SEEK_TO_NEXT,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                COMMAND_SET_SHUFFLE_MODE,
                COMMAND_SET_REPEAT_MODE,
                COMMAND_GET_CURRENT_MEDIA_ITEM,
                COMMAND_GET_TIMELINE,
                COMMAND_GET_METADATA,
                COMMAND_GET_AUDIO_ATTRIBUTES,
                COMMAND_GET_VOLUME,
                COMMAND_SET_VOLUME,
                COMMAND_SET_MEDIA_ITEM,
                COMMAND_CHANGE_MEDIA_ITEMS,
            )
            .build()

        private val mediaAudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        init {
            serviceScope.launch {
                SonoraCoreHolder.playback.collect { snapshot ->
                    if (snapshot.status == PlaybackStatus.PLAYING ||
                        snapshot.status == PlaybackStatus.LOADING
                    ) {
                        requestAudioFocus()
                    }
                    updateCustomLayout(snapshot)
                    invalidateState()
                }
            }
        }

        override fun getState(): State {
            val snapshot: PlaybackSnapshot = SonoraCoreHolder.playback.value
            val items = snapshot.queue.mapIndexed { idx, track ->
                trackToMediaItemData(track, idx)
            }
            val safeIndex = if (items.isEmpty()) {
                C.INDEX_UNSET
            } else {
                (snapshot.queueIndex?.toInt() ?: 0).coerceIn(0, items.lastIndex)
            }

            // SimpleBasePlayer invariants: empty playlist only in IDLE/ENDED; playerError only in IDLE.
            val playbackState = when {
                items.isEmpty() -> STATE_IDLE
                snapshot.status == PlaybackStatus.PLAYING ||
                    snapshot.status == PlaybackStatus.PAUSED -> STATE_READY
                snapshot.status == PlaybackStatus.LOADING -> STATE_BUFFERING
                else -> STATE_IDLE
            }
            val playWhenReady = items.isNotEmpty() &&
                (snapshot.status == PlaybackStatus.PLAYING ||
                    snapshot.status == PlaybackStatus.LOADING)

            val repeatMode = when (snapshot.repeat) {
                RepeatMode.OFF -> REPEAT_MODE_OFF
                RepeatMode.ALL -> REPEAT_MODE_ALL
                RepeatMode.ONE -> REPEAT_MODE_ONE
            }

            val builder = State.Builder()
                .setAvailableCommands(playerCommands)
                .setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(playbackState)
                .setIsLoading(playbackState == STATE_BUFFERING)
                .setRepeatMode(repeatMode)
                .setShuffleModeEnabled(snapshot.shuffle)
                .setAudioAttributes(mediaAudioAttributes)
                .setVolume(snapshot.volume.coerceIn(0f, 1f))
                .setPlaylist(items)
                .setCurrentMediaItemIndex(safeIndex)
                .setContentPositionMs(snapshot.positionMs.toLong().coerceAtLeast(0L))

            if (playbackState == STATE_IDLE &&
                snapshot.status == PlaybackStatus.ERROR &&
                !snapshot.error.isNullOrBlank()
            ) {
                builder.setPlayerError(
                    PlaybackException(
                        snapshot.error,
                        null,
                        PlaybackException.ERROR_CODE_UNSPECIFIED,
                    ),
                )
            }

            return builder.build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            if (playWhenReady) {
                if (requestAudioFocus()) {
                    dispatchCore { core ->
                        core.setDucking(false)
                        core.play()
                    }
                }
            } else {
                resumeOnFocusGain = false
                dispatchCore { it.pause() }
            }
            return Futures.immediateVoidFuture()
        }

        override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

        override fun handleStop(): ListenableFuture<*> {
            abandonAudioFocus()
            dispatchCore { it.stop() }
            return Futures.immediateVoidFuture()
        }

        override fun handleRelease(): ListenableFuture<*> {
            abandonAudioFocus()
            return Futures.immediateVoidFuture()
        }

        override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
            val mode = when (repeatMode) {
                REPEAT_MODE_ONE -> RepeatMode.ONE
                REPEAT_MODE_ALL -> RepeatMode.ALL
                else -> RepeatMode.OFF
            }
            dispatchCore { it.setRepeat(mode) }
            return Futures.immediateVoidFuture()
        }

        override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
            dispatchCore { it.setShuffle(shuffleModeEnabled) }
            return Futures.immediateVoidFuture()
        }

        override fun handleSetVolume(volume: Float, volumeFlags: Int): ListenableFuture<*> {
            dispatchCore { it.setVolume(volume.coerceIn(0f, 1f)) }
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(
            mediaItemIndex: Int,
            positionMs: Long,
            seekCommand: Int,
        ): ListenableFuture<*> {
            when (seekCommand) {
                COMMAND_SEEK_TO_NEXT,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> {
                    dispatchCore { it.nextTrack() }
                }

                COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> {
                    dispatchCore { it.previousTrack() }
                }

                else -> {
                    val currentIndex = SonoraCoreHolder.playback.value.queueIndex?.toInt()
                    if (mediaItemIndex != C.INDEX_UNSET && mediaItemIndex != currentIndex) {
                        dispatchCore { it.jumpToQueueIndex(mediaItemIndex.toUInt()) }
                    } else if (positionMs != C.TIME_UNSET) {
                        dispatchCore { it.seekTo(positionMs.coerceAtLeast(0L).toULong()) }
                    }
                }
            }
            return Futures.immediateVoidFuture()
        }

        override fun handleSetMediaItems(
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<*> {
            val target = mediaItems.getOrNull(startIndex.coerceAtLeast(0))
                ?: mediaItems.firstOrNull()
                ?: return Futures.immediateVoidFuture()
            val cached = browseCache[target.mediaId]
            if (cached != null) {
                requestAudioFocus()
                val (tracks, idx) = cached
                dispatchCore { core ->
                    core.playTracks(tracks, idx.toUInt())
                }
            } else if (target.mediaId.startsWith(MIXED_TRACK_PREFIX)) {
                val parts = target.mediaId.removePrefix(MIXED_TRACK_PREFIX).split(":")
                val playlistId = parts.getOrNull(0)
                val idx = parts.getOrNull(1)?.toIntOrNull() ?: 0
                if (playlistId != null) {
                    requestAudioFocus()
                    dispatchCore { core ->
                        val tracks = core.playlistDetail(SourceKind.LOCAL, playlistId).tracks
                        if (tracks.isNotEmpty()) {
                            core.playTracks(tracks, idx.coerceIn(0, tracks.lastIndex).toUInt())
                        }
                    }
                }
            }
            return Futures.immediateVoidFuture()
        }
    }

    private fun updateCustomLayout(snapshot: PlaybackSnapshot) {
        val session = mediaLibrarySession ?: return
        val buttons = mutableListOf<CommandButton>()
        buttons += CommandButton.Builder(
            if (snapshot.shuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF,
        )
            .setDisplayName(if (snapshot.shuffle) "Aleatorio activado" else "Aleatorio")
            .setCustomIconResId(
                if (snapshot.shuffle) R.drawable.ic_aa_shuffle_on else R.drawable.ic_aa_shuffle_off,
            )
            .setSessionCommand(SessionCommand(ACTION_SHUFFLE, Bundle.EMPTY))
            .build()

        val (repeatIcon, repeatRes, repeatLabel) = when (snapshot.repeat) {
            RepeatMode.ONE -> Triple(CommandButton.ICON_REPEAT_ONE, R.drawable.ic_aa_repeat_one, "Repetir una")
            RepeatMode.ALL -> Triple(CommandButton.ICON_REPEAT_ALL, R.drawable.ic_aa_repeat_all, "Repetir todo")
            RepeatMode.OFF -> Triple(CommandButton.ICON_REPEAT_OFF, R.drawable.ic_aa_repeat_off, "Repetir")
        }
        buttons += CommandButton.Builder(repeatIcon)
            .setDisplayName(repeatLabel)
            .setCustomIconResId(repeatRes)
            .setSessionCommand(SessionCommand(ACTION_REPEAT, Bundle.EMPTY))
            .build()

        if (snapshot.canDjNext) {
            buttons += CommandButton.Builder(CommandButton.ICON_NEXT)
                .setDisplayName("Siguiente sección DJ")
                .setCustomIconResId(R.drawable.ic_aa_dj_next)
                .setSessionCommand(SessionCommand(ACTION_DJ_NEXT, Bundle.EMPTY))
                .build()
        }
        session.setCustomLayout(buttons)
    }

    private inner class BrowseCallback : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(SessionCommand(ACTION_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(ACTION_REPEAT, Bundle.EMPTY))
                .add(SessionCommand(ACTION_DJ_NEXT, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_SHUFFLE -> dispatchCore { it.setShuffle(!SonoraCoreHolder.playback.value.shuffle) }
                ACTION_REPEAT -> dispatchCore { it.cycleRepeat() }
                ACTION_DJ_NEXT -> dispatchCore { it.djNextSection() }
                else -> return super.onCustomCommand(session, controller, customCommand, args)
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            serviceScope.future(Dispatchers.IO) {
                val snap = SonoraCoreHolder.playback.value
                val tracks = if (snap.queue.isNotEmpty()) {
                    snap.queue
                } else {
                    runCatching { SonoraCoreHolder.core().recentPlays(25u) }.getOrDefault(emptyList())
                }
                val startIdx = (snap.queueIndex?.toInt() ?: 0).coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
                val items = tracks.mapIndexed { idx, track ->
                    val id = "resume:$idx"
                    browseCache[id] = tracks to idx
                    trackToBrowseItem(id, track)
                }
                MediaSession.MediaItemsWithStartPosition(
                    items,
                    startIdx,
                    snap.positionMs.toLong().coerceAtLeast(0L),
                )
            }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val extras = Bundle().apply {
                putInt(
                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_GRID_ITEM,
                )
                putInt(
                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                )
                putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
                putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
            }
            val rootParams = LibraryParams.Builder().setExtras(extras).build()
            val root = browsableFolderItem(
                mediaId = ROOT_ID,
                title = "Sonora Remix",
                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            )
            return Futures.immediateFuture(LibraryResult.ofItem(root, rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            serviceScope.future(Dispatchers.IO) {
                val core = SonoraCoreHolder.core()
                val items = when {
                    parentId == ROOT_ID -> listOf(
                        browsableFolderItem(
                            mediaId = RECENTS_ID,
                            title = "Recientes",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                            iconResId = R.drawable.ic_aa_recents,
                        ),
                        browsableFolderItem(
                            mediaId = MIXED_PLAYLISTS_ID,
                            title = "Playlists mixtas",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                            iconResId = R.drawable.ic_aa_playlists,
                        ),
                        browsableFolderItem(
                            mediaId = PLAYLISTS_ID,
                            title = "Playlists",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                            iconResId = R.drawable.ic_aa_playlists,
                        ),
                        browsableFolderItem(
                            mediaId = LOCAL_SONGS_ID,
                            title = "Música local",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                            iconResId = R.drawable.ic_aa_local,
                        ),
                        browsableFolderItem(
                            mediaId = DOWNLOADS_ID,
                            title = "Descargas",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                            iconResId = R.drawable.ic_aa_downloads,
                        ),
                    )

                    parentId == RECENTS_ID -> {
                        val tracks = core.recentPlays(25u)
                        cacheTrackItems("recents", tracks)
                    }

                    parentId == MIXED_PLAYLISTS_ID ->
                        core.listMixedPlaylists().map { pl ->
                            browsableFolderItem(
                                mediaId = "$MIXED_PLAYLIST_PREFIX${pl.id}",
                                title = pl.name,
                                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                                artworkUrl = pl.coverUrl,
                            )
                        }

                    parentId == PLAYLISTS_ID -> {
                        val spotify = runCatching { core.libraryPlaylists(SourceKind.SPOTIFY) }.getOrDefault(emptyList())
                        val youtube = runCatching { core.libraryPlaylists(SourceKind.YOU_TUBE) }.getOrDefault(emptyList())
                        (spotify + youtube).map { pl ->
                            browsableFolderItem(
                                mediaId = "$PLAYLIST_PREFIX${pl.source.name}:${pl.id}",
                                title = pl.name,
                                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                                artworkUrl = pl.coverUrl,
                            )
                        }
                    }

                    parentId == LOCAL_SONGS_ID -> {
                        val tracks = runCatching { core.libraryTracks(SourceKind.LOCAL) }.getOrDefault(emptyList())
                        cacheTrackItems("local", tracks)
                    }

                    parentId == DOWNLOADS_ID -> {
                        val tracks = runCatching { core.downloadedTracks() }.getOrDefault(emptyList())
                        cacheTrackItems("downloads", tracks)
                    }

                    parentId.startsWith(MIXED_PLAYLIST_PREFIX) -> {
                        val playlistId = parentId.removePrefix(MIXED_PLAYLIST_PREFIX)
                        val tracks = runCatching {
                            core.playlistDetail(SourceKind.LOCAL, playlistId).tracks
                        }.getOrDefault(emptyList())
                        cacheTrackItems("mixed:$playlistId", tracks)
                    }

                    parentId.startsWith(PLAYLIST_PREFIX) -> {
                        val raw = parentId.removePrefix(PLAYLIST_PREFIX)
                        val sep = raw.indexOf(':')
                        if (sep > 0) {
                            val source = runCatching { SourceKind.valueOf(raw.substring(0, sep)) }.getOrNull()
                            val playlistId = raw.substring(sep + 1)
                            val tracks = if (source != null) {
                                runCatching { core.playlistDetail(source, playlistId).tracks }.getOrDefault(emptyList())
                            } else {
                                emptyList()
                            }
                            cacheTrackItems("playlist:$raw", tracks)
                        } else {
                            emptyList()
                        }
                    }

                    else -> emptyList()
                }
                val isGrid = parentId == MIXED_PLAYLISTS_ID || parentId == PLAYLISTS_ID
                val styleExtras = Bundle().apply {
                    putInt(
                        MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                        if (isGrid) {
                            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
                        } else {
                            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
                        },
                    )
                    putInt(
                        MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                        MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                    )
                }
                LibraryResult.ofItemList(
                    ImmutableList.copyOf(items),
                    LibraryParams.Builder().setExtras(styleExtras).build(),
                )
            }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val cached = browseCache[mediaId]
            if (cached != null) {
                val (tracks, idx) = cached
                val track = tracks.getOrNull(idx)
                if (track != null) {
                    return Futures.immediateFuture(LibraryResult.ofItem(trackToBrowseItem(mediaId, track), null))
                }
            }
            return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(mediaItems)

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> =
            serviceScope.future(Dispatchers.IO) {
                val tracks = runCatching { SonoraCoreHolder.core().search(query, null).tracks }
                    .getOrDefault(emptyList())
                searchResultsCache[query] = tracks
                session.notifySearchResultChanged(browser, query, tracks.size, params)
                LibraryResult.ofVoid(params)
            }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val tracks = searchResultsCache[query].orEmpty()
            val from = (page * pageSize).coerceAtMost(tracks.size)
            val to = ((page + 1) * pageSize).coerceAtMost(tracks.size)
            val slice = tracks.subList(from, to)
            val items = slice.mapIndexed { offset, track ->
                val globalIdx = from + offset
                val mediaId = "search:${query.hashCode()}:$globalIdx"
                browseCache[mediaId] = tracks to globalIdx
                trackToBrowseItem(mediaId, track)
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
        }
    }

    private fun cacheTrackItems(prefix: String, tracks: List<TrackDto>): List<MediaItem> =
        tracks.mapIndexed { idx, track ->
            val mediaId = "$prefix:$idx"
            browseCache[mediaId] = tracks to idx
            trackToBrowseItem(mediaId, track)
        }

    private companion object {
        const val ROOT_ID = "sonora_root"
        const val RECENTS_ID = "sonora_recents"
        const val MIXED_PLAYLISTS_ID = "sonora_mixed_playlists"
        const val PLAYLISTS_ID = "sonora_playlists"
        const val LOCAL_SONGS_ID = "sonora_local_songs"
        const val DOWNLOADS_ID = "sonora_downloads"
        const val MIXED_PLAYLIST_PREFIX = "sonora_mixed_playlist:"
        const val PLAYLIST_PREFIX = "sonora_playlist:"
        const val MIXED_TRACK_PREFIX = "mixed:"
        const val ACTION_SHUFFLE = "io.github.jaimepa17.sonoraremix.ACTION_SHUFFLE"
        const val ACTION_REPEAT = "io.github.jaimepa17.sonoraremix.ACTION_REPEAT"
        const val ACTION_DJ_NEXT = "io.github.jaimepa17.sonoraremix.ACTION_DJ_NEXT"

        fun toArtworkUri(raw: String?): Uri? =
            raw?.takeIf { it.isNotBlank() }?.let { value ->
                if (value.startsWith("/")) Uri.fromFile(File(value)) else Uri.parse(value)
            }

        fun toArtworkUri(context: Context, raw: String?): Uri? =
            raw?.takeIf { it.isNotBlank() }?.let { value ->
                if (value.startsWith("/")) {
                    runCatching {
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            File(value),
                        )
                        context.grantUriPermission(
                            "com.google.android.projection.gearhead",
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                        context.grantUriPermission(
                            "com.android.systemui",
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                        uri
                    }.getOrNull() ?: Uri.fromFile(File(value))
                } else {
                    Uri.parse(value)
                }
            }

        fun browsableFolderItem(
            mediaId: String,
            title: String,
            mediaType: Int,
            artworkUrl: String? = null,
            iconResId: Int? = null,
        ): MediaItem {
            val resolvedUri = if (iconResId != null) {
                Uri.parse("android.resource://io.github.jaimepa17.sonoraremix/$iconResId")
            } else {
                artworkUrl?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
            }
            val metadata = MediaMetadata.Builder()
                .setTitle(title)
                .setArtworkUri(resolvedUri)
                .setMediaType(mediaType)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .build()
            return MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(metadata)
                .build()
        }

        fun trackToBrowseItem(mediaId: String, track: TrackDto): MediaItem {
            val extras = Bundle().apply {
                if (track.explicit) {
                    putLong(
                        MediaConstants.EXTRAS_KEY_IS_EXPLICIT,
                        MediaConstants.EXTRAS_VALUE_ATTRIBUTE_PRESENT,
                    )
                }
            }
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artists)
                .setAlbumTitle(track.album)
                .setArtworkUri(track.coverUrl?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
                .setExtras(extras)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build()
            return MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(metadata)
                .build()
        }

        fun trackToMediaItemData(track: TrackDto, index: Int): SimpleBasePlayer.MediaItemData {
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artists)
                .setAlbumTitle(track.album)
                .setArtworkUri(toArtworkUri(track.coverUrl))
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setIsPlayable(true)
                .build()
            val mediaId = "${track.source.name}:${track.id}"
            val item = MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(metadata)
                .build()
            val durationMs = track.durationMs.toLong().coerceAtLeast(0L)
            val durationUs = if (durationMs > 0L) durationMs * 1000L else C.TIME_UNSET
            return SimpleBasePlayer.MediaItemData.Builder("$mediaId:$index")
                .setMediaItem(item)
                .setMediaMetadata(metadata)
                .setDurationUs(durationUs)
                .setIsSeekable(durationMs > 0L)
                .build()
        }
    }
}
