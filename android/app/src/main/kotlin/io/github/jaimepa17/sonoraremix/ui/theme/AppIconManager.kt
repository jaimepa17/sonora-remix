package io.github.jaimepa17.sonoraremix.ui.theme

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Switches the launcher `<activity-alias>` so the app icon matches the selected [BrandTheme].
 */
object AppIconManager {
    private val aliases = mapOf(
        BrandTheme.OBSIDIAN_CORAL to "io.github.jaimepa17.sonoraremix.MainActivityCoral",
        BrandTheme.HIFI_AMBER to "io.github.jaimepa17.sonoraremix.MainActivityAmber",
        BrandTheme.STUDIO_CYAN to "io.github.jaimepa17.sonoraremix.MainActivityCyan",
        BrandTheme.MONOCHROME to "io.github.jaimepa17.sonoraremix.MainActivityMono",
    )

    fun applyForTheme(context: Context, theme: BrandTheme) {
        val pm = context.packageManager
        val pkg = context.packageName
        val target = aliases[theme] ?: return

        runCatching {
            pm.setComponentEnabledSetting(
                ComponentName(pkg, target),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            aliases.values.filter { it != target }.forEach { other ->
                pm.setComponentEnabledSetting(
                    ComponentName(pkg, other),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
    }
}
