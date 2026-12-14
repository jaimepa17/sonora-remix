package io.github.jaimepa17.sonoraremix.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.jaimepa17.sonoraremix.BuildConfig
import io.github.jaimepa17.sonoraremix.ui.UpdateUiState
import io.github.jaimepa17.sonoraremix.ui.theme.BrandTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import io.github.jaimepa17.sonoraremix.ui.components.SourceBadge
import io.github.jaimepa17.sonoraremix.ui.format.PlaybackFormatters
import uniffi.sonora_android_core.AuthState
import uniffi.sonora_android_core.LogEntryDto
import uniffi.sonora_android_core.LogLevel
import uniffi.sonora_android_core.PlaybackSnapshot
import uniffi.sonora_android_core.ProviderStatus
import uniffi.sonora_android_core.SafRootDto
import uniffi.sonora_android_core.SoloistStatusDto
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.VaultUsageDto

/**
 * Settings screen managing provider authentication (Spotify PKCE, YouTube Music WebView cookies),
 * SAF local folder imports, audio DSP (normalization + 10-band EQ), updates, and diagnostic logs.
 */
@Composable
fun SettingsScreen(
    providers: List<ProviderStatus>,
    safRoots: List<SafRootDto>,
    snapshot: PlaybackSnapshot,
    logs: List<LogEntryDto>,
    updateState: UpdateUiState,
    soloistStatus: SoloistStatusDto?,
    soloistBusy: Boolean,
    brandTheme: BrandTheme,
    dynamicArtworkColors: Boolean,
    syncAppIcon: Boolean = true,
    wifiOnlyDownloads: Boolean,
    manualOfflineMode: Boolean = false,
    isNetworkAvailable: Boolean = true,
    vaultUsage: VaultUsageDto?,
    onSignInSpotify: () -> Unit,
    onCancelSpotify: () -> Unit,
    onOpenYouTubeSignIn: () -> Unit,
    onSignOut: (SourceKind) -> Unit,
    onSetupSoloist: (String) -> Unit,
    onSetSoloistEnabled: (Boolean) -> Unit,
    onRemoveSoloist: () -> Unit,
    onSelectBrandTheme: (BrandTheme) -> Unit,
    onSetDynamicArtworkColors: (Boolean) -> Unit,
    onSetSyncAppIcon: (Boolean) -> Unit = {},
    onSetWifiOnlyDownloads: (Boolean) -> Unit,
    onSetManualOfflineMode: (Boolean) -> Unit = {},
    onClearAudioCache: () -> Unit,
    onClearDownloads: () -> Unit,
    onPickSafFolder: () -> Unit,
    onPickSafFiles: () -> Unit,
    onRemoveSafRoot: (String) -> Unit,
    onSetNormalization: (Boolean) -> Unit,
    onSetEqualizer: (Boolean, List<Float>) -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onRefreshLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val eqDraft = remember { mutableStateListOf<Float>().apply { repeat(10) { add(0f) } } }
    var showLogsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(snapshot.eqBandsDb) {
        for (i in 0 until 10) {
            eqDraft[i] = snapshot.eqBandsDb.getOrElse(i) { 0f }
        }
    }

    val spotify = providers.firstOrNull { it.source == SourceKind.SPOTIFY }
    val youtube = providers.firstOrNull { it.source == SourceKind.YOU_TUBE }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Text(
                text = "Ajustes",
                style = MaterialTheme.typography.headlineSmall,
            )
        }

        item {
            Text("Cuentas de streaming", style = MaterialTheme.typography.titleMedium)
        }

        item {
            ProviderCard(
                source = SourceKind.SPOTIFY,
                title = "Spotify",
                status = spotify,
                connectLabel = "Conectar con Spotify",
                onConnect = onSignInSpotify,
                onCancel = onCancelSpotify,
                onDisconnect = { onSignOut(SourceKind.SPOTIFY) },
            )
        }

        if (soloistStatus?.supported == true) {
            item {
                SoloistCard(
                    status = soloistStatus,
                    busy = soloistBusy,
                    onSetup = onSetupSoloist,
                    onSetEnabled = onSetSoloistEnabled,
                    onRemove = onRemoveSoloist,
                )
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Apariencia", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Tema base",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BrandTheme.entries.forEach { theme ->
                            val selected = theme == brandTheme
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .then(
                                        if (selected) {
                                            Modifier.border(
                                                1.5.dp,
                                                MaterialTheme.colorScheme.primary,
                                                RoundedCornerShape(999.dp),
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .clickable { onSelectBrandTheme(theme) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Spacer(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(Color(theme.previewHex)),
                                    )
                                    Text(
                                        text = theme.label,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Color dinámico por carátula", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "Adapta los colores del reproductor a la portada con contraste garantizado.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = dynamicArtworkColors,
                            onCheckedChange = onSetDynamicArtworkColors,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Sincronizar ícono con el tema", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "Cambia el ícono del launcher al elegir una paleta",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = syncAppIcon,
                            onCheckedChange = onSetSyncAppIcon,
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Almacenamiento y descargas", style = MaterialTheme.typography.titleMedium)
                    val cacheMb = (vaultUsage?.cacheBytes?.toLong() ?: 0L) / (1024L * 1024L)
                    val downloadsMb = (vaultUsage?.downloadsBytes?.toLong() ?: 0L) / (1024L * 1024L)
                    Text(
                        text = "Caché de audio: ${cacheMb} MB · Descargas offline: ${downloadsMb} MB",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Modo sin conexión", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = when {
                                    manualOfflineMode -> "Activado manualmente · solo descargas y música local"
                                    !isNetworkAvailable -> "Sin red detectada · reproduciendo contenido guardado"
                                    else -> "YouTube Music y Local usan el Vault cifrado offline"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = manualOfflineMode,
                            onCheckedChange = onSetManualOfflineMode,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Descargar solo con Wi-Fi", style = MaterialTheme.typography.bodyLarge)
                        Switch(
                            checked = wifiOnlyDownloads,
                            onCheckedChange = onSetWifiOnlyDownloads,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = onClearAudioCache) {
                            Text("Limpiar caché")
                        }
                        OutlinedButton(onClick = onClearDownloads) {
                            Text("Borrar descargas")
                        }
                    }
                }
            }
        }

        item {
            ProviderCard(
                source = SourceKind.YOU_TUBE,
                title = "YouTube Music",
                status = youtube,
                connectLabel = "Iniciar sesión en YouTube Music",
                onConnect = onOpenYouTubeSignIn,
                onCancel = null,
                onDisconnect = { onSignOut(SourceKind.YOU_TUBE) },
            )
        }

        item {
            Text("Música local (Storage Access Framework)", style = MaterialTheme.typography.titleMedium)
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Sonora Remix nunca escanea tu almacenamiento automáticamente. Elige solo las carpetas o archivos que quieras indexar.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = onPickSafFolder) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(" Añadir carpeta", modifier = Modifier.padding(start = 6.dp))
                        }
                        OutlinedButton(onClick = onPickSafFiles) {
                            Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(" Archivos", modifier = Modifier.padding(start = 6.dp))
                        }
                    }

                    if (safRoots.isNotEmpty()) {
                        HorizontalDivider()
                        for (root in safRoots) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(root.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "${root.trackCount} pistas indexadas",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { onRemoveSafRoot(root.uri) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Eliminar ${root.label}")
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Text("Motor de sonido (Rust AAudio + DSP)", style = MaterialTheme.typography.titleMedium)
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Normalización de volumen", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Equilibra la ganancia entre canciones y fuentes",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = snapshot.normalized,
                            onCheckedChange = onSetNormalization,
                        )
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.Equalizer, contentDescription = null)
                            Text("Ecualizador de 10 bandas", style = MaterialTheme.typography.bodyLarge)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    for (i in 0 until 10) {
                                        eqDraft[i] = 0f
                                    }
                                    onSetEqualizer(snapshot.eqEnabled, List(10) { 0f })
                                },
                            ) {
                                Text("Reset")
                            }
                            Switch(
                                checked = snapshot.eqEnabled,
                                onCheckedChange = { enabled ->
                                    onSetEqualizer(enabled, eqDraft.toList())
                                },
                            )
                        }
                    }

                    for (band in 0 until 10) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = PlaybackFormatters.eqBandLabel(band),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.width(48.dp),
                            )
                            Slider(
                                value = eqDraft[band],
                                onValueChange = { eqDraft[band] = it },
                                onValueChangeFinished = {
                                    onSetEqualizer(snapshot.eqEnabled, eqDraft.toList())
                                },
                                valueRange = -12f..12f,
                                enabled = snapshot.eqEnabled,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = PlaybackFormatters.formatDecibels(eqDraft[band]),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.width(56.dp),
                            )
                        }
                    }
                }
            }
        }

        item {
            Text("Actualizaciones y diagnóstico", style = MaterialTheme.typography.titleMedium)
        }

        item {
            UpdateCard(
                updateState = updateState,
                onCheckUpdates = onCheckUpdates,
                onDownloadUpdate = onDownloadUpdate,
                onInstallUpdate = onInstallUpdate,
            )
        }

        item {
            val errorCount = logs.count { it.level == LogLevel.ERROR }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.BugReport, contentDescription = null)
                        Text("Registros y diagnóstico", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = if (errorCount > 0) {
                            "${logs.size} registros guardados ($errorCount errores). Puedes copiarlos o abrir un reporte en GitHub."
                        } else {
                            "${logs.size} registros guardados. Los fallos de red, motor y pánicos se registran automáticamente."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            onRefreshLogs()
                            showLogsSheet = true
                        },
                    ) {
                        Text("Ver registros y reportar")
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Sonora Remix Android v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Motor Rust (engine/sound/cpal AAudio) integrado con Android Media3 MediaLibraryService.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }

    if (showLogsSheet) {
        LogsSheet(
            logs = logs,
            onRefresh = onRefreshLogs,
            onClear = onClearLogs,
            onShowMessage = onShowMessage,
            onDismiss = { showLogsSheet = false },
        )
    }
}

@Composable
private fun UpdateCard(
    updateState: UpdateUiState,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.SystemUpdate, contentDescription = null)
                Text("Actualizaciones", style = MaterialTheme.typography.titleMedium)
            }

            when (updateState) {
                UpdateUiState.Idle -> {
                    Text(
                        text = "Versión instalada: v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = onCheckUpdates) {
                        Text("Buscar actualizaciones")
                    }
                }
                UpdateUiState.Checking -> {
                    Text(
                        text = "Comprobando releases en GitHub...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is UpdateUiState.UpToDate -> {
                    Text(
                        text = "Estás al día (v${updateState.currentVersion}).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = onCheckUpdates) {
                        Text("Comprobar de nuevo")
                    }
                }
                is UpdateUiState.Available -> {
                    Text(
                        text = "Nueva versión disponible: v${updateState.update.version} (actual: v${BuildConfig.VERSION_NAME})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (updateState.update.notes.isNotBlank()) {
                        Text(
                            text = updateState.update.notes.take(280),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onDownloadUpdate) {
                            Text("Descargar e instalar")
                        }
                        OutlinedButton(onClick = onCheckUpdates) {
                            Text("Recomprobar")
                        }
                    }
                }
                is UpdateUiState.Downloading -> {
                    val pct = (updateState.progress * 100).toInt().coerceIn(0, 100)
                    Text(
                        text = "Descargando v${updateState.update.version}... $pct%",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LinearProgressIndicator(
                        progress = { updateState.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is UpdateUiState.ReadyToInstall -> {
                    Text(
                        text = "APK v${updateState.update.version} descargado y listo para instalar.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Button(onClick = onInstallUpdate) {
                        Text("Instalar APK")
                    }
                }
                is UpdateUiState.Error -> {
                    Text(
                        text = updateState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(onClick = onCheckUpdates) {
                        Text("Reintentar")
                    }
                }
            }
        }
    }
}

@Composable
private fun SoloistCard(
    status: SoloistStatusDto,
    busy: Boolean,
    onSetup: (String) -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    var apiKey by remember { mutableStateOf("") }
    val stateLabel = when {
        status.ready -> "Activo"
        status.paired -> "Emparejado"
        status.installed -> "Instalado"
        else -> "No configurado"
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Spotify Soloist (reproductor oficial)", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = stateLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (status.ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "Usa el reproductor oficial de Spotify (FLAC / 320 kbps / DJ) cuando tu cuenta rechaza las llaves nativas.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (status.version != null) {
                val days = status.daysLeft?.let { " · $it días restantes" }.orEmpty()
                Text(
                    text = "Versión ${status.version}$days",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (!status.paired) {
                OutlinedButton(
                    onClick = { uriHandler.openUri(status.dashboardUrl) },
                    enabled = !busy,
                ) {
                    Text("Abrir Spotify Developer Dashboard")
                }
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Soloist API key") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { onSetup(apiKey) },
                    enabled = !busy && apiKey.isNotBlank(),
                ) {
                    Text("Descargar y activar Soloist")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Usar Soloist para Spotify", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = status.enabled,
                        onCheckedChange = onSetEnabled,
                        enabled = !busy,
                    )
                }
                OutlinedButton(
                    onClick = onRemove,
                    enabled = !busy,
                ) {
                    Text("Desinstalar Soloist")
                }
            }
        }
    }
}

@Composable
private fun ProviderCard(
    source: SourceKind,
    title: String,
    status: ProviderStatus?,
    connectLabel: String,
    onConnect: () -> Unit,
    onCancel: (() -> Unit)?,
    onDisconnect: () -> Unit,
) {
    val authState = status?.authState ?: AuthState.SIGNED_OUT
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    SourceBadge(source = source)
                }
                Text(
                    text = when (authState) {
                        AuthState.SIGNED_IN -> status?.displayName ?: "Conectado"
                        AuthState.SIGNING_IN -> "Iniciando sesión…"
                        AuthState.ERROR -> "Error"
                        AuthState.SIGNED_OUT -> "Desconectado"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (authState == AuthState.ERROR) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            status?.error?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when (authState) {
                    AuthState.SIGNED_IN -> {
                        OutlinedButton(onClick = onDisconnect) {
                            Text("Cerrar sesión")
                        }
                    }

                    AuthState.SIGNING_IN -> {
                        if (onCancel != null) {
                            OutlinedButton(onClick = onCancel) {
                                Text("Cancelar")
                            }
                        }
                    }

                    AuthState.SIGNED_OUT,
                    AuthState.ERROR -> {
                        Button(onClick = onConnect) {
                            Text(connectLabel)
                        }
                    }
                }
            }
        }
    }
}
