package io.github.jaimepa17.sonoraremix.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.jaimepa17.sonoraremix.BuildConfig
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import uniffi.sonora_android_core.LogEntryDto
import uniffi.sonora_android_core.LogLevel

private const val GITHUB_NEW_ISSUE_BASE =
  "https://github.com/jaimepa17/sonora-remix/issues/new"

object LogsFormatter {
  private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

  fun formatTimestamp(timestampMs: Long): String =
    synchronized(timeFormat) { timeFormat.format(Date(timestampMs)) }

  fun formatEntry(entry: LogEntryDto): String {
    val level = when (entry.level) {
      LogLevel.ERROR -> "ERROR"
      LogLevel.WARN -> "WARN"
      LogLevel.INFO -> "INFO"
    }
    return "${formatTimestamp(entry.timestampMs.toLong())} [$level] ${entry.tag}: ${entry.message}"
  }

  fun formatReport(
    logs: List<LogEntryDto>,
    versionName: String = BuildConfig.VERSION_NAME,
    sdkInt: Int = Build.VERSION.SDK_INT,
    deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    abis: String = Build.SUPPORTED_ABIS.joinToString(", "),
  ): String {
    val header = buildString {
      appendLine("Sonora Remix Android v$versionName")
      appendLine("Dispositivo: $deviceModel (Android API $sdkInt, ABIs: $abis)")
      appendLine("Entradas: ${logs.size}")
      appendLine("---")
    }
    val body = if (logs.isEmpty()) {
      "(sin registros capturados)"
    } else {
      logs.joinToString("\n") { formatEntry(it) }
    }
    return header + body
  }

  fun buildGitHubIssueUrl(
    logs: List<LogEntryDto>,
    versionName: String = BuildConfig.VERSION_NAME,
    sdkInt: Int = Build.VERSION.SDK_INT,
    deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    abis: String = Build.SUPPORTED_ABIS.joinToString(", "),
  ): String {
    val lastError = logs.lastOrNull { it.level == LogLevel.ERROR }
    val title = if (lastError != null) {
      "[Android v$versionName] ${lastError.message.take(70)}"
    } else {
      "[Android v$versionName] Reporte de fallo"
    }
    val recentTail = logs.takeLast(20).joinToString("\n") { formatEntry(it) }
    val body = buildString {
      appendLine("### Entorno")
      appendLine("- App: Sonora Remix Android v$versionName")
      appendLine("- Dispositivo: $deviceModel (Android API $sdkInt, ABIs: $abis)")
      appendLine()
      appendLine("### Descripción")
      appendLine("<!-- Explica qué estabas haciendo cuando ocurrió el fallo -->")
      appendLine()
      appendLine("### Registros recientes")
      appendLine("```")
      appendLine(recentTail.ifBlank { "(sin registros)" }.take(1400))
      appendLine("```")
    }
    val encTitle = URLEncoder.encode(title, "UTF-8")
    val encBody = URLEncoder.encode(body, "UTF-8")
    return "$GITHUB_NEW_ISSUE_BASE?title=$encTitle&body=$encBody"
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsSheet(
  logs: List<LogEntryDto>,
  onRefresh: () -> Unit,
  onClear: () -> Unit,
  onShowMessage: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var showAdvanced by remember { mutableStateOf(false) }

  val exportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("text/plain"),
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    runCatching {
      context.contentResolver.openOutputStream(uri)?.use { stream ->
        stream.write(LogsFormatter.formatReport(logs).toByteArray(Charsets.UTF_8))
      } ?: error("No se pudo abrir el archivo de destino")
    }.onSuccess {
      onShowMessage("Logs avanzados exportados a .txt")
    }.onFailure { err ->
      onShowMessage("Error al exportar .txt: ${err.message}")
    }
  }

  val visibleLogs = remember(logs, showAdvanced) {
    val filtered = if (showAdvanced) {
      logs
    } else {
      logs.filter { it.level == LogLevel.ERROR || it.level == LogLevel.WARN }
    }
    filtered.asReversed()
  }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .fillMaxHeight(0.88f)
        .padding(horizontal = 20.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column {
          Text("Registros y diagnóstico", style = MaterialTheme.typography.titleLarge)
          val errors = logs.count { it.level == LogLevel.ERROR }
          val warns = logs.count { it.level == LogLevel.WARN }
          Text(
            text = "${logs.size} totales · $errors errores · $warns avisos",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        TextButton(onClick = onRefresh) {
          Text("Actualizar")
        }
      }

      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilterChip(
          selected = !showAdvanced,
          onClick = { showAdvanced = false },
          label = { Text("Errores y avisos") },
        )
        FilterChip(
          selected = showAdvanced,
          onClick = { showAdvanced = true },
          label = { Text("Avanzado (${logs.size})") },
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedButton(
          onClick = {
            copyToClipboard(context, LogsFormatter.formatReport(logs))
            onShowMessage("Registros copiados al portapapeles")
          },
          modifier = Modifier.weight(1f),
        ) {
          Icon(Icons.Rounded.ContentCopy, contentDescription = null)
          Text(" Copiar", maxLines = 1)
        }

        OutlinedButton(
          onClick = {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            exportLauncher.launch("sonora-remix-logs-$stamp.txt")
          },
          modifier = Modifier.weight(1f),
        ) {
          Icon(Icons.Rounded.SaveAlt, contentDescription = null)
          Text(" .txt", maxLines = 1)
        }

        Button(
          onClick = {
            copyToClipboard(context, LogsFormatter.formatReport(logs))
            val url = LogsFormatter.buildGitHubIssueUrl(logs)
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            runCatching { context.startActivity(intent) }
              .onSuccess {
                onShowMessage("Logs copiados; abriendo reporte en GitHub")
              }
              .onFailure {
                onShowMessage("No se pudo abrir el navegador; logs copiados")
              }
          },
          modifier = Modifier.weight(1.1f),
        ) {
          Icon(Icons.Rounded.BugReport, contentDescription = null)
          Text(" Reportar", maxLines = 1)
        }

        TextButton(onClick = onClear) {
          Icon(Icons.Rounded.DeleteSweep, contentDescription = "Limpiar registros")
        }
      }

      if (visibleLogs.isEmpty()) {
        Card(
          colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
          ),
        ) {
          Text(
            text = if (showAdvanced) {
              "No hay registros todavía. Los eventos del motor, proveedores y pánicos se guardan aquí."
            } else {
              "No hay errores ni avisos registrados. Activa 'Avanzado' o exporta el .txt para ver el historial completo."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
          )
        }
      } else {
        LazyColumn(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(visibleLogs) { entry ->
            LogEntryCard(entry = entry)
          }
          item { Spacer(modifier = Modifier.height(16.dp)) }
        }
      }
    }
  }
}

@Composable
private fun LogEntryCard(entry: LogEntryDto) {
  val (badgeBg, badgeFg, label) = when (entry.level) {
    LogLevel.ERROR -> Triple(
      MaterialTheme.colorScheme.errorContainer,
      MaterialTheme.colorScheme.onErrorContainer,
      "ERROR",
    )
    LogLevel.WARN -> Triple(
      MaterialTheme.colorScheme.tertiaryContainer,
      MaterialTheme.colorScheme.onTertiaryContainer,
      "WARN",
    )
    LogLevel.INFO -> Triple(
      MaterialTheme.colorScheme.surfaceVariant,
      MaterialTheme.colorScheme.onSurfaceVariant,
      "INFO",
    )
  }

  Card(
    colors = CardDefaults.cardColors(
      containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          color = badgeBg,
          shape = MaterialTheme.shapes.extraSmall,
        ) {
          Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = badgeFg,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
        Text(
          text = LogsFormatter.formatTimestamp(entry.timestampMs.toLong()),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
          text = entry.tag,
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
        )
      }
      Text(
        text = entry.message,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
      )
    }
  }
}

private fun copyToClipboard(context: Context, text: String) {
  val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
  manager.setPrimaryClip(ClipData.newPlainText("Sonora Remix Logs", text))
}
