package io.github.jaimepa17.sonoraremix.auth

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val YOUTUBE_MUSIC_URL = "https://music.youtube.com"
private val PROOF_COOKIES = listOf("SAPISID=", "__Secure-3PAPISID=", "__Secure-1PAPISID=")

/**
 * Full-screen dialog hosting a Google/YouTube Music login `WebView` that captures session cookies
 * once the listener finishes authenticating.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeSignInDialog(
    onCookiesCaptured: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var progress by remember { mutableIntStateOf(0) }
    var capturedAlready by remember { mutableStateOf(false) }
    var hasProofCookies by remember { mutableStateOf(false) }

    fun readYouTubeCookies(): String? {
        val raw = CookieManager.getInstance().getCookie(YOUTUBE_MUSIC_URL).orEmpty()
        val authenticated = PROOF_COOKIES.any { raw.contains(it) }
        hasProofCookies = authenticated
        return if (authenticated && raw.isNotBlank()) raw else null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Iniciar sesión en YouTube Music") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, contentDescription = "Cerrar")
                        }
                    },
                    actions = {
                        if (hasProofCookies) {
                            Button(
                                onClick = {
                                    val cookies = readYouTubeCookies()
                                    if (cookies != null && !capturedAlready) {
                                        capturedAlready = true
                                        onCookiesCaptured(cookies)
                                    }
                                },
                                modifier = Modifier.padding(end = 8.dp),
                            ) {
                                Text("Confirmar")
                            }
                        } else {
                            TextButton(onClick = {
                                val cookies = readYouTubeCookies()
                                if (cookies != null && !capturedAlready) {
                                    capturedAlready = true
                                    onCookiesCaptured(cookies)
                                }
                            }) {
                                Text("Ya inicié sesión")
                            }
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (hasProofCookies) {
                            "Sesión detectada. Finalizando acceso..."
                        } else {
                            "Inicia sesión con tu cuenta de Google en YouTube Music."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            CookieManager.getInstance().apply {
                                setAcceptCookie(true)
                            }
                            WebView(ctx).apply {
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        progress = newProgress
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean = false

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        val host = url.orEmpty()
                                        if (host.startsWith(YOUTUBE_MUSIC_URL)) {
                                            val cookies = readYouTubeCookies()
                                            if (cookies != null && !capturedAlready) {
                                                capturedAlready = true
                                                onCookiesCaptured(cookies)
                                            }
                                        }
                                    }
                                }
                                loadUrl(YOUTUBE_MUSIC_URL)
                            }
                        },
                    )
                }
            }
        }
    }
}
