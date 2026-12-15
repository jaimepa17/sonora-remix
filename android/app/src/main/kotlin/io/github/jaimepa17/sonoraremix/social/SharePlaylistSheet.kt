package io.github.jaimepa17.sonoraremix.social

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.TrackDto

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharePlaylistSheet(
    playlist: PlaylistDto,
    tracks: List<TrackDto>,
    downloadedKeys: Set<String>,
    onDownloadMissing: (List<TrackDto>, String) -> Unit,
    onBuildOfflinePack: suspend ((Int, Int) -> Unit) -> java.io.File,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val payload = remember(playlist, tracks) { SharedPlaylistPayload.fromPlaylist(playlist, tracks) }
    val offlineSummary = remember(tracks, downloadedKeys) {
        PlaylistPackager.estimateOfflineReadiness(tracks, downloadedKeys)
    }

    var shareUrl by remember(playlist.id) { mutableStateOf<String?>(null) }
    var publishing by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var packProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    suspend fun ensureShareUrl(): String {
        shareUrl?.let { return it }
        publishing = true
        return try {
            val remote = withContext(Dispatchers.IO) {
                ShareApiClient.publishPlaylist(payload).getOrNull()?.url
            }
            val resolved = remote ?: "${ShareApiClient.BASE_URL}/p#d=${SharedPlaylistPayload.encodeStatelessParam(payload)}"
            shareUrl = resolved
            resolved
        } finally {
            publishing = false
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Compartir playlist",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "${playlist.name} · ${tracks.size} canciones",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Button(
                onClick = {
                    scope.launch {
                        val url = ensureShareUrl()
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, playlist.name)
                            putExtra(Intent.EXTRA_TEXT, "Escucha \"${playlist.name}\" en Sonora Remix:\n$url")
                        }
                        context.startActivity(Intent.createChooser(intent, "Compartir playlist"))
                    }
                },
                enabled = !publishing && tracks.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (publishing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Share, contentDescription = null)
                }
                Text("  Compartir enlace interactivo")
            }

            shareUrl?.let { url ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Sonora Remix", url))
                            onShowMessage("Enlace copiado")
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copiar enlace")
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            ensureShareUrl()
                            showQr = !showQr
                        }
                    },
                    enabled = !publishing && tracks.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Código QR")
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val file = withContext(Dispatchers.IO) {
                                PlaylistPackager.writeSonoraFile(context, payload)
                            }
                            shareFile(context, file, "application/json", "Compartir archivo .sonora")
                        }
                    },
                    enabled = tracks.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Archivo .sonora")
                }
            }

            if (!playlist.shareUrl.isNullOrBlank()) {
                OutlinedButton(
                    onClick = {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, playlist.shareUrl)
                        }
                        context.startActivity(Intent.createChooser(intent, "Enlace oficial"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Enlace oficial (${playlist.source.name})")
                }
            }

            if (showQr && shareUrl != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(4.dp))
                    QrCodeImage(content = shareUrl!!, size = 190.dp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Escanea desde otro teléfono para abrir en Sonora Remix",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider()

            Text(
                text = "Modo Compartir Offline (.sonorapack)",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "${offlineSummary.readyCount} de ${offlineSummary.totalCount} canciones listas (~${offlineSummary.estimatedMb} MB)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            packProgress?.let { (cur, total) ->
                LinearProgressIndicator(
                    progress = { (cur.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (offlineSummary.missingDownloadable.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            onDownloadMissing(offlineSummary.missingDownloadable, playlist.name)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(" Descargar (${offlineSummary.missingDownloadable.size})")
                    }
                }
                Button(
                    onClick = {
                        scope.launch {
                            packProgress = 0 to tracks.size
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    onBuildOfflinePack { cur, total ->
                                        packProgress = cur to total
                                    }
                                }
                            }.onSuccess { packFile ->
                                packProgress = null
                                shareFile(context, packFile, "application/zip", "Compartir paquete offline")
                            }.onFailure { err ->
                                packProgress = null
                                onShowMessage(err.message ?: "No se pudo crear el paquete offline")
                            }
                        }
                    },
                    enabled = offlineSummary.readyCount > 0 && packProgress == null,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Enviar offline")
                }
            }
        }
    }
}

private fun shareFile(
    context: Context,
    file: java.io.File,
    mimeType: String,
    title: String,
) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, title))
}
