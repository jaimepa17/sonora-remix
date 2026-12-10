package io.github.jaimepa17.sonoraremix.local

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Extracted metadata for a single SAF audio file before indexing into Rust `SafStore`. */
data class ImportedAudioTrack(
    val uri: String,
    val rootUri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val trackNumber: Int?,
    val coverPath: String?,
)

data class SafImportBatch(
    val rootUri: String,
    val rootLabel: String,
    val tracks: List<ImportedAudioTrack>,
)

/**
 * Reads audio metadata exclusively for folders or files explicitly chosen by the listener via
 * Android's Storage Access Framework (`OpenDocumentTree` / `OpenMultipleDocuments`).
 */
object SafLibraryImporter {
    private const val PICKED_FILES_ROOT_URI = "content://sonora-remix/picked-files"
    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "flac", "m4a", "mp4", "aac", "ogg", "opus", "wav", "wave", "aiff", "aif", "wv", "alac",
    )

    suspend fun importTree(context: Context, treeUri: Uri): SafImportBatch =
        withContext(Dispatchers.IO) {
            takePersistableReadPermission(context, treeUri)
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            val rootLabel = rootDoc?.name?.takeIf { it.isNotBlank() } ?: "Carpeta local"
            val audioDocs = mutableListOf<Pair<DocumentFile, String>>()

            if (rootDoc != null) {
                val stack = ArrayDeque<Pair<DocumentFile, String>>()
                val visited = mutableSetOf<String>()
                stack.add(rootDoc to rootLabel)
                while (stack.isNotEmpty()) {
                    val (dir, dirLabel) = stack.removeLast()
                    val dirKey = dir.uri.toString()
                    if (!visited.add(dirKey)) continue
                    val children = runCatching { dir.listFiles() }.getOrElse { emptyArray() }
                    for (child in children) {
                        if (child.isDirectory) {
                            stack.add(child to (child.name ?: dirLabel))
                        } else if (isSupportedAudio(child)) {
                            audioDocs.add(child to dirLabel)
                        }
                    }
                }
            }

            val rootUriString = treeUri.toString()
            val tracks = audioDocs.mapNotNull { (doc, folderName) ->
                extractTrackMetadata(context, doc, rootUriString, folderName)
            }
            SafImportBatch(
                rootUri = rootUriString,
                rootLabel = rootLabel,
                tracks = tracks,
            )
        }

    suspend fun importDocuments(context: Context, uris: List<Uri>): SafImportBatch =
        withContext(Dispatchers.IO) {
            val tracks = uris.mapNotNull { uri ->
                takePersistableReadPermission(context, uri)
                val doc = DocumentFile.fromSingleUri(context, uri)
                if (doc != null && (isSupportedAudio(doc) || uris.isNotEmpty())) {
                    extractTrackMetadata(context, doc, PICKED_FILES_ROOT_URI, "Archivos seleccionados")
                } else {
                    null
                }
            }
            SafImportBatch(
                rootUri = PICKED_FILES_ROOT_URI,
                rootLabel = "Archivos seleccionados",
                tracks = tracks,
            )
        }

    private fun takePersistableReadPermission(context: Context, uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun isSupportedAudio(doc: DocumentFile): Boolean {
        val mime = doc.type?.lowercase().orEmpty()
        if (mime.startsWith("audio/")) return true
        val ext = doc.name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return ext in AUDIO_EXTENSIONS
    }

    private fun extractTrackMetadata(
        context: Context,
        doc: DocumentFile,
        rootUri: String,
        fallbackAlbum: String,
    ): ImportedAudioTrack? {
        val fileUri = doc.uri
        val displayName = doc.name?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Pista local"
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, fileUri)
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: displayName
            val artist = (
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                )
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "Artista desconocido"
            val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: fallbackAlbum
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.trim()
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            val trackNumber = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                ?.trim()
                ?.substringBefore('/')
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
            val coverPath = retriever.embeddedPicture?.let { bytes ->
                cacheCoverArt(context, fileUri.toString(), bytes)
            }
            ImportedAudioTrack(
                uri = fileUri.toString(),
                rootUri = rootUri,
                title = title,
                artist = artist,
                album = album,
                durationMs = durationMs,
                trackNumber = trackNumber,
                coverPath = coverPath,
            )
        } catch (_: Throwable) {
            ImportedAudioTrack(
                uri = fileUri.toString(),
                rootUri = rootUri,
                title = displayName,
                artist = "Artista desconocido",
                album = fallbackAlbum,
                durationMs = 0L,
                trackNumber = null,
                coverPath = null,
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun cacheCoverArt(context: Context, uriString: String, bytes: ByteArray): String? {
        return runCatching {
            val dir = File(context.cacheDir, "sonora/saf_covers").apply { mkdirs() }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(uriString.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(32)
            val file = File(dir, "$digest.jpg")
            if (!file.exists()) {
                file.writeBytes(bytes)
            }
            file.absolutePath
        }.getOrNull()
    }
}
