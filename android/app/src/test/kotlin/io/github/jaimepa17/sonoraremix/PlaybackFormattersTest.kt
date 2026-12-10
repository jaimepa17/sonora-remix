package io.github.jaimepa17.sonoraremix

import io.github.jaimepa17.sonoraremix.ui.format.PlaybackFormatters
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackFormattersTest {
    @Test
    fun formatDurationMsHandlesMinutesAndHours() {
        assertEquals("0:00", PlaybackFormatters.formatDurationMs(-5L))
        assertEquals("0:00", PlaybackFormatters.formatDurationMs(0L))
        assertEquals("0:09", PlaybackFormatters.formatDurationMs(9_400L))
        assertEquals("3:45", PlaybackFormatters.formatDurationMs(225_000L))
        assertEquals("1:01:05", PlaybackFormatters.formatDurationMs(3_665_000L))
    }

    @Test
    fun activeSyncedLyricIndexBinarySearchesCorrectly() {
        val timeline = listOf<Long?>(1_000L, 5_000L, 12_000L, 20_000L)
        assertEquals(-1, PlaybackFormatters.activeSyncedLyricIndex(emptyList(), 2_000L))
        assertEquals(-1, PlaybackFormatters.activeSyncedLyricIndex(timeline, 500L))
        assertEquals(0, PlaybackFormatters.activeSyncedLyricIndex(timeline, 1_000L))
        assertEquals(1, PlaybackFormatters.activeSyncedLyricIndex(timeline, 8_500L))
        assertEquals(3, PlaybackFormatters.activeSyncedLyricIndex(timeline, 25_000L))
        assertEquals(
            -1,
            PlaybackFormatters.activeSyncedLyricIndex(listOf(null, null, null), 10_000L),
        )
    }

    @Test
    fun queuePositionLabelClampsBounds() {
        assertEquals("0 / 0", PlaybackFormatters.queuePositionLabel(null, 0))
        assertEquals("1 / 4", PlaybackFormatters.queuePositionLabel(null, 4))
        assertEquals("3 / 4", PlaybackFormatters.queuePositionLabel(2, 4))
        assertEquals("4 / 4", PlaybackFormatters.queuePositionLabel(99, 4))
    }

    @Test
    fun eqBandLabelsAndDecibelsFormatCleanly() {
        assertEquals("32 Hz", PlaybackFormatters.eqBandLabel(0))
        assertEquals("1 kHz", PlaybackFormatters.eqBandLabel(5))
        assertEquals("16 kHz", PlaybackFormatters.eqBandLabel(9))
        assertEquals("0.0 dB", PlaybackFormatters.formatDecibels(0f))
        assertEquals("+4.5 dB", PlaybackFormatters.formatDecibels(4.5f))
        assertEquals("-6.0 dB", PlaybackFormatters.formatDecibels(-6f))
    }
}
