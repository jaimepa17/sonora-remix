package io.github.jaimepa17.sonoraremix.shortcuts

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.jaimepa17.sonoraremix.MainActivity
import io.github.jaimepa17.sonoraremix.R
import uniffi.sonora_android_core.PlaylistDto

object SonoraShortcuts {
    const val EXTRA_NAV_TARGET = "sonora_nav_target"
    const val NAV_SEARCH = "search"
    const val NAV_MIXED = "mixed"
    const val NAV_DOWNLOADS = "downloads"

    fun publish(context: Context, mixedPlaylists: List<PlaylistDto>) {
        val shortcuts = mutableListOf<ShortcutInfoCompat>()

        shortcuts += ShortcutInfoCompat.Builder(context, "shortcut_search")
            .setShortLabel("Buscar")
            .setLongLabel("Buscar música")
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(navIntent(context, NAV_SEARCH))
            .build()

        shortcuts += ShortcutInfoCompat.Builder(context, "shortcut_downloads")
            .setShortLabel("Descargas")
            .setLongLabel("Música sin conexión")
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(navIntent(context, NAV_DOWNLOADS))
            .build()

        mixedPlaylists.take(2).forEachIndexed { idx, pl ->
            shortcuts += ShortcutInfoCompat.Builder(context, "shortcut_mix_$idx")
                .setShortLabel(pl.name.take(18))
                .setLongLabel(pl.name)
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(navIntent(context, "$NAV_MIXED:${pl.id}"))
                .build()
        }

        runCatching {
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }
    }

    private fun navIntent(context: Context, target: String): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(EXTRA_NAV_TARGET, target)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
}
