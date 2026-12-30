package com.pengtou.badgelite.data.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pengtou.badgelite.protocol.PictureMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Disk preview cache for device gallery slots, mirroring HarmonyOS GalleryCache.ets.
 * Cache files are named `badge_preview_v2_<hex(device)>_<slot>_<crc8>.(png|gif|g2)`, kept strictly
 * separate from user-created `art_*.png/.gif` works. Cache I/O errors never fail BLE operations.
 * Legacy `badge_preview_v1_` files are automatically reclaimed during prune and clearAll.
 */
class GalleryCache(private val rootDir: File) {

    private val safeRoot: File? = run {
        val raw = rootDir.path
        if (raw.isBlank() || !rootDir.isAbsolute || rootDir.parentFile == null) {
            null
        } else {
            val segments = raw.split('/', '\\')
            if (segments.any { it == ".." }) null else rootDir
        }
    }

    private fun targetFile(device: String, meta: PictureMeta): File? {
        val root = safeRoot ?: return null
        val prefix = prefixOf(device)
        val suffix = suffixOf(meta)
        if (prefix.isEmpty() || suffix.isEmpty()) return null
        return File(root, prefix + suffix)
    }

    suspend fun load(device: String, meta: PictureMeta): Bitmap? = withContext(Dispatchers.IO) {
        var decoded: Bitmap? = null
        try {
            val target = targetFile(device, meta) ?: return@withContext null
            if (Files.isSymbolicLink(target.toPath()) || !target.isFile) return@withContext null
            val len = target.length()
            if (len !in 1L..MAX_FILE_BYTES.toLong()) return@withContext null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(target.absolutePath, bounds)
            if (bounds.outWidth != bounds.outHeight || bounds.outWidth !in 1..MAX_EDGE) {
                return@withContext null
            }

            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            decoded = BitmapFactory.decodeFile(target.absolutePath, opts) ?: return@withContext null
            currentCoroutineContext().ensureActive()
            if (decoded.width != decoded.height || decoded.width !in 1..MAX_EDGE) {
                decoded.recycle()
                return@withContext null
            }
            decoded
        } catch (e: CancellationException) {
            decoded?.takeIf { !it.isRecycled }?.recycle()
            throw e
        } catch (_: Exception) {
            decoded?.takeIf { !it.isRecycled }?.recycle()
            null
        }
    }

    suspend fun save(device: String, meta: PictureMeta, bitmap: Bitmap): Unit = withContext(Dispatchers.IO) {
        var temp: File? = null
        try {
            val target = targetFile(device, meta) ?: return@withContext
            if (bitmap.isRecycled) return@withContext
            if (bitmap.width != bitmap.height || bitmap.width !in 1..MAX_EDGE) return@withContext
            val parent = target.parentFile ?: return@withContext
            if (!parent.exists() && !parent.mkdirs()) return@withContext
            if (Files.isSymbolicLink(target.toPath())) return@withContext

            val baos = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)) return@withContext
            val bytes = baos.toByteArray()
            if (bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) return@withContext

            val tmpFile = File(
                parent,
                "${target.name}.${System.currentTimeMillis()}_${sequence.incrementAndGet()}.tmp"
            )
            Files.newOutputStream(
                tmpFile.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE
            ).use { out ->
                temp = tmpFile
                out.write(bytes)
                out.flush()
            }
            currentCoroutineContext().ensureActive()
            if (!tmpFile.renameTo(target)) {
                Files.move(tmpFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            temp = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Cache I/O never changes the result of a device operation.
        } finally {
            temp?.let { runCatching { it.delete() } }
        }
    }

    /**
     * Only prune after the caller obtained a complete metadata snapshot.
     * Aborts without deleting anything if any entry in [entries] is invalid.
     */
    fun pruneSync(device: String, entries: List<PictureMeta>) {
        try {
            val root = safeRoot ?: return
            val prefix = prefixOf(device)
            val legacyPrefix = legacyPrefixOf(device)
            if (prefix.isEmpty() || !root.isDirectory) return

            val keep = HashSet<String>(entries.size * 3)
            for (entry in entries) {
                val suffix = suffixOf(entry)
                if (suffix.isEmpty()) return
                keep.add(suffix)
                keep.add(suffixOf(entry, "gif"))
                keep.add(suffixOf(entry, "g2"))
            }

            val files = root.listFiles() ?: return
            for (file in files) {
                if (file.isDirectory) continue
                val name = file.name
                val isLegacy = legacyPrefix.isNotEmpty() && name.startsWith(legacyPrefix)
                val isCurrent = name.startsWith(prefix)
                if (!isCurrent && !isLegacy) continue
                val suffix = name.substring(if (isCurrent) prefix.length else legacyPrefix.length)
                if (!SUFFIX_REGEX.matches(suffix)) continue
                if (isCurrent && suffix in keep) continue
                runCatching { file.delete() }
            }
        } catch (_: Exception) {
            // Missing cache or inaccessible storage is not a BLE error.
        }
    }

    suspend fun prune(device: String, entries: List<PictureMeta>): Unit = withContext(Dispatchers.IO) {
        pruneSync(device, entries)
    }

    /** 统计本机设备预览图缓存的文件数与总字节数（不含用户自建作品）。 */
    fun cacheStatsSync(): Pair<Int, Long> {
        val root = safeRoot ?: return 0 to 0L
        if (!root.isDirectory) return 0 to 0L
        var count = 0
        var bytes = 0L
        val files = root.listFiles() ?: return 0 to 0L
        for (file in files) {
            if (!isPreviewCacheFile(file)) continue
            count++
            bytes += file.length().coerceAtLeast(0L)
        }
        return count to bytes
    }

    /** 清除所有设备预览图缓存文件，不触碰用户作品与加密配置。 */
    suspend fun clearAll(): Int = withContext(Dispatchers.IO) {
        val root = safeRoot ?: return@withContext 0
        if (!root.isDirectory) return@withContext 0
        var removed = 0
        val files = root.listFiles() ?: return@withContext 0
        for (file in files) {
            if (!isPreviewCacheFile(file)) continue
            if (runCatching { file.delete() }.getOrDefault(false)) {
                removed++
            }
        }
        removed
    }

    private fun variantFile(device: String, meta: PictureMeta, ext: String): File? {
        val root = safeRoot ?: return null
        val prefix = prefixOf(device)
        val suffix = suffixOf(meta, ext)
        if (prefix.isEmpty() || suffix.isEmpty()) return null
        return File(root, prefix + suffix)
    }

    /** 保存 WOFI-G1 回读/下发提取的原始 GIF 动图缓存，并清理同槽位旧 .g2 标记。 */
    suspend fun saveGif(device: String, meta: PictureMeta, gifBytes: ByteArray): File? = withContext(Dispatchers.IO) {
        if (gifBytes.isEmpty() || gifBytes.size > MAX_FILE_BYTES) return@withContext null
        var temp: File? = null
        try {
            val target = variantFile(device, meta, "gif") ?: return@withContext null
            val parent = target.parentFile ?: return@withContext null
            if (!parent.exists() && !parent.mkdirs()) return@withContext null
            if (Files.isSymbolicLink(target.toPath())) return@withContext null

            val tmpFile = File(
                parent,
                "${target.name}.${System.currentTimeMillis()}_${sequence.incrementAndGet()}.tmp"
            )
            Files.newOutputStream(
                tmpFile.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE
            ).use { out ->
                temp = tmpFile
                out.write(gifBytes)
                out.flush()
            }
            currentCoroutineContext().ensureActive()
            if (!tmpFile.renameTo(target)) {
                Files.move(tmpFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            temp = null
            variantFile(device, meta, "g2")?.let { marker ->
                if (!Files.isSymbolicLink(marker.toPath()) && marker.isFile) {
                    runCatching { marker.delete() }
                }
            }
            target
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            temp?.let { runCatching { it.delete() } }
        }
    }

    fun loadGifFile(device: String, meta: PictureMeta): File? {
        return try {
            val target = variantFile(device, meta, "gif") ?: return null
            if (Files.isSymbolicLink(target.toPath()) || !target.isFile) return null
            val len = target.length()
            if (len !in 1L..MAX_FILE_BYTES.toLong()) return null
            target
        } catch (_: Exception) {
            null
        }
    }

    /** 标记指定槽位为 WOFI-G2 大动图封面（蓝牙当前仅回读封面），并清理同槽位旧 .gif。 */
    suspend fun saveG2Marker(device: String, meta: PictureMeta): Unit = withContext(Dispatchers.IO) {
        var temp: File? = null
        try {
            val target = variantFile(device, meta, "g2") ?: return@withContext
            val parent = target.parentFile ?: return@withContext
            if (!parent.exists() && !parent.mkdirs()) return@withContext
            if (Files.isSymbolicLink(target.toPath())) return@withContext

            val tmpFile = File(
                parent,
                "${target.name}.${System.currentTimeMillis()}_${sequence.incrementAndGet()}.tmp"
            )
            Files.newOutputStream(
                tmpFile.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE
            ).use { out ->
                temp = tmpFile
                out.write(byteArrayOf(1))
                out.flush()
            }
            currentCoroutineContext().ensureActive()
            if (!tmpFile.renameTo(target)) {
                Files.move(tmpFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            temp = null
            variantFile(device, meta, "gif")?.let { gif ->
                if (!Files.isSymbolicLink(gif.toPath()) && gif.isFile) {
                    runCatching { gif.delete() }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            temp?.let { runCatching { it.delete() } }
        }
    }

    fun hasG2Marker(device: String, meta: PictureMeta): Boolean {
        return try {
            val target = variantFile(device, meta, "g2") ?: return false
            !Files.isSymbolicLink(target.toPath()) && target.isFile && target.length() > 0L
        } catch (_: Exception) {
            false
        }
    }

    /** 清理同一槽位的动图变体（.gif / .g2），用于确认槽位已变为纯静态图时。 */
    suspend fun clearMediaVariants(device: String, meta: PictureMeta): Unit = withContext(Dispatchers.IO) {
        for (ext in listOf("gif", "g2")) {
            try {
                val f = variantFile(device, meta, ext) ?: continue
                if (!Files.isSymbolicLink(f.toPath()) && f.isFile) {
                    runCatching { f.delete() }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun isPreviewCacheFile(file: File): Boolean {
        val name = file.name
        if (!name.startsWith(PREFIX_HEAD) && !name.startsWith(LEGACY_PREFIX_HEAD)) return false
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile) return false
        return name.endsWith(".png") || name.endsWith(".gif") || name.endsWith(".g2") || name.endsWith(".tmp")
    }

    companion object {
        private const val MAX_FILE_BYTES = 1024 * 1024
        private const val MAX_EDGE = 466
        private const val MAX_DEVICE_LEN = 80
        private const val PREFIX_HEAD = "badge_preview_v2_"
        private const val LEGACY_PREFIX_HEAD = "badge_preview_v1_"

        private val CTRL_REGEX = Regex("[\\x00-\\x1f\\x7f]")
        private val CRC_REGEX = Regex("^[0-9a-f]{8}$")
        private val SUFFIX_REGEX = Regex("^([1-9]|1[0-9]|2[0-4])_[0-9a-f]{8}\\.(png|gif|g2)$")
        private val sequence = AtomicLong(0L)

        private fun prefixWithHead(head: String, device: String): String {
            if (device.isEmpty() || device.length > MAX_DEVICE_LEN || CTRL_REGEX.containsMatchIn(device)) {
                return ""
            }
            val bytes = device.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_DEVICE_LEN) return ""
            val sb = StringBuilder(head.length + bytes.size * 2 + 1)
            sb.append(head)
            for (b in bytes) {
                sb.append("%02x".format(Locale.ROOT, b.toInt() and 0xFF))
            }
            sb.append('_')
            return sb.toString()
        }

        fun prefixOf(device: String): String = prefixWithHead(PREFIX_HEAD, device)

        internal fun legacyPrefixOf(device: String): String = prefixWithHead(LEGACY_PREFIX_HEAD, device)

        fun suffixOf(meta: PictureMeta, ext: String = "png"): String {
            if (meta.slot !in 1..24 || !CRC_REGEX.matches(meta.crc)) return ""
            return "${meta.slot}_${meta.crc}.$ext"
        }
    }
}
