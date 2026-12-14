package io.github.jaimepa17.sonoraremix.core

import android.content.Context
import io.github.jaimepa17.sonoraremix.auth.PoTokenMinter
import io.github.jaimepa17.sonoraremix.playback.SoloistAudio
import io.github.jaimepa17.sonoraremix.playback.SoloistRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uniffi.sonora_android_core.CoreException
import uniffi.sonora_android_core.LogLevel
import uniffi.sonora_android_core.PlaybackSnapshot
import uniffi.sonora_android_core.PlaybackStatus
import uniffi.sonora_android_core.ProviderStatus
import uniffi.sonora_android_core.RepeatMode
import uniffi.sonora_android_core.SonoraCore
import uniffi.sonora_android_core.SourceKind
import uniffi.sonora_android_core.StateListener
import java.io.File

/** Extracts user-readable error details from UniFFI `CoreException` or standard throwables. */
fun Throwable.readableCoreMessage(): String =
    when (this) {
        is CoreException.Message -> detail
        else -> message?.takeIf { it.isNotBlank() } ?: "Error inesperado"
    }

/**
 * Process-wide singleton hosting the native [SonoraCore] instance, offscreen YouTube PO token
 * minter, and reactive state streams observed by Media3 and Jetpack Compose.
 */
object SonoraCoreHolder {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var coreInstance: SonoraCore? = null

    @Volatile
    private var poTokenMinter: PoTokenMinter? = null

    private val _playback = MutableStateFlow(emptySnapshot())
    val playback: StateFlow<PlaybackSnapshot> = _playback.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _providers = MutableStateFlow<List<ProviderStatus>>(emptyList())
    val providers: StateFlow<List<ProviderStatus>> = _providers.asStateFlow()

    private val _authUrlEvents = MutableSharedFlow<Pair<SourceKind, String>>(extraBufferCapacity = 4)
    val authUrlEvents: SharedFlow<Pair<SourceKind, String>> = _authUrlEvents.asSharedFlow()

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    private val _sessionReadyEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val sessionReadyEvents: SharedFlow<Unit> = _sessionReadyEvents.asSharedFlow()

    private val _sessionsRestoring = MutableStateFlow(true)
    val sessionsRestoring: StateFlow<Boolean> = _sessionsRestoring.asStateFlow()

    val isInitialized: Boolean
        get() = coreInstance != null

    fun initialize(context: Context) {
        if (coreInstance != null) return
        synchronized(this) {
            if (coreInstance != null) return
            val appContext = context.applicationContext
            NativeBridge.nativeInit(appContext)

            val dataDir = File(appContext.filesDir, "sonora").apply { mkdirs() }
            val cacheDir = File(appContext.cacheDir, "sonora").apply { mkdirs() }
            val masterKey = VaultKeyStore.getOrCreateMasterKey(appContext)
            val opener = SafFileOpener(appContext)

            val minter = PoTokenMinter(
                context = appContext,
                onToken = { binding, token ->
                    ioScope.launch {
                        coreInstance?.submitPoToken(binding, token)
                    }
                },
                onError = {
                    ioScope.launch {
                        coreInstance?.failPoToken()
                    }
                },
                onWarmChanged = { warm ->
                    ioScope.launch {
                        coreInstance?.setPoTokenWarm(warm)
                    }
                },
            )
            poTokenMinter = minter

            val listener = object : StateListener {
                override fun onPlaybackChanged(snapshot: PlaybackSnapshot) {
                    _playback.value = snapshot
                    _positionMs.value = snapshot.positionMs.toLong().coerceAtLeast(0L)
                }

                override fun onPositionChanged(positionMs: ULong, durationMs: ULong) {
                    _positionMs.value = positionMs.toLong().coerceAtLeast(0L)
                }

                override fun onProvidersChanged(providers: List<ProviderStatus>) {
                    _providers.value = providers
                }

                override fun onAuthUrl(source: SourceKind, url: String) {
                    _authUrlEvents.tryEmit(source to url)
                }

                override fun onPoTokenRequested(binding: String) {
                    minter.mint(binding)
                }

                override fun onToast(message: String) {
                    _toastEvents.tryEmit(message)
                }
            }

            val created = SonoraCore(
                dataDir = dataDir.absolutePath,
                cacheDir = cacheDir.absolutePath,
                vaultMasterKey = masterKey,
                listener = listener,
                opener = opener,
            )
            coreInstance = created
            runCatching {
                val crashFile = File(dataDir, "last_crash.log")
                if (crashFile.exists()) {
                    val report = crashFile.readText().trim()
                    if (report.isNotEmpty()) {
                        created.appendLog(LogLevel.ERROR, "AndroidCrash", report)
                    }
                    crashFile.delete()
                }
            }
            SoloistRuntime.prepare(appContext)?.let { paths ->
                SoloistAudio.start(paths.pcmFifo)
                created.configureSoloistAndroid(
                    nativeLibDir = paths.nativeLibDir,
                    libDir = paths.libDir,
                    caPem = paths.caPem,
                    workDir = paths.workDir,
                    tmpDir = paths.tmpDir,
                    pcmFifo = paths.pcmFifo,
                )
            }
            _playback.value = created.playbackSnapshot()
            _providers.value = created.providerStatuses()

            ioScope.launch {
                try {
                    runCatching { created.restoreSessions() }
                        .onSuccess { restored ->
                            _providers.value = restored
                            _sessionReadyEvents.tryEmit(Unit)
                        }
                        .onFailure { error ->
                            _toastEvents.tryEmit(error.readableCoreMessage())
                        }
                } finally {
                    _sessionsRestoring.value = false
                }
            }
        }
    }

    fun core(): SonoraCore =
        requireNotNull(coreInstance) { "SonoraCoreHolder must be initialized in Application.onCreate" }

    fun releasePoTokenMinter() {
        poTokenMinter?.release()
    }

    private fun emptySnapshot(): PlaybackSnapshot =
        PlaybackSnapshot(
            status = PlaybackStatus.STOPPED,
            currentTrack = null,
            positionMs = 0uL,
            durationMs = 0uL,
            bufferedMs = 0uL,
            queue = emptyList(),
            queueIndex = null,
            shuffle = false,
            repeat = RepeatMode.OFF,
            volume = 1f,
            normalized = true,
            eqEnabled = false,
            eqBandsDb = List(10) { 0f },
            canDjNext = false,
            radioActive = false,
            error = null,
        )
}
