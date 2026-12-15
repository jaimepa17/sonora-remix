package io.github.jaimepa17.sonoraremix.social

import org.json.JSONArray
import org.json.JSONObject
import uniffi.sonora_android_core.ArtistRefDto
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class SharedTrackPayload(
    val source: String,
    val id: String,
    val title: String,
    val artists: String,
    val album: String,
    val durationMs: Long,
    val coverUrl: String? = null,
    val url: String? = null,
    val packAudio: String? = null,
    val packCover: String? = null,
    val packLyrics: String? = null,
) {
    fun toTrackDto(localAudioOverride: String? = null, localCoverOverride: String? = null): TrackDto {
        val kind = if (localAudioOverride != null) {
            SourceKind.LOCAL
        } else {
            runCatching { SourceKind.valueOf(source) }.getOrDefault(SourceKind.LOCAL)
        }
        val effectiveId = localAudioOverride ?: when (kind) {
            SourceKind.SPOTIFY -> if (id.startsWith("spotify:")) id else "spotify:track:$id"
            SourceKind.YOU_TUBE -> if (id.startsWith("youtube:")) id else "youtube:track:$id"
            SourceKind.LOCAL -> id
        }
        return TrackDto(
            id = effectiveId,
            source = kind,
            title = title,
            artists = artists,
            artistIds = emptyList<ArtistRefDto>(),
            album = album,
            albumId = null,
            coverUrl = localCoverOverride ?: coverUrl,
            durationMs = durationMs.coerceAtLeast(0L).toULong(),
            explicit = false,
            playable = true,
            trackNumber = 0u,
        )
    }
}

data class SharedPlaylistPayload(
    val v: Int = 1,
    val name: String,
    val owner: String,
    val mixed: Boolean,
    val source: String,
    val sourcePlaylistId: String? = null,
    val sourceUrl: String? = null,
    val coverUrl: String? = null,
    val createdAt: Long = System.currentTimeMillis() / 1000L,
    val tracks: List<SharedTrackPayload>,
) {
    fun toJsonString(): String {
        val root = JSONObject().apply {
            put("v", v)
            put("name", name)
            put("owner", owner)
            put("mixed", mixed)
            put("source", source)
            put("sourcePlaylistId", sourcePlaylistId ?: JSONObject.NULL)
            put("sourceUrl", sourceUrl ?: JSONObject.NULL)
            put("coverUrl", coverUrl ?: JSONObject.NULL)
            put("createdAt", createdAt)
            val arr = JSONArray()
            tracks.forEach { t ->
                arr.put(
                    JSONObject().apply {
                        put("source", t.source)
                        put("id", t.id)
                        put("title", t.title)
                        put("artists", t.artists)
                        put("album", t.album)
                        put("durationMs", t.durationMs)
                        put("coverUrl", t.coverUrl ?: JSONObject.NULL)
                        put("url", t.url ?: JSONObject.NULL)
                        put("packAudio", t.packAudio ?: JSONObject.NULL)
                        put("packCover", t.packCover ?: JSONObject.NULL)
                        put("packLyrics", t.packLyrics ?: JSONObject.NULL)
                    },
                )
            }
            put("tracks", arr)
        }
        return root.toString()
    }

    companion object {
        fun fromPlaylist(playlist: PlaylistDto, tracks: List<TrackDto>): SharedPlaylistPayload {
            val sharedTracks = tracks.map { t ->
                val rawId = stripProviderPrefix(t.id)
                val url = when (t.source) {
                    SourceKind.SPOTIFY -> "https://open.spotify.com/track/$rawId"
                    SourceKind.YOU_TUBE -> "https://music.youtube.com/watch?v=$rawId"
                    SourceKind.LOCAL -> null
                }
                SharedTrackPayload(
                    source = t.source.name,
                    id = rawId,
                    title = t.title,
                    artists = t.artists,
                    album = t.album,
                    durationMs = t.durationMs.toLong(),
                    coverUrl = t.coverUrl,
                    url = url,
                )
            }
            return SharedPlaylistPayload(
                v = 1,
                name = playlist.name,
                owner = playlist.owner.ifBlank { "Sonora Remix" },
                mixed = playlist.mixed,
                source = playlist.source.name,
                sourcePlaylistId = stripProviderPrefix(playlist.id).takeIf { !playlist.mixed },
                sourceUrl = playlist.shareUrl,
                coverUrl = playlist.coverUrl ?: tracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl,
                tracks = sharedTracks,
            )
        }

        fun fromJsonString(raw: String): SharedPlaylistPayload {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("tracks") ?: JSONArray()
            val tracks = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    add(
                        SharedTrackPayload(
                            source = item.optString("source", "LOCAL"),
                            id = item.optString("id"),
                            title = item.optString("title"),
                            artists = item.optString("artists"),
                            album = item.optString("album"),
                            durationMs = item.optLong("durationMs", 0L),
                            coverUrl = item.optString("coverUrl").takeIf { it.isNotEmpty() && it != "null" },
                            url = item.optString("url").takeIf { it.isNotEmpty() && it != "null" },
                            packAudio = item.optString("packAudio").takeIf { it.isNotEmpty() && it != "null" },
                            packCover = item.optString("packCover").takeIf { it.isNotEmpty() && it != "null" },
                            packLyrics = item.optString("packLyrics").takeIf { it.isNotEmpty() && it != "null" },
                        ),
                    )
                }
            }
            return SharedPlaylistPayload(
                v = obj.optInt("v", 1),
                name = obj.optString("name", "Playlist compartida"),
                owner = obj.optString("owner", "Sonora Remix"),
                mixed = obj.optBoolean("mixed", true),
                source = obj.optString("source", "LOCAL"),
                sourcePlaylistId = obj.optString("sourcePlaylistId").takeIf { it.isNotEmpty() && it != "null" },
                sourceUrl = obj.optString("sourceUrl").takeIf { it.isNotEmpty() && it != "null" },
                coverUrl = obj.optString("coverUrl").takeIf { it.isNotEmpty() && it != "null" },
                createdAt = obj.optLong("createdAt", System.currentTimeMillis() / 1000L),
                tracks = tracks,
            )
        }

        fun encodeStatelessParam(payload: SharedPlaylistPayload): String {
            val bytes = payload.toJsonString().toByteArray(Charsets.UTF_8)
            val baos = ByteArrayOutputStream()
            GZIPOutputStream(baos).use { it.write(bytes) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(baos.toByteArray())
        }

        fun decodeStatelessParam(param: String): SharedPlaylistPayload {
            val compressed = Base64.getUrlDecoder().decode(param)
            val json = GZIPInputStream(ByteArrayInputStream(compressed)).use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            return fromJsonString(json)
        }

        private fun stripProviderPrefix(id: String): String =
            id.substringAfterLast(':').ifBlank { id }
    }
}
