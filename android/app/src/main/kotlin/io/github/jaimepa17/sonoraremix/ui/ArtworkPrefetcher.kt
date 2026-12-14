package io.github.jaimepa17.sonoraremix.ui

import android.content.Context
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import java.util.Collections

/**
 * Warms Coil 3's disk/memory cache for upcoming artwork URLs (hub shelves, queue lookahead)
 * without blocking UI rendering.
 */
class ArtworkPrefetcher(context: Context) {
    private val appContext = context.applicationContext
    private val seen = Collections.synchronizedSet(HashSet<String>())

    fun prefetch(urls: Iterable<String?>, limit: Int = 24) {
        val imageLoader = SingletonImageLoader.get(appContext)
        var count = 0
        for (raw in urls) {
            if (count >= limit) break
            val url = raw?.takeIf { it.startsWith("http") } ?: continue
            if (!seen.add(url)) continue
            val request = ImageRequest.Builder(appContext)
                .data(url)
                .size(320, 320)
                .diskCachePolicy(CachePolicy.ENABLED)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .build()
            imageLoader.enqueue(request)
            count++
        }
    }
}
