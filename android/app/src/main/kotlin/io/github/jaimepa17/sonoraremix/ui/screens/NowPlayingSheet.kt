package io.github.jaimepa17.sonoraremix.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jaimepa17.sonoraremix.playback.AudioOutputDialog
import io.github.jaimepa17.sonoraremix.playback.listAudioOutputs
import io.github.jaimepa17.sonoraremix.playback.openSystemOutputSwitcher
import io.github.jaimepa17.sonoraremix.ui.components.ArtworkImage
import io.github.jaimepa17.sonoraremix.ui.components.SourceBadge
import io.github.jaimepa17.sonoraremix.ui.components.WavyMusicScrubber
import io.github.jaimepa17.sonoraremix.ui.format.PlaybackFormatters
import io.github.jaimepa17.sonoraremix.ui.theme.ArtworkColors
import io.github.jaimepa17.sonoraremix.ui.theme.rememberArtworkColors
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import uniffi.sonora_android_core.LyricsDto
import uniffi.sonora_android_core.PlaybackSnapshot
import uniffi.sonora_android_core.PlaybackStatus
import uniffi.sonora_android_core.RepeatMode
import uniffi.sonora_android_core.TrackDto

private enum class NowPlayingMode {
    PLAYER,
    QUEUE,
    LYRICS,
}

/**
 * Full-screen in-window Now Playing overlay with WCAG-checked dynamic artwork colors,
 * morphing Play/Pause control, compact mode switcher (Lyrics / Audio Output / Queue),
 * and word-by-word karaoke lyrics.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun NowPlayingSheet(
    snapshot: PlaybackSnapshot,
    positionFlow: StateFlow<Long>,
    lyrics: LyricsDto?,
    lyricsLoading: Boolean,
    dynamicArtworkColors: Boolean,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onDjNextSection: () -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onRemoveQueueIndex: (Int) -> Unit,
    onAddToMixedPlaylist: (TrackDto) -> Unit,
    onStartRadio: (TrackDto) -> Unit = {},
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    onDismiss: () -> Unit,
) {
    var mode by remember { mutableStateOf(NowPlayingMode.PLAYER) }
    val artworkColors = rememberArtworkColors(
        coverUrl = snapshot.currentTrack?.coverUrl,
        enabled = dynamicArtworkColors,
    )
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val dragOffsetY = remember { Animatable(0f) }
    var showAudioOutputs by remember { mutableStateOf(false) }

    if (showAudioOutputs) {
        AudioOutputDialog(
            devices = remember { listAudioOutputs(context) },
            onOpenSystemSwitcher = { openSystemOutputSwitcher(context) },
            onDismiss = { showAudioOutputs = false },
        )
    }

    CompositionLocalProvider(LocalContentColor provides artworkColors.onSurface) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = dragOffsetY.value
                    val shrink = (dragOffsetY.value / 1400f).coerceIn(0f, 0.08f)
                    scaleX = 1f - shrink
                    scaleY = 1f - shrink
                }
                .pointerInput(mode) {
                    if (mode != NowPlayingMode.PLAYER) return@pointerInput
                    detectVerticalDragGestures(
                        onVerticalDrag = { _, dragAmount ->
                            val next = (dragOffsetY.value + dragAmount).coerceAtLeast(0f)
                            scope.launch { dragOffsetY.snapTo(next) }
                        },
                        onDragEnd = {
                            if (dragOffsetY.value > 220f) {
                                onDismiss()
                            } else {
                                scope.launch {
                                    dragOffsetY.animateTo(
                                        0f,
                                        spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                    )
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                dragOffsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMedium))
                            }
                        },
                    )
                }
                .background(
                    Brush.verticalGradient(
                        listOf(artworkColors.backgroundTop, artworkColors.backgroundBottom),
                    ),
                )
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .pointerInput(Unit) {
                    var totalDrag = 0f
                    detectVerticalDragGestures(
                        onDragStart = { totalDrag = 0f },
                        onVerticalDrag = { _, dragAmount -> totalDrag += dragAmount },
                        onDragEnd = {
                            if (totalDrag > 160f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onDismiss()
                            }
                        },
                    )
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Minimizar reproductor",
                        tint = artworkColors.onSurface,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "REPRODUCIENDO",
                        style = MaterialTheme.typography.labelSmall,
                        color = artworkColors.onSurfaceMuted,
                    )
                    snapshot.currentTrack?.let { SourceBadge(source = it.source) }
                }
                val current = snapshot.currentTrack
                if (current != null) {
                    IconButton(onClick = { onAddToMixedPlaylist(current) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                            contentDescription = "Añadir a playlist mixta",
                            tint = artworkColors.onSurface,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.size(48.dp))
                }
            }

            val miniTrack = snapshot.currentTrack
            if (mode != NowPlayingMode.PLAYER && miniTrack != null) {
                val track = miniTrack
                val isPlaying = snapshot.status == PlaybackStatus.PLAYING ||
                    snapshot.status == PlaybackStatus.LOADING
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(artworkColors.surfacePill)
                        .clickable { mode = NowPlayingMode.PLAYER }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ArtworkImage(
                        url = track.coverUrl,
                        contentDescription = track.title,
                        modifier = Modifier.size(40.dp),
                        cornerRadius = 8.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = artworkColors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = track.artists,
                            style = MaterialTheme.typography.bodySmall,
                            color = artworkColors.onSurfaceMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onTogglePlayPause) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pausar" else "Reproducir",
                            tint = artworkColors.onSurface,
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                AnimatedContent(targetState = mode, label = "nowPlayingMode") { currentMode ->
                    when (currentMode) {
                        NowPlayingMode.PLAYER -> PlayerTabContent(
                            snapshot = snapshot,
                            positionFlow = positionFlow,
                            artworkColors = artworkColors,
                            onTogglePlayPause = onTogglePlayPause,
                            onPrevious = onPrevious,
                            onNext = onNext,
                            onSeekTo = onSeekTo,
                            onToggleShuffle = onToggleShuffle,
                            onCycleRepeat = onCycleRepeat,
                            onDjNextSection = onDjNextSection,
                            onStartRadio = onStartRadio,
                            sharedTransitionScope = sharedTransitionScope,
                            animatedVisibilityScope = animatedVisibilityScope,
                        )

                        NowPlayingMode.QUEUE -> QueueTabContent(
                            snapshot = snapshot,
                            artworkColors = artworkColors,
                            onJumpToQueueIndex = onJumpToQueueIndex,
                            onRemoveQueueIndex = onRemoveQueueIndex,
                        )

                        NowPlayingMode.LYRICS -> LyricsTabContent(
                            lyrics = lyrics,
                            isLoading = lyricsLoading,
                            positionFlow = positionFlow,
                            artworkColors = artworkColors,
                            onSeekTo = onSeekTo,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModePillButton(
                    icon = Icons.Rounded.Lyrics,
                    label = "Letras",
                    selected = mode == NowPlayingMode.LYRICS,
                    artworkColors = artworkColors,
                    onClick = {
                        mode = if (mode == NowPlayingMode.LYRICS) NowPlayingMode.PLAYER else NowPlayingMode.LYRICS
                    },
                )
                ModePillButton(
                    icon = Icons.Rounded.Headphones,
                    label = "Salida",
                    selected = false,
                    artworkColors = artworkColors,
                    onClick = { showAudioOutputs = true },
                )
                ModePillButton(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    label = "Cola (${snapshot.queue.size})",
                    selected = mode == NowPlayingMode.QUEUE,
                    artworkColors = artworkColors,
                    onClick = {
                        mode = if (mode == NowPlayingMode.QUEUE) NowPlayingMode.PLAYER else NowPlayingMode.QUEUE
                    },
                )
            }
        }
    }
}

@Composable
private fun ModePillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    artworkColors: ArtworkColors,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) artworkColors.accent else artworkColors.surfacePill,
        contentColor = if (selected) artworkColors.onAccent else artworkColors.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun PlayerTabContent(
    snapshot: PlaybackSnapshot,
    positionFlow: StateFlow<Long>,
    artworkColors: ArtworkColors,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onDjNextSection: () -> Unit,
    onStartRadio: (TrackDto) -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
) {
    val track = snapshot.currentTrack
    val durationMs = snapshot.durationMs.toLong().coerceAtLeast(0L)
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        if (track == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Nada reproduciéndose en este momento",
                    style = MaterialTheme.typography.titleMedium,
                    color = artworkColors.onSurfaceMuted,
                )
            }
            return@Column
        }

        val isPlaying = snapshot.status == PlaybackStatus.PLAYING ||
            snapshot.status == PlaybackStatus.LOADING
        val coverScale by animateFloatAsState(
            targetValue = if (isPlaying) 1.0f else 0.90f,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 260f),
            label = "coverScale",
        )

        AnimatedContent(
            targetState = track,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "coverArt",
            modifier = Modifier
                .widthIn(max = 320.dp)
                .fillMaxWidth(0.84f)
                .aspectRatio(1f)
                .graphicsLayer {
                    scaleX = coverScale
                    scaleY = coverScale
                }
                .pointerInput(track.id) {
                    var drag = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { drag = 0f },
                        onHorizontalDrag = { _, d -> drag += d },
                        onDragEnd = {
                            if (drag < -90f) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onNext()
                            } else if (drag > 90f) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPrevious()
                            }
                        },
                    )
                },
        ) { currentTrack ->
            val sharedMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
                with(sharedTransitionScope) {
                    Modifier.sharedElement(
                        sharedContentState = rememberSharedContentState(key = "player_artwork"),
                        animatedVisibilityScope = animatedVisibilityScope,
                    )
                }
            } else {
                Modifier
            }
            ArtworkImage(
                url = currentTrack.coverUrl,
                contentDescription = currentTrack.title,
                modifier = Modifier
                    .fillMaxSize()
                    .then(sharedMod)
                    .shadow(
                        elevation = 24.dp,
                        shape = RoundedCornerShape(22.dp),
                        ambientColor = artworkColors.accent,
                        spotColor = artworkColors.accent,
                    ),
                cornerRadius = 22.dp,
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = artworkColors.onSurface,
                maxLines = 1,
                modifier = Modifier.basicMarquee(),
            )
            Text(
                text = track.artists + if (track.album.isNotBlank()) " · ${track.album}" else "",
                style = MaterialTheme.typography.bodyLarge,
                color = artworkColors.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            PlayerProgressSection(
                positionFlow = positionFlow,
                durationMs = durationMs,
                bufferedMs = snapshot.bufferedMs.toLong().coerceAtLeast(0L),
                isPlaying = snapshot.status == PlaybackStatus.PLAYING,
                artworkColors = artworkColors,
                onSeekTo = onSeekTo,
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onToggleShuffle) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = "Aleatorio",
                        tint = if (snapshot.shuffle) artworkColors.accent else artworkColors.onSurfaceMuted,
                    )
                }
                IconButton(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPrevious()
                }) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Anterior",
                        tint = artworkColors.onSurface,
                        modifier = Modifier.size(36.dp),
                    )
                }
                val isPlaying = snapshot.status == PlaybackStatus.PLAYING ||
                    snapshot.status == PlaybackStatus.LOADING
                val playCorner by animateDpAsState(
                    targetValue = if (isPlaying) 20.dp else 36.dp,
                    animationSpec = spring(dampingRatio = 0.7f),
                    label = "playMorph",
                )
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTogglePlayPause()
                    },
                    shape = RoundedCornerShape(playCorner),
                    color = artworkColors.accent,
                    contentColor = artworkColors.onAccent,
                    modifier = Modifier.size(72.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (snapshot.status == PlaybackStatus.LOADING) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(26.dp),
                                strokeWidth = 2.5.dp,
                                color = artworkColors.onAccent,
                            )
                        } else {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pausar" else "Reproducir",
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }
                }
                IconButton(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onNext()
                }) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Siguiente",
                        tint = artworkColors.onSurface,
                        modifier = Modifier.size(36.dp),
                    )
                }
                IconButton(onClick = onCycleRepeat) {
                    Icon(
                        imageVector = if (snapshot.repeat == RepeatMode.ONE) {
                            Icons.Rounded.RepeatOne
                        } else {
                            Icons.Rounded.Repeat
                        },
                        contentDescription = "Repetir",
                        tint = if (snapshot.repeat == RepeatMode.OFF) {
                            artworkColors.onSurfaceMuted
                        } else {
                            artworkColors.accent
                        },
                    )
                }
            }

            if (snapshot.canDjNext) {
                Surface(
                    onClick = onDjNextSection,
                    shape = RoundedCornerShape(999.dp),
                    color = artworkColors.surfacePill,
                    contentColor = artworkColors.onSurface,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Siguiente sección del DJ", style = MaterialTheme.typography.labelLarge)
                    }
                }
            } else if (snapshot.radioActive) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = artworkColors.surfacePill,
                    contentColor = artworkColors.accent,
                ) {
                    Text(
                        text = "Radio · Canciones similares",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            } else {
                val cur = snapshot.currentTrack
                if (cur != null && cur.source != uniffi.sonora_android_core.SourceKind.LOCAL) {
                    Surface(
                        onClick = { onStartRadio(cur) },
                        shape = RoundedCornerShape(999.dp),
                        color = artworkColors.surfacePill,
                        contentColor = artworkColors.onSurface,
                    ) {
                        Text(
                            text = "Iniciar radio de similares",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            snapshot.error?.let { err ->
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PlayerProgressSection(
    positionFlow: StateFlow<Long>,
    durationMs: Long,
    bufferedMs: Long,
    isPlaying: Boolean,
    artworkColors: ArtworkColors,
    onSeekTo: (Long) -> Unit,
) {
    val positionMs by positionFlow.collectAsStateWithLifecycle()
    var sliderDragFraction by remember { mutableStateOf<Float?>(null) }

    val activeFraction = sliderDragFraction ?: if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val bufferedFraction = if (durationMs > 0L) {
        (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(activeFraction, 1f)
    } else {
        0f
    }
    val displayPositionMs = if (sliderDragFraction != null && durationMs > 0L) {
        (sliderDragFraction!! * durationMs).toLong()
    } else {
        positionMs
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        WavyMusicScrubber(
            value = activeFraction,
            bufferedValue = bufferedFraction,
            isPlaying = isPlaying,
            enabled = durationMs > 0L,
            activeColor = artworkColors.accent,
            trackColor = artworkColors.onSurfaceMuted,
            onValueChange = { fraction -> sliderDragFraction = fraction },
            onValueChangeFinished = {
                val targetFraction = sliderDragFraction
                sliderDragFraction = null
                if (targetFraction != null && durationMs > 0L) {
                    onSeekTo((targetFraction * durationMs).toLong())
                }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = PlaybackFormatters.formatDurationMs(displayPositionMs),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = artworkColors.onSurfaceMuted,
            )
            Text(
                text = PlaybackFormatters.formatDurationMs(durationMs),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = artworkColors.onSurfaceMuted,
            )
        }
    }
}

@Composable
private fun QueueTabContent(
    snapshot: PlaybackSnapshot,
    artworkColors: ArtworkColors,
    onJumpToQueueIndex: (Int) -> Unit,
    onRemoveQueueIndex: (Int) -> Unit,
) {
    val currentIndex = snapshot.queueIndex?.toInt()
    if (snapshot.queue.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "La cola está vacía",
                style = MaterialTheme.typography.bodyLarge,
                color = artworkColors.onSurfaceMuted,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(
            items = snapshot.queue,
            key = { idx, track -> "q_${idx}_${track.source.name}_${track.id}" },
        ) { idx, track ->
            val active = idx == currentIndex
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (active) artworkColors.surfacePill else Color.Transparent)
                    .clickable { onJumpToQueueIndex(idx) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ArtworkImage(
                    url = track.coverUrl,
                    contentDescription = track.title,
                    modifier = Modifier.size(44.dp),
                    cornerRadius = 8.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) artworkColors.accent else artworkColors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.artists,
                        style = MaterialTheme.typography.bodyMedium,
                        color = artworkColors.onSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!active) {
                    IconButton(onClick = { onRemoveQueueIndex(idx) }) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Quitar de la cola",
                            tint = artworkColors.onSurfaceMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricsTabContent(
    lyrics: LyricsDto?,
    isLoading: Boolean,
    positionFlow: StateFlow<Long>,
    artworkColors: ArtworkColors,
    onSeekTo: (Long) -> Unit,
) {
    val positionMs by positionFlow.collectAsStateWithLifecycle()

    if (isLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = artworkColors.accent)
        }
        return
    }
    if (lyrics == null || lyrics.lines.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "No hay letras disponibles para esta canción.",
                style = MaterialTheme.typography.bodyLarge,
                color = artworkColors.onSurfaceMuted,
            )
        }
        return
    }

    val activeIndex = if (lyrics.synced) {
        PlaybackFormatters.activeSyncedLyricIndex(
            lyrics.lines.map { it.timeMs?.toLong() },
            positionMs,
        )
    } else {
        -1
    }

    val listState = rememberLazyListState()
    LaunchedEffect(activeIndex) {
        if (activeIndex >= 0) {
            listState.animateScrollToItem((activeIndex - 2).coerceAtLeast(0))
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                text = "Fuente: ${lyrics.source}",
                style = MaterialTheme.typography.labelMedium,
                color = artworkColors.onSurfaceMuted,
            )
        }
        itemsIndexed(lyrics.lines, key = { idx, _ -> "lyr_$idx" }) { idx, line ->
            val active = idx == activeIndex
            val timestamp = line.timeMs?.toLong()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .let { base ->
                        if (timestamp != null) base.clickable { onSeekTo(timestamp) } else base
                    }
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val annotated = if (active && line.words.isNotEmpty()) {
                    buildAnnotatedString {
                        line.words.forEach { word ->
                            val reached = positionMs >= word.startMs.toLong()
                            withStyle(
                                SpanStyle(
                                    color = if (reached) artworkColors.accent else artworkColors.onSurfaceMuted,
                                    fontWeight = if (reached) FontWeight.Bold else FontWeight.Medium,
                                ),
                            ) {
                                append(word.text)
                            }
                        }
                    }
                } else {
                    null
                }
                if (annotated != null) {
                    Text(
                        text = annotated,
                        style = MaterialTheme.typography.titleLarge,
                    )
                } else {
                    Text(
                        text = line.text.ifBlank { "♪" },
                        style = if (active) {
                            MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        } else {
                            MaterialTheme.typography.bodyLarge
                        },
                        color = if (active) artworkColors.accent else artworkColors.onSurfaceMuted,
                    )
                }
                if (!line.romanized.isNullOrBlank()) {
                    Text(
                        text = line.romanized ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = artworkColors.onSurfaceMuted,
                    )
                }
            }
        }
    }
}
