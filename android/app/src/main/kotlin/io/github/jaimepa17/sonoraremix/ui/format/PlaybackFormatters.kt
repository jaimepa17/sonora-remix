package io.github.jaimepa17.sonoraremix.ui.format

import java.util.Locale

/** Pure formatting and indexing helpers shared across UI and JVM unit tests. */
object PlaybackFormatters {
    fun formatDurationMs(durationMs: Long): String {
        if (durationMs <= 0L) return "0:00"
        val totalSeconds = durationMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    /**
     * Binary-searches timestamped lyric entries for the active line at [positionMs].
     * Returns `-1` when no line has started yet or lines are unsynced.
     */
    fun activeSyncedLyricIndex(timesMs: List<Long?>, positionMs: Long): Int {
        if (timesMs.isEmpty()) return -1
        var low = 0
        var high = timesMs.lastIndex
        var match = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val time = timesMs[mid]
            if (time == null) {
                return -1
            }
            if (time <= positionMs) {
                match = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return match
    }

    fun queuePositionLabel(index: Int?, total: Int): String {
        if (total <= 0) return "0 / 0"
        val oneBased = ((index ?: 0).coerceIn(0, total - 1)) + 1
        return "$oneBased / $total"
    }

    val EQ_BAND_LABELS: List<String> = listOf(
        "32 Hz",
        "64 Hz",
        "125 Hz",
        "250 Hz",
        "500 Hz",
        "1 kHz",
        "2 kHz",
        "4 kHz",
        "8 kHz",
        "16 kHz",
    )

    fun eqBandLabel(index: Int): String = EQ_BAND_LABELS.getOrElse(index) { "${index + 1}" }

    fun formatDecibels(db: Float): String {
        val tenths = kotlin.math.round(db * 10f).toInt()
        val value = tenths / 10f
        return when {
            tenths > 0 -> String.format(Locale.US, "+%.1f dB", value)
            tenths < 0 -> String.format(Locale.US, "%.1f dB", value)
            else -> "0.0 dB"
        }
    }
}
