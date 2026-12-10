package io.github.jaimepa17.sonoraremix.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

private const val RELEASES_API_URL =
  "https://api.github.com/repos/jaimepa17/sonora-remix/releases?per_page=15"
private const val TAG_PREFIX = "android-v"
private const val CONNECT_TIMEOUT_MS = 12_000
private const val READ_TIMEOUT_MS = 25_000

data class ReleaseUpdate(
  val tag: String,
  val version: String,
  val notes: String,
  val apkUrl: String,
  val apkName: String,
  val sizeBytes: Long,
)

object UpdateManager {
  suspend fun checkForUpdate(currentVersion: String): ReleaseUpdate? = withContext(Dispatchers.IO) {
    val connection = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
      requestMethod = "GET"
      connectTimeout = CONNECT_TIMEOUT_MS
      readTimeout = READ_TIMEOUT_MS
      setRequestProperty("Accept", "application/vnd.github+json")
      setRequestProperty("User-Agent", "SonoraRemix-Android/$currentVersion")
    }
    try {
      val code = connection.responseCode
      if (code !in 200..299) {
        error("GitHub API devolvió HTTP $code")
      }
      val body = connection.inputStream.bufferedReader().use { it.readText() }
      parseLatestAndroidRelease(body, currentVersion)
    } finally {
      connection.disconnect()
    }
  }

  suspend fun downloadApk(
    context: Context,
    update: ReleaseUpdate,
    onProgress: (Float) -> Unit,
  ): File = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    dir.listFiles()?.forEach { old ->
      if (old.name != update.apkName) {
        old.delete()
      }
    }
    val target = File(dir, update.apkName)
    val temp = File(dir, "${update.apkName}.part")
    temp.delete()

    val connection = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
      instanceFollowRedirects = true
      connectTimeout = CONNECT_TIMEOUT_MS
      readTimeout = 60_000
      setRequestProperty("User-Agent", "SonoraRemix-Android")
    }
    try {
      val code = connection.responseCode
      if (code !in 200..299) {
        error("Descarga fallida (HTTP $code)")
      }
      val total = connection.contentLengthLong.takeIf { it > 0 } ?: update.sizeBytes
      var downloaded = 0L
      connection.inputStream.use { input ->
        temp.outputStream().use { output ->
          val buffer = ByteArray(16 * 1024)
          while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            downloaded += read
            if (total > 0) {
              onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
            }
          }
        }
      }
      target.delete()
      if (!temp.renameTo(target)) {
        temp.copyTo(target, overwrite = true)
        temp.delete()
      }
      onProgress(1f)
      target
    } finally {
      connection.disconnect()
    }
  }

  /**
   * Launches Android's package installer for [apkFile], or opens the "Install unknown apps"
   * permission screen if the user hasn't allowed installs from this app yet.
   * Returns `true` if the installer was launched, `false` if permission settings were opened.
   */
  fun installApk(context: Context, apkFile: File): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      !context.packageManager.canRequestPackageInstalls()
    ) {
      val permIntent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}"),
      ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(permIntent)
      return false
    }

    val uri = FileProvider.getUriForFile(
      context,
      "${context.packageName}.fileprovider",
      apkFile,
    )
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, "application/vnd.android.package-archive")
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
    return true
  }

  internal fun parseLatestAndroidRelease(
    jsonText: String,
    currentVersion: String,
  ): ReleaseUpdate? {
    val array = JSONArray(jsonText)
    var best: ReleaseUpdate? = null
    for (i in 0 until array.length()) {
      val obj = array.optJSONObject(i) ?: continue
      if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) continue
      val tag = obj.optString("tag_name", "")
      if (!tag.startsWith(TAG_PREFIX)) continue
      val version = tag.removePrefix(TAG_PREFIX).trim()
      if (compareVersions(version, currentVersion) <= 0) continue

      val assets = obj.optJSONArray("assets") ?: continue
      var apkUrl = ""
      var apkName = ""
      var apkSize = 0L
      for (j in 0 until assets.length()) {
        val asset = assets.optJSONObject(j) ?: continue
        val name = asset.optString("name", "")
        if (name.endsWith(".apk") && !name.endsWith("-unsigned.apk")) {
          apkUrl = asset.optString("browser_download_url", "")
          apkName = name
          apkSize = asset.optLong("size", 0L)
          break
        }
      }
      if (apkUrl.isBlank()) continue
      val candidate = ReleaseUpdate(
        tag = tag,
        version = version,
        notes = obj.optString("body", "").trim(),
        apkUrl = apkUrl,
        apkName = apkName,
        sizeBytes = apkSize,
      )
      if (best == null || compareVersions(candidate.version, best.version) > 0) {
        best = candidate
      }
    }
    return best
  }

  internal fun compareVersions(remote: String, current: String): Int {
    val rClean = remote.removePrefix(TAG_PREFIX).removePrefix("v")
    val cClean = current.removePrefix(TAG_PREFIX).removePrefix("v")
    val rParts = rClean.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val cParts = cClean.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val maxLen = maxOf(rParts.size, cParts.size)
    for (idx in 0 until maxLen) {
      val r = rParts.getOrElse(idx) { 0 }
      val c = cParts.getOrElse(idx) { 0 }
      if (r != c) return r.compareTo(c)
    }
    val rPre = rClean.contains('-')
    val cPre = cClean.contains('-')
    return when {
      !rPre && cPre -> 1
      rPre && !cPre -> -1
      else -> 0
    }
  }
}
