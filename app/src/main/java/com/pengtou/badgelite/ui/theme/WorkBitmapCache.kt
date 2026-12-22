package com.pengtou.badgelite.ui.theme

import android.graphics.Bitmap
import android.util.LruCache

/**
 * In-memory LRU cache for decoded local work PNGs shown in circle thumbnails.
 * Keys are immutable `art_<timestamp>.png` filenames. Evicted bitmaps are not
 * recycled because a composition may still be drawing them; the GC reclaims them.
 */
internal object WorkBitmapCache {
    private const val MIN_CACHE_BYTES = 4L * 1024L * 1024L
    private const val MAX_CACHE_BYTES = 32L * 1024L * 1024L

    private val cache = object : LruCache<String, Bitmap>(cacheSizeBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    fun get(filename: String): Bitmap? = cache.get(filename)

    fun put(filename: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) cache.put(filename, bitmap)
    }

    fun clear() {
        cache.evictAll()
    }

    private fun cacheSizeBytes(): Int =
        (Runtime.getRuntime().maxMemory() / 8L)
            .coerceIn(MIN_CACHE_BYTES, MAX_CACHE_BYTES)
            .toInt()
}
