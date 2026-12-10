package io.github.jaimepa17.sonoraremix.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.jaimepa17.sonoraremix.MainActivity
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
    }

    private inner class BrowseCallback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = browsableFolderItem(
                mediaId = ROOT_ID,
                title = "Sonora Remix",
                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            )
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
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
                            title = "Escuchados recientemente",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                        ),
                        browsableFolderItem(
                            mediaId = MIXED_PLAYLISTS_ID,
                            title = "Playlists mixtas",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                        ),
                    )

                    parentId == RECENTS_ID ->
                        core.recentPlays(25u).map(::trackToBrowseItem)

                    parentId == MIXED_PLAYLISTS_ID ->
                        core.listMixedPlaylists().map { pl ->
                            browsableFolderItem(
                                mediaId = "$MIXED_PLAYLIST_PREFIX${pl.id}",
                                title = pl.name,
                                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                                artworkUrl = pl.coverUrl,
                            )
                        }

                    parentId.startsWith(MIXED_PLAYLIST_PREFIX) -> {
                        val playlistId = parentId.removePrefix(MIXED_PLAYLIST_PREFIX)
                        runCatching {
                            core.playlistDetail(SourceKind.LOCAL, playlistId).tracks
                        }.getOrDefault(emptyList()).map(::trackToBrowseItem)
                    }

                    else -> emptyList()
                }
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }
    }

    private companion object {
        const val ROOT_ID = "sonora_root"
        const val RECENTS_ID = "sonora_recents"
        const val MIXED_PLAYLISTS_ID = "sonora_mixed_playlists"
        const val MIXED_PLAYLIST_PREFIX = "sonora_mixed_playlist:"

        fun toArtworkUri(raw: String?): Uri? =
            raw?.takeIf { it.isNotBlank() }?.let { value ->
                if (value.startsWith("/")) Uri.fromFile(File(value)) else Uri.parse(value)
            }

        fun browsableFolderItem(
            mediaId: String,
            title: String,
            mediaType: Int,
            artworkUrl: String? = null,
        ): MediaItem {
            val metadata = MediaMetadata.Builder()
                .setTitle(title)
                .setArtworkUri(toArtworkUri(artworkUrl))
                .setMediaType(mediaType)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .build()
            return MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(metadata)
                .build()
        }

        fun trackToBrowseItem(track: TrackDto): MediaItem {
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artists)
                .setAlbumTitle(track.album)
                .setArtworkUri(toArtworkUri(track.coverUrl))
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build()
            return MediaItem.Builder()
                .setMediaId("track:${track.source.name}:${track.id}")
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
