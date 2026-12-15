package io.github.jaimepa17.sonoraremix.social

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistShareModelsTest {
    @Test
    fun jsonRoundTripPreservesPayload() {
        val payload = SharedPlaylistPayload(
            v = 1,
            name = "Roadtrip Mix",
            owner = "Jaime",
            mixed = true,
            source = "LOCAL",
            tracks = listOf(
                SharedTrackPayload(
                    source = "SPOTIFY",
                    id = "4cOdK2wGLETKBW3PvgPWqT",
                    title = "Never Gonna Give You Up",
                    artists = "Rick Astley",
                    album = "Whenever You Need Somebody",
                    durationMs = 213573L,
                    coverUrl = "https://example.com/cover.jpg",
                    url = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
                ),
            ),
        )
        val json = payload.toJsonString()
        val parsed = SharedPlaylistPayload.fromJsonString(json)
        assertEquals(payload.name, parsed.name)
        assertEquals(payload.tracks.size, parsed.tracks.size)
        assertEquals(payload.tracks[0].id, parsed.tracks[0].id)
    }

    @Test
    fun statelessGzipRoundTripWorks() {
        val payload = SharedPlaylistPayload(
            v = 1,
            name = "Viaje",
            owner = "Sonora",
            mixed = true,
            source = "LOCAL",
            tracks = listOf(
                SharedTrackPayload(
                    source = "YOU_TUBE",
                    id = "dQw4w9WgXcQ",
                    title = "Test",
                    artists = "Artist",
                    album = "Album",
                    durationMs = 120000L,
                ),
            ),
        )
        val encoded = SharedPlaylistPayload.encodeStatelessParam(payload)
        val decoded = SharedPlaylistPayload.decodeStatelessParam(encoded)
        assertEquals(payload.name, decoded.name)
        assertEquals("dQw4w9WgXcQ", decoded.tracks.first().id)
    }
}
