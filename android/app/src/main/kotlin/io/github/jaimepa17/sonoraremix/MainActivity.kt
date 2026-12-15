package io.github.jaimepa17.sonoraremix

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import io.github.jaimepa17.sonoraremix.auth.SpotifyAuthLauncher
import io.github.jaimepa17.sonoraremix.core.SonoraCoreHolder
import io.github.jaimepa17.sonoraremix.ui.SonoraAppRoot
import io.github.jaimepa17.sonoraremix.ui.SonoraViewModel
import io.github.jaimepa17.sonoraremix.ui.theme.SonoraRemixTheme
import kotlinx.coroutines.launch
import uniffi.sonora_android_core.SourceKind

/** Primary activity hosting Jetpack Compose UI, SAF pickers, notification permission, and Spotify Custom Tabs launch. */
class MainActivity : ComponentActivity() {
    private val viewModel: SonoraViewModel by viewModels()

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val safTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                viewModel.importSafTree(uri)
            }
        }

    private val safDocumentsLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                viewModel.importSafDocuments(uris)
            }
        }

    private val importPlaylistFileLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                viewModel.handleIncomingShareUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SonoraCoreHolder.initialize(applicationContext)
        requestNotificationPermissionIfNeeded()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                SonoraCoreHolder.authUrlEvents.collect { (source, url) ->
                    if (source == SourceKind.SPOTIFY) {
                        SpotifyAuthLauncher.launch(this@MainActivity, url)
                    }
                }
            }
        }

        setContent {
            val brandTheme by viewModel.brandTheme.collectAsStateWithLifecycle()
            SonoraRemixTheme(brandTheme = brandTheme) {
                SonoraAppRoot(
                    viewModel = viewModel,
                    onPickSafFolder = { safTreeLauncher.launch(null) },
                    onPickSafFiles = { safDocumentsLauncher.launch(arrayOf("audio/*")) },
                    onPickImportFile = {
                        importPlaylistFileLauncher.launch(
                            arrayOf("application/octet-stream", "application/json", "application/zip", "*/*"),
                        )
                    },
                )
            }
        }
        intent?.data?.let { data ->
            if (data.scheme != "sonoraremix" || data.host != "auth") {
                viewModel.handleIncomingShareUri(data)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(io.github.jaimepa17.sonoraremix.shortcuts.SonoraShortcuts.EXTRA_NAV_TARGET)
            ?.let { viewModel.handleShortcutTarget(it) }
        intent.data?.let { data ->
            if (data.scheme != "sonoraremix" || data.host != "auth") {
                viewModel.handleIncomingShareUri(data)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
