package io.github.jaimepa17.sonoraremix.social

import android.content.Context
import android.net.Uri
import io.github.jaimepa17.sonoraremix.offline.DownloadQueue
import uniffi.sonora_android_core.ImportedLyricDto
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.SonoraCore
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class OfflinePackSummary(
    val readyCount: Int,
    val totalCount: Int,
    val missingDownloadable: List<TrackDto>,
    val estimatedMb: Long,
)

data class OfflinePackPreview(
    val payload: SharedPlaylistPayload,
    val isOfflinePack: Boolean,
    val bundledAudioCount: Int,
    val sourceUri: Uri?,
)

object PlaylistPackager {
    private fun sharesDir(context: Context): File =
        File(context.cacheDir, "shares").apply { mkdirs() }

    private fun slug(name: String): String =
        name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(40)
            .ifBlank { "playlist" }

    fun writeSonoraFile(context: Context, payload: SharedPlaylistPayload): File {
        val file = File(sharesDir(context), "${slug(payload.name)}.sonora")
        file.writeText(payload.toJsonString(), Charsets.UTF_8)
        return file
    }

    fun readSonoraStream(input: InputStream): SharedPlaylistPayload {
        val text = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return SharedPlaylistPayload.fromJsonString(text)
    }

    fun estimateOfflineReadiness(
        tracks: List<TrackDto>,
        downloadedKeys: Set<String>,
    ): OfflinePackSummary {
        var ready = 0
        val missing = mutableListOf<TrackDto>()
        for (t in tracks) {
            val key = DownloadQueue.trackKey(t.source, t.id)
            when {
                t.source == SourceKind.LOCAL || key in downloadedKeys -> ready++
                t.source == SourceKind.YOU_TUBE || t.source == SourceKind.SPOTIFY -> missing.add(t)
            }
        }
        val estimatedMb = (ready * 4L).coerceAtLeast(if (ready > 0) 1L else 0L)
        return OfflinePackSummary(
            readyCount = ready,
            totalCount = tracks.size,
            missingDownloadable = missing,
            estimatedMb = estimatedMb,
        )
    }

    fun buildOfflinePack(
        context: Context,
        core: SonoraCore,
        playlist: PlaylistDto,
        tracks: List<TrackDto>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): File {
        val outFile = File(sharesDir(context), "${slug(playlist.name)}.sonorapack")
        val tempDir = File(sharesDir(context), "tmp_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val basePayload = SharedPlaylistPayload.fromPlaylist(playlist, tracks)
            val updatedTracks = mutableListOf<SharedTrackPayload>()

            ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { zip ->
                tracks.forEachIndexed { idx, track ->
                    onProgress(idx + 1, tracks.size)
                    val baseTrack = basePayload.tracks[idx]
                    val padded = "%03d".format(idx + 1)
                    var packAudioPath: String? = null
                    var packLyricsPath: String? = null

                    val tempAudio = File(tempDir, "$padded.bin")
                    val exported = when (track.source) {
                        SourceKind.LOCAL -> copyLocalTrack(context, track.id, tempAudio)
                        SourceKind.YOU_TUBE, SourceKind.SPOTIFY -> runCatching {
                            core.exportDownloadedAudio(track.source, track.id, tempAudio.absolutePath)
                        }.getOrDefault(false)
                    }

                    if (exported && tempAudio.exists() && tempAudio.length() > 0L) {
                        val ext = detectAudioExtension(tempAudio)
                        val entryPath = "audio/$padded.$ext"
                        zip.putNextEntry(ZipEntry(entryPath))
                        FileInputStream(tempAudio).use { it.copyTo(zip) }
                        zip.closeEntry()
                        packAudioPath = entryPath
                    }

                    val lyricsJson = runCatching {
                        core.cachedLyricsJson(track.source, track.id)
                    }.getOrNull()
                    if (!lyricsJson.isNullOrBlank()) {
                        val lyrEntry = "lyrics/$padded.json"
                        zip.putNextEntry(ZipEntry(lyrEntry))
                        zip.write(lyricsJson.toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                        packLyricsPath = lyrEntry
                    }

                    updatedTracks.add(
                        baseTrack.copy(
                            packAudio = packAudioPath,
                            packLyrics = packLyricsPath,
                        ),
                    )
                }

                val finalPayload = basePayload.copy(mixed = true, tracks = updatedTracks)
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(finalPayload.toJsonString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            return outFile
        } finally {
            tempDir.deleteRecursively()
        }
    }

    fun inspectFileUri(context: Context, uri: Uri): OfflinePackPreview {
        val resolver = context.contentResolver
        val isZip = resolver.openInputStream(uri)?.use { stream ->
            val header = ByteArray(2)
            stream.read(header) == 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
        } ?: false

        if (!isZip) {
            val payload = resolver.openInputStream(uri)?.use(::readSonoraStream)
                ?: error("No se pudo leer el archivo .sonora")
            return OfflinePackPreview(
                payload = payload,
                isOfflinePack = false,
                bundledAudioCount = 0,
                sourceUri = uri,
            )
        }

        var manifestJson: String? = null
        resolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name == "manifest.json") {
                        manifestJson = zip.readBytes().toString(Charsets.UTF_8)
                        break
                    }
                    entry = zip.nextEntry
                }
            }
        }
        val payload = SharedPlaylistPayload.fromJsonString(
            manifestJson ?: error("El paquete .sonorapack no contiene manifest.json"),
        )
        val audioCount = payload.tracks.count { !it.packAudio.isNullOrBlank() }
        return OfflinePackPreview(
            payload = payload,
            isOfflinePack = true,
            bundledAudioCount = audioCount,
            sourceUri = uri,
        )
    }

    fun extractOfflinePack(
        context: Context,
        uri: Uri,
        payload: SharedPlaylistPayload,
    ): Pair<List<TrackDto>, List<ImportedLyricDto>> {
        val packId = UUID.randomUUID().toString().take(12)
        val packDir = File(context.filesDir, "shared_packs/$packId").apply { mkdirs() }
        val extractedEntries = mutableMapOf<String, File>()
        val extractedLyrics = mutableMapOf<String, String>()

        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(BufferedInputStream(raw)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        when {
                            entry.name.startsWith("audio/") -> {
                                val safeName = File(entry.name).name
                                val out = File(packDir, safeName)
                                FileOutputStream(out).use { zip.copyTo(it) }
                                extractedEntries[entry.name] = out
                            }
                            entry.name.startsWith("lyrics/") -> {
                                extractedLyrics[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                            }
                        }
                    }
                    entry = zip.nextEntry
                }
            }
        }

        val tracks = mutableListOf<TrackDto>()
        val lyrics = mutableListOf<ImportedLyricDto>()
        for (t in payload.tracks) {
            val localFile = t.packAudio?.let { extractedEntries[it] }
            val dto = t.toTrackDto(localAudioOverride = localFile?.absolutePath)
            tracks.add(dto)
            val lyrJson = t.packLyrics?.let { extractedLyrics[it] }
            if (!lyrJson.isNullOrBlank()) {
                lyrics.add(
                    ImportedLyricDto(
                        source = dto.source,
                        trackId = dto.id,
                        lyricsJson = lyrJson,
                    ),
                )
            }
        }
        return tracks to lyrics
    }

    private fun copyLocalTrack(context: Context, trackId: String, dest: File): Boolean = runCatching {
        if (trackId.startsWith("content://")) {
            context.contentResolver.openInputStream(Uri.parse(trackId))?.use { input ->
                FileOutputStream(dest).use { input.copyTo(it) }
            } != null
        } else {
            val src = File(trackId.removePrefix("local:"))
            if (src.exists()) {
                src.copyTo(dest, overwrite = true)
                true
            } else {
                false
            }
        }
    }.getOrDefault(false)

    private fun detectAudioExtension(file: File): String {
        val header = ByteArray(12)
        val read = FileInputStream(file).use { it.read(header) }
        if (read >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
        ) {
            return "m4a"
        }
        if (read >= 4 && header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte()
        ) {
            return "ogg"
        }
        if (read >= 4 && header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()
        ) {
            return "flac"
        }
        if (read >= 4 && header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()
        ) {
            return "webm"
        }
        if (read >= 3 && header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        ) {
            return "mp3"
        }
        return "m4a"
    }
}
