package io.github.jaimepa17.sonoraremix.social

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.jaimepa17.sonoraremix.ui.components.ArtworkImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.sonora_android_core.PlaylistDto
import uniffi.sonora_android_core.SourceKind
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
    val coverUrl = remember(playlist, tracks) {
        playlist.coverUrl ?: tracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
    }

    var shareUrl by remember(playlist.id) { mutableStateOf<String?>(null) }
    var publishing by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var showMoreOptions by remember { mutableStateOf(false) }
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkImage(
                    url = coverUrl,
                    contentDescription = playlist.name,
                    modifier = Modifier.size(48.dp),
                    cornerRadius = 10.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Compartir playlist",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    val countLabel = if (tracks.size == 1) "1 canción" else "${tracks.size} canciones"
                    Text(
                        text = "${playlist.name} · $countLabel",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Button(
                onClick = {
                    scope.launch {
                        val url = ensureShareUrl()
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, playlist.name)
                            putExtra(Intent.EXTRA_TEXT, "Escucha \"${playlist.name}\" en Sonora Remix:\n$url")
                        }
                        context.startActivity(Intent.createChooser(intent, "Enviar enlace"))
                    }
                },
                enabled = !publishing && tracks.isNotEmpty(),
                shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 56.dp),
            ) {
                if (publishing) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Share, contentDescription = null)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                ) {
                    Text(
                        text = "Enviar enlace",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = "Para WhatsApp, Telegram o cualquier app",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val url = ensureShareUrl()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Sonora Remix", url))
                            onShowMessage("Enlace copiado")
                        }
                    },
                    enabled = !publishing && tracks.isNotEmpty(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Copiar enlace", maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            ensureShareUrl()
                            showQr = !showQr
                        }
                    },
                    enabled = !publishing && tracks.isNotEmpty(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Código QR", maxLines = 1)
                }
            }

            AnimatedVisibility(visible = showQr && shareUrl != null) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        QrCodeImage(content = shareUrl.orEmpty(), size = 190.dp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Escanea desde otro teléfono para abrir en Sonora Remix",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderZip,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Enviar sin internet",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            val readyText = if (offlineSummary.readyCount == offlineSummary.totalCount && offlineSummary.totalCount > 0) {
                                val unit = if (offlineSummary.readyCount == 1) "1 lista" else "${offlineSummary.readyCount} listas"
                                "Incluye el audio para escuchar sin conexión · $unit (~${offlineSummary.estimatedMb} MB)"
                            } else {
                                "${offlineSummary.readyCount} de ${offlineSummary.totalCount} listas para enviar sin conexión (~${offlineSummary.estimatedMb} MB)"
                            }
                            Text(
                                text = readyText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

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
                                        shareFile(context, packFile, "application/zip", "Enviar sin internet")
                                    }.onFailure { err ->
                                        packProgress = null
                                        onShowMessage(err.message ?: "No se pudo preparar el envío sin internet")
                                    }
                                }
                            },
                            enabled = offlineSummary.readyCount > 0 && packProgress == null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Enviar")
                        }
                    }
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showMoreOptions = !showMoreOptions }
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Más opciones",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    imageVector = if (showMoreOptions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (showMoreOptions) "Ocultar más opciones" else "Mostrar más opciones",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = showMoreOptions) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!playlist.shareUrl.isNullOrBlank()) {
                        val sourceName = when (playlist.source) {
                            SourceKind.YOU_TUBE -> "YouTube Music"
                            SourceKind.SPOTIFY -> "Spotify"
                            SourceKind.LOCAL -> "Local"
                        }
                        ListItem(
                            headlineContent = { Text("Enlace de $sourceName") },
                            supportingContent = { Text("Comparte el enlace directo de la plataforma") },
                            leadingContent = { Icon(Icons.Rounded.Link, contentDescription = null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, playlist.shareUrl)
                                }
                                context.startActivity(Intent.createChooser(intent, "Enlace de $sourceName"))
                            },
                        )
                    }
                    ListItem(
                        headlineContent = { Text("Guardar copia de respaldo") },
                        supportingContent = { Text("Archivo ligero para importar después") },
                        leadingContent = { Icon(Icons.Rounded.SaveAlt, contentDescription = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable(enabled = tracks.isNotEmpty()) {
                            scope.launch {
                                val file = withContext(Dispatchers.IO) {
                                    PlaylistPackager.writeSonoraFile(context, payload)
                                }
                                shareFile(context, file, "application/json", "Guardar copia de respaldo")
                            }
                        },
                    )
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
