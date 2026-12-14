package io.github.jaimepa17.sonoraremix.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Expressive music scrubber: draws a flowing sine wave on the played segment while playing,
 * smoothly flattens to a crisp line when paused, and renders buffer + capsule thumb.
 */
@Composable
fun WavyMusicScrubber(
    value: Float,
    bufferedValue: Float,
    isPlaying: Boolean,
    enabled: Boolean,
    activeColor: Color,
    trackColor: Color,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    var isDragging by remember { mutableStateOf(false) }

    val waveAmplitudeFactor by animateFloatAsState(
        targetValue = if (isPlaying && !isDragging) 1f else 0f,
        animationSpec = spring(stiffness = 220f, dampingRatio = 0.8f),
        label = "waveAmp",
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 6.dp else 4.dp,
        animationSpec = spring(stiffness = 380f),
        label = "thumbW",
    )
    val thumbHeight by animateDpAsState(
        targetValue = if (isDragging) 22.dp else 16.dp,
        animationSpec = spring(stiffness = 380f),
        label = "thumbH",
    )

    val phaseTransition = rememberInfiniteTransition(label = "wavePhase")
    val phase by phaseTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    if (size.width <= 0) return@detectTapGestures
                    val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onValueChange(fraction)
                    onValueChangeFinished()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (size.width <= 0) return@detectHorizontalDragGestures
                        isDragging = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onValueChange(fraction)
                    },
                    onHorizontalDrag = { change, _ ->
                        if (size.width <= 0) return@detectHorizontalDragGestures
                        change.consume()
                        val fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onValueChange(fraction)
                    },
                    onDragEnd = {
                        isDragging = false
                        onValueChangeFinished()
                    },
                    onDragCancel = {
                        isDragging = false
                        onValueChangeFinished()
                    },
                )
            },
    ) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val centerY = size.height / 2f
        val strokePx = 3.5.dp.toPx()
        val width = size.width
        val clamped = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        val clampedBuf = if (bufferedValue.isFinite()) bufferedValue.coerceIn(clamped, 1f) else clamped
        val activeX = width * clamped
        val bufferedX = width * clampedBuf

        // Inactive background track
        drawLine(
            color = trackColor.copy(alpha = 0.25f),
            start = Offset(0f, centerY),
            end = Offset(width, centerY),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )

        // Buffered segment
        if (bufferedX > activeX) {
            drawLine(
                color = trackColor.copy(alpha = 0.50f),
                start = Offset(activeX, centerY),
                end = Offset(bufferedX, centerY),
                strokeWidth = strokePx,
                cap = StrokeCap.Round,
            )
        }

        // Active wavy segment
        if (activeX > 1f) {
            val amplitudePx = 3.2.dp.toPx() * waveAmplitudeFactor
            if (amplitudePx < 0.2f) {
                drawLine(
                    color = activeColor,
                    start = Offset(0f, centerY),
                    end = Offset(activeX, centerY),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round,
                )
            } else {
                val wavelengthPx = 28.dp.toPx()
                val stepPx = 3f
                val path = Path().apply {
                    moveTo(0f, centerY + amplitudePx * sin(-phase))
                    var x = stepPx
                    while (x < activeX) {
                        val angle = (x / wavelengthPx) * (2f * PI.toFloat()) - phase
                        lineTo(x, centerY + amplitudePx * sin(angle))
                        x += stepPx
                    }
                    val endAngle = (activeX / wavelengthPx) * (2f * PI.toFloat()) - phase
                    lineTo(activeX, centerY + amplitudePx * sin(endAngle))
                }
                drawPath(
                    path = path,
                    color = activeColor,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }

        // Capsule thumb
        val tw = thumbWidth.toPx()
        val th = thumbHeight.toPx()
        val maxThumbX = (width - tw).coerceAtLeast(0f)
        drawRoundRect(
            color = activeColor,
            topLeft = Offset((activeX - tw / 2f).coerceIn(0f, maxThumbX), centerY - th / 2f),
            size = Size(tw, th),
            cornerRadius = CornerRadius(tw / 2f, tw / 2f),
        )
    }
}
