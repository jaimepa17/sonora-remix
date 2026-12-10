package io.github.jaimepa17.sonoraremix.core

import android.content.Context
import android.net.Uri
import uniffi.sonora_android_core.FileOpener

/** Opens listener-selected SAF `content://` URIs as detached read-only POSIX file descriptors. */
class SafFileOpener(context: Context) : FileOpener {
    private val resolver = context.applicationContext.contentResolver

    override fun openContentFd(uri: String): Int? =
        runCatching {
            val parsed = Uri.parse(uri)
            resolver.openFileDescriptor(parsed, "r")?.detachFd()
        }.getOrNull()
}
