package io.github.jaimepa17.sonoraremix.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

/** Opens Spotify's OAuth PKCE authorization URL in Chrome Custom Tabs (or default browser). */
object SpotifyAuthLauncher {
    fun launch(context: Context, url: String) {
        val uri = Uri.parse(url)
        val customTabs = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        if (context !is android.app.Activity) {
            customTabs.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            customTabs.launchUrl(context, uri)
        }.onFailure {
            val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(fallback)
        }
    }
}
