package io.github.jaimepa17.sonoraremix.offline

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import io.github.jaimepa17.sonoraremix.R
import io.github.jaimepa17.sonoraremix.core.SonoraCoreHolder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import uniffi.sonora_android_core.ArtistRefDto
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.TrackDto
import java.util.concurrent.TimeUnit

data class DownloadProgress(
    val activeTitle: String? = null,
    val completed: Int = 0,
    val total: Int = 0,
    val downloadingKeys: Set<String> = emptySet(),
)

object DownloadQueue {
    private const val PREFS = "sonora_offline_prefs"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_OFFLINE_MODE = "offline_mode"

    private val _progress = MutableStateFlow(DownloadProgress())
    val progress: StateFlow<DownloadProgress> = _progress.asStateFlow()

    private val _downloadCompletedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val downloadCompletedEvents: SharedFlow<Unit> = _downloadCompletedEvents.asSharedFlow()

    private val _unavailableKeys = MutableStateFlow<Set<String>>(emptySet())
    val unavailableKeys: StateFlow<Set<String>> = _unavailableKeys.asStateFlow()

    private val _unavailableEvents = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 16)
    val unavailableEvents: SharedFlow<Pair<String, String>> = _unavailableEvents.asSharedFlow()

    fun trackKey(source: SourceKind, id: String): String = "${source.name}:$id"

    internal fun updateProgress(progress: DownloadProgress) {
        _progress.value = progress
    }

    internal fun notifyCompleted() {
        _downloadCompletedEvents.tryEmit(Unit)
    }

    internal fun markUnavailable(key: String, title: String) {
        _unavailableKeys.value = _unavailableKeys.value + key
        _unavailableEvents.tryEmit(key to title)
    }

    fun isWifiOnly(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WIFI_ONLY, true)

    fun setWifiOnly(context: Context, wifiOnly: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WIFI_ONLY, wifiOnly)
            .apply()
    }

    fun isOfflineMode(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_OFFLINE_MODE, false)

    fun setOfflineMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_OFFLINE_MODE, enabled)
            .apply()
    }

    fun enqueue(context: Context, tracks: List<TrackDto>) {
        if (tracks.isEmpty()) return
        val arr = JSONArray()
        tracks.forEach { t ->
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("source", t.source.name)
                    put("title", t.title)
                    put("artists", t.artists)
                    put("album", t.album)
                    if (t.albumId != null) put("albumId", t.albumId)
                    if (t.coverUrl != null) put("coverUrl", t.coverUrl)
                    put("durationMs", t.durationMs.toLong())
                    put("explicit", t.explicit)
                    put("playable", t.playable)
                    put("trackNumber", t.trackNumber.toInt())
                },
            )
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (isWifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .build()
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setInputData(Data.Builder().putString(DownloadWorker.KEY_TRACKS_JSON, arr.toString()).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "sonora_offline_download",
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
    }
}

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val raw = inputData.getString(KEY_TRACKS_JSON) ?: return Result.failure()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return Result.failure()
        val tracks = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val source = runCatching { SourceKind.valueOf(obj.getString("source")) }.getOrNull() ?: continue
                add(
                    TrackDto(
                        id = obj.getString("id"),
                        source = source,
                        title = obj.optString("title"),
                        artists = obj.optString("artists"),
                        artistIds = emptyList<ArtistRefDto>(),
                        album = obj.optString("album"),
                        albumId = obj.optString("albumId").takeIf { it.isNotEmpty() },
                        coverUrl = obj.optString("coverUrl").takeIf { it.isNotEmpty() },
                        durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L).toULong(),
                        explicit = obj.optBoolean("explicit", false),
                        playable = obj.optBoolean("playable", true),
                        trackNumber = obj.optInt("trackNumber", 0).coerceAtLeast(0).toUInt(),
                    ),
                )
            }
        }
        if (tracks.isEmpty()) return Result.success()

        SonoraCoreHolder.initialize(applicationContext)
        val core = SonoraCoreHolder.core()
        ensureChannel()

        val pendingKeys = tracks.mapTo(linkedSetOf()) { DownloadQueue.trackKey(it.source, it.id) }
        try {
            for ((idx, item) in tracks.withIndex()) {
                if (isStopped) return Result.retry()
                DownloadQueue.updateProgress(
                    DownloadProgress(
                        activeTitle = item.title,
                        completed = idx,
                        total = tracks.size,
                        downloadingKeys = pendingKeys.toSet(),
                    ),
                )
                setForeground(createForegroundInfo(item.title, idx + 1, tracks.size))
                val key = DownloadQueue.trackKey(item.source, item.id)
                val attempt = runCatching { core.downloadTrack(item) }
                if (attempt.isSuccess) {
                    pendingKeys.remove(key)
                    item.coverUrl?.takeIf { it.isNotBlank() }?.let { url ->
                        runCatching {
                            SingletonImageLoader.get(applicationContext).execute(
                                ImageRequest.Builder(applicationContext)
                                    .data(url)
                                    .diskCachePolicy(CachePolicy.ENABLED)
                                    .memoryCachePolicy(CachePolicy.DISABLED)
                                    .build(),
                            )
                        }
                    }
                    DownloadQueue.notifyCompleted()
                } else {
                    val msg = attempt.exceptionOrNull()?.message.orEmpty()
                    if (msg.contains("[UNAVAILABLE]")) {
                        pendingKeys.remove(key)
                        DownloadQueue.markUnavailable(key, item.title)
                    } else if (runAttemptCount < 3) {
                        return Result.retry()
                    }
                }
            }
            return Result.success()
        } finally {
            DownloadQueue.updateProgress(DownloadProgress())
        }
    }

    private fun ensureChannel() {
        val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Descargas sin conexión",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    private fun createForegroundInfo(title: String, index: Int, total: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Descargando ($index/$total)")
            .setContentText(title)
            .setProgress(total, index, false)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_TRACKS_JSON = "tracks_json"
        private const val CHANNEL_ID = "sonora_downloads"
        private const val NOTIFICATION_ID = 2002
    }
}
