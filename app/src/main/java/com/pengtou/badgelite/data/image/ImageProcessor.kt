package com.pengtou.badgelite.data.image

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.pengtou.badgelite.R
import com.pengtou.badgelite.data.storage.LocalWorksLogic
import com.pengtou.badgelite.protocol.JpegValidator
import com.pengtou.badgelite.protocol.WofiGifCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class BadgeFrameStyle(val label: String) {
    NONE("无边框"),
    WHITE("经典白边"),
    SILVER("金属银环"),
    ROSE("樱粉霓虹"),
    GOLD("香槟金环")
}

data class CropBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class StagedGifDraft(
    val file: File,
    val sizeBytes: Long
)

data class PreparedWofiG1(
    val jpegBytes: ByteArray,
    val coverBitmap: Bitmap,
    val gifBytes: ByteArray
)

/**
 * 466x466 image processing, baseline JPEG encoding, EXIF-aware URI decoding,
 * and offscreen circular badge cropping mirroring HarmonyOS Index.ets / JpegFrame.ets.
 */
class ImageProcessor(context: Context) {
    private val appContext = context.applicationContext

    suspend fun prepareFrame(id: Int, photos: List<String>): ByteArray = withContext(Dispatchers.IO) {
        var stage = "读取图片"
        var src: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val decodeOpts = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            if (id in THEME_DRAWABLES.indices) {
                stage = "解码图片"
                src = BitmapFactory.decodeResource(appContext.resources, THEME_DRAWABLES[id], decodeOpts)
                    ?: throw IllegalStateException("missing theme bitmap")
            } else if (id >= THEME_DRAWABLES.size) {
                val filename = photos.getOrNull(id - THEME_DRAWABLES.size)
                if (!LocalWorksLogic.isValidWorkFilename(filename)) {
                    throw IllegalArgumentException("invalid work filename")
                }
                val file = File(appContext.filesDir, filename!!)
                if (!file.isFile) {
                    throw IllegalStateException("missing work file")
                }
                stage = "解码图片"
                src = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                    ?: throw IllegalStateException("missing work bitmap")
            } else {
                throw IllegalArgumentException("invalid work id")
            }

            stage = "转换图片"
            currentCoroutineContext().ensureActive()
            val sw = src.width
            val sh = src.height
            if (sw <= 0 || sh <= 0) throw IllegalStateException("empty bitmap")

            val edge = JpegValidator.EDGE
            val side = min(sw, sh)
            val left = (sw - side) / 2
            val top = (sh - side) / 2
            val srcRect = Rect(left, top, left + side, top + side)
            val dstRect = Rect(0, 0, edge, edge)

            scaled = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(scaled)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(src, srcRect, dstRect, paint)

            val pixels = IntArray(edge * edge)
            scaled.getPixels(pixels, 0, edge, 0, 0, edge, edge)
            JpegValidator.argbPixelsToRgb565Le(pixels)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("${stage}失败，请检查作品是否完整", e)
        } finally {
            scaled?.takeIf { !it.isRecycled }?.recycle()
            src?.takeIf { !it.isRecycled }?.recycle()
        }
    }

    fun rgb565LeToBitmap(rgb565Le: ByteArray, size: Int = JpegValidator.EDGE): Bitmap {
        val expectedBytes = size.toLong() * size.toLong() * 2L
        require(size > 0 && rgb565Le.size.toLong() == expectedBytes) {
            "Expected $expectedBytes RGB565 bytes for ${size}x$size, got ${rgb565Le.size}"
        }
        val pixels = JpegValidator.rgb565LeToArgbPixels(rgb565Le)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
            return bitmap
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw t
        }
    }

    suspend fun encodeBaselineJpeg(
        rgb565Le: ByteArray,
        limitBytes: Int = DEFAULT_JPEG_LIMIT_BYTES
    ): ByteArray? = withContext(Dispatchers.Default) {
        if (rgb565Le.size != JpegValidator.FRAME_BYTES || limitBytes <= 0) {
            return@withContext null
        }
        currentCoroutineContext().ensureActive()
        val bitmap = rgb565LeToBitmap(rgb565Le, JpegValidator.EDGE)
        try {
            for (quality in JPEG_QUALITIES) {
                currentCoroutineContext().ensureActive()
                val baos = ByteArrayOutputStream()
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)) {
                    val bytes = baos.toByteArray()
                    if (bytes.size <= limitBytes && JpegValidator.isBaselineSof0(bytes)) {
                        return@withContext bytes
                    }
                }
            }
            null
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    suspend fun decodeThemeBitmap(index: Int): Bitmap = withContext(Dispatchers.IO) {
        require(index in THEME_DRAWABLES.indices) { "Invalid theme index: $index" }
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeResource(appContext.resources, THEME_DRAWABLES[index], opts)
            ?: throw IllegalStateException("主题图片解码失败")
        try {
            currentCoroutineContext().ensureActive()
            bitmap
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw t
        }
    }

    suspend fun decodeUriWithExif(uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(appContext.contentResolver, uri)
            val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSampleSize(
                    computeSampleSize(info.size.width, info.size.height, MAX_DECODE_SIDE)
                )
            }
            return@withContext try {
                currentCoroutineContext().ensureActive()
                decoded
            } catch (t: Throwable) {
                if (!decoded.isRecycled) decoded.recycle()
                throw t
            }
        }

        val orientation = try {
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = appContext.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("无法读取所选图片")
        boundsStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("图片尺寸无效")
        }

        currentCoroutineContext().ensureActive()

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_DECODE_SIDE)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: throw IllegalStateException("图片解码失败")

        try {
            currentCoroutineContext().ensureActive()
            val matrix = exifMatrix(orientation) ?: return@withContext decoded
            val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (transformed !== decoded) {
                decoded.recycle()
            }
            try {
                currentCoroutineContext().ensureActive()
                transformed
            } catch (t: Throwable) {
                if (!transformed.isRecycled) transformed.recycle()
                throw t
            }
        } catch (t: Throwable) {
            if (!decoded.isRecycled) decoded.recycle()
            throw t
        }
    }

    suspend fun transformBitmap(
        source: Bitmap,
        rotateDegrees: Float = 0f,
        flipHorizontal: Boolean = false
    ): Bitmap = withContext(Dispatchers.Default) {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap is invalid or recycled"
        }
        val matrix = Matrix()
        if (flipHorizontal) {
            matrix.postScale(-1f, 1f, source.width / 2f, source.height / 2f)
        }
        if (rotateDegrees != 0f) {
            matrix.postRotate(rotateDegrees)
        }
        Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    suspend fun renderCroppedBadgePng(
        source: Bitmap,
        zoom: Float,
        ratio: Float,
        shiftX: Float,
        shiftY: Float,
        frameStyle: BadgeFrameStyle = BadgeFrameStyle.NONE,
        rotationDegrees: Float = 0f
    ): ByteArray = withContext(Dispatchers.Default) {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap is invalid or recycled"
        }
        val edgeInt = JpegValidator.EDGE
        val edge = edgeInt.toFloat()
        val fallbackRatio = source.width.toFloat() / source.height.toFloat()
        val effectiveRatio = if (ratio.isFinite() && ratio > 0f) ratio else fallbackRatio
        val safeRotation = if (rotationDegrees.isFinite()) rotationDegrees else 0f
        val safeShiftX = if (shiftX.isFinite()) shiftX else 0f
        val safeShiftY = if (shiftY.isFinite()) shiftY else 0f
        val bounds = computeCropBounds(edge, zoom, effectiveRatio, 0f, 0f)

        val output = Bitmap.createBitmap(edgeInt, edgeInt, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            val clipPath = Path().apply {
                addCircle(edge / 2f, edge / 2f, edge / 2f, Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.save()
            // 与 Compose graphicsLayer 严格一致：先缩放居中、再绕中心旋转、最后按屏幕坐标平移。
            canvas.translate(safeShiftX * edge, safeShiftY * edge)
            if (safeRotation != 0f) {
                canvas.rotate(safeRotation, edge / 2f, edge / 2f)
            }
            val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(
                source,
                null,
                RectF(bounds.left, bounds.top, bounds.right, bounds.bottom),
                bitmapPaint
            )
            canvas.restore()
            drawFrameOverlay(canvas, edge, frameStyle)
            canvas.restore()

            val baos = ByteArrayOutputStream()
            if (!output.compress(Bitmap.CompressFormat.PNG, 100, baos)) {
                throw IllegalStateException("编码图片失败")
            }
            baos.toByteArray()
        } finally {
            if (!output.isRecycled) output.recycle()
        }
    }

    private fun drawFrameOverlay(canvas: Canvas, edge: Float, style: BadgeFrameStyle) {
        if (style == BadgeFrameStyle.NONE) return
        val strokeWidth = edge * WHITE_RING_RATIO
        val radius = (edge - strokeWidth) / 2f
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
        }
        when (style) {
            BadgeFrameStyle.NONE -> return
            BadgeFrameStyle.WHITE -> {
                ringPaint.color = Color.WHITE
            }
            BadgeFrameStyle.SILVER -> {
                ringPaint.shader = LinearGradient(
                    0f, 0f, edge, edge,
                    intArrayOf(
                        Color.parseColor("#FFFFFF"),
                        Color.parseColor("#B6BECB"),
                        Color.parseColor("#EFF3F8"),
                        Color.parseColor("#8D96A6")
                    ),
                    floatArrayOf(0f, 0.38f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            BadgeFrameStyle.ROSE -> {
                ringPaint.shader = LinearGradient(
                    0f, 0f, edge, edge,
                    intArrayOf(
                        Color.parseColor("#FFA6BD"),
                        Color.parseColor("#E6486E"),
                        Color.parseColor("#FF7FA2"),
                        Color.parseColor("#C2254E")
                    ),
                    floatArrayOf(0f, 0.36f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            BadgeFrameStyle.GOLD -> {
                ringPaint.shader = LinearGradient(
                    0f, 0f, edge, edge,
                    intArrayOf(
                        Color.parseColor("#FFF4CC"),
                        Color.parseColor("#C89B42"),
                        Color.parseColor("#FCE49E"),
                        Color.parseColor("#A97B29")
                    ),
                    floatArrayOf(0f, 0.38f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        canvas.drawCircle(edge / 2f, edge / 2f, radius, ringPaint)
    }

    /** 将主题图或自建作品导出为 466×466 圆形 PNG，便于保存相册或分享。 */
    suspend fun renderWorkExportPng(id: Int, photos: List<String>): ByteArray = withContext(Dispatchers.IO) {
        if (id >= THEME_DRAWABLES.size) {
            val filename = photos.getOrNull(id - THEME_DRAWABLES.size)
            if (!LocalWorksLogic.isValidWorkFilename(filename)) {
                throw IllegalArgumentException("无效的作品文件")
            }
            val file = File(appContext.filesDir, filename!!)
            if (!file.isFile) throw IllegalStateException("作品文件不存在")
            return@withContext file.readBytes()
        }
        require(id in THEME_DRAWABLES.indices) { "无效的作品编号" }
        val src = decodeThemeBitmap(id)
        try {
            renderCroppedBadgePng(
                source = src,
                zoom = 1f,
                ratio = src.width.toFloat() / src.height.toFloat(),
                shiftX = 0f,
                shiftY = 0f,
                frameStyle = BadgeFrameStyle.NONE
            )
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }

    /** 若所选 URI 是 GIF 动图，则流式暂存到 cacheDir/crop_draft 并校验首帧；非 GIF 返回 null。 */
    suspend fun stageGifDraftFromUri(uri: Uri): StagedGifDraft? = withContext(Dispatchers.IO) {
        val stream = appContext.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("无法读取所选图片")
        var outFile: File? = null
        var completed = false
        try {
            stream.use { input ->
                val header = ByteArray(6)
                var headRead = 0
                while (headRead < header.size) {
                    val n = input.read(header, headRead, header.size - headRead)
                    if (n <= 0) break
                    headRead += n
                }
                if (!isGifHeader(header, headRead)) return@withContext null

                val draftDir = File(appContext.cacheDir, "crop_draft").apply { mkdirs() }
                val target = File(
                    draftDir,
                    "draft_${System.currentTimeMillis()}_${draftSeq.incrementAndGet()}.gif"
                )
                outFile = target
                var totalBytes = 0L
                val buffer = ByteArray(16 * 1024)
                target.outputStream().use { out ->
                    out.write(header, 0, headRead)
                    totalBytes += headRead.toLong()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        totalBytes += read.toLong()
                        if (totalBytes > MAX_LOCAL_GIF_BYTES.toLong()) {
                            throw IllegalArgumentException("GIF 文件超过 10 MB 上限，请选择更小的动图")
                        }
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }

                currentCoroutineContext().ensureActive()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(target.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    throw IllegalStateException("GIF 无法解析，请重新选图")
                }
                val checkOpts = BitmapFactory.Options().apply {
                    inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, 256)
                }
                val probe = BitmapFactory.decodeFile(target.absolutePath, checkOpts)
                    ?: throw IllegalStateException("GIF 无法解析，请重新选图")
                if (!probe.isRecycled) probe.recycle()

                draftDir.listFiles()?.forEach { old ->
                    if (old.isFile && old.absolutePath != target.absolutePath) {
                        runCatching { old.delete() }
                    }
                }
                completed = true
                StagedGifDraft(file = target, sizeBytes = totalBytes)
            }
        } finally {
            if (!completed) {
                outFile?.let { runCatching { it.delete() } }
            }
        }
    }

    /** 将本地小 GIF 校验并封装为 WOFI-G1 复合 JPEG（黑底 466×466 封面 + APP15 原始动图，总长 ≤ 65516 B）。 */
    suspend fun prepareWofiG1Jpeg(id: Int, photos: List<String>): PreparedWofiG1 = withContext(Dispatchers.IO) {
        val filename = LocalWorksLogic.workFilenameOf(id, photos)
        if (!LocalWorksLogic.isGifWorkFilename(filename)) {
            throw IllegalArgumentException("仅支持 GIF 动图作品")
        }
        val file = File(appContext.filesDir, filename!!)
        if (!file.isFile) {
            throw IllegalStateException("动图文件不存在")
        }
        val len = file.length()
        if (len > WofiGifCodec.G1_MAX_GIF_BYTES.toLong()) {
            val kb = "%.1f".format(java.util.Locale.ROOT, len / 1024.0)
            throw IllegalArgumentException(
                "动图体积过大（$kb KB），蓝牙小动图需与封面合计 ≤ 64 KB；更大动图请通过吧唧 Web 页面上传，或等待大动图蓝牙通道接入"
            )
        }
        val gifBytes = file.readBytes()
        WofiGifCodec.inspectForBadge(gifBytes, maxBytes = WofiGifCodec.G1_MAX_GIF_BYTES)

        val budget = WofiGifCodec.JPEG_STORE_LIMIT - gifBytes.size - WofiGifCodec.G1_HEADER_OVERHEAD
        if (budget < WofiGifCodec.MIN_COVER_BUDGET) {
            throw IllegalArgumentException("动图与封面合计超过 64 KB 上限，请换更小的 GIF")
        }
        currentCoroutineContext().ensureActive()

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("无法解析 GIF 封面")
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, JpegValidator.EDGE)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val firstFrame = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            ?: throw IllegalStateException("无法解析 GIF 封面")
        val edgeInt = JpegValidator.EDGE
        val cover = Bitmap.createBitmap(edgeInt, edgeInt, Bitmap.Config.ARGB_8888)
        var handedOff = false
        try {
            val canvas = Canvas(cover)
            canvas.drawColor(Color.BLACK)
            val sw = firstFrame.width.toFloat()
            val sh = firstFrame.height.toFloat()
            val scale = edgeInt.toFloat() / max(sw, sh)
            val drawW = sw * scale
            val drawH = sh * scale
            val left = (edgeInt - drawW) / 2f
            val top = (edgeInt - drawH) / 2f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(firstFrame, null, RectF(left, top, left + drawW, top + drawH), paint)

            var coverJpeg: ByteArray? = null
            for (quality in COVER_JPEG_QUALITIES) {
                currentCoroutineContext().ensureActive()
                val baos = ByteArrayOutputStream()
                if (cover.compress(Bitmap.CompressFormat.JPEG, quality, baos)) {
                    val bytes = baos.toByteArray()
                    if (bytes.size <= budget && JpegValidator.isBaselineSof0(bytes)) {
                        coverJpeg = bytes
                        break
                    }
                }
            }
            val validCover = coverJpeg
                ?: throw IllegalArgumentException("动图与封面合计超过 64 KB 上限，请换更小的 GIF")
            val packed = WofiGifCodec.packWofiG1(validCover, gifBytes, zoom = false)
            handedOff = true
            PreparedWofiG1(jpegBytes = packed, coverBitmap = cover, gifBytes = gifBytes)
        } finally {
            if (!firstFrame.isRecycled) firstFrame.recycle()
            if (!handedOff && !cover.isRecycled) cover.recycle()
        }
    }

    /** 清理创作页暂存的 GIF 草稿文件。 */
    suspend fun clearCropGifDrafts() = withContext(Dispatchers.IO) {
        val draftDir = File(appContext.cacheDir, "crop_draft")
        if (!draftDir.isDirectory) return@withContext
        draftDir.listFiles()?.forEach { file ->
            if (file.isFile) runCatching { file.delete() }
        }
    }

    /** 保存 PNG 或 GIF 到系统相册（Pictures/BadgeForAndroid）。 */
    suspend fun saveToSystemGallery(
        pngBytes: ByteArray,
        displayName: String,
        isGif: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val safeName = sanitizeExportFilename(displayName)
        val ext = if (isGif) "gif" else "png"
        val mime = if (isGif) "image/gif" else "image/png"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$safeName.$ext")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/BadgeForAndroid"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext false
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(pngBytes)
                    out.flush()
                } ?: throw IllegalStateException("openOutputStream returned null")
                val done = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
                true
            } catch (ce: CancellationException) {
                runCatching { resolver.delete(uri, null, null) }
                throw ce
            } catch (_: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                false
            }
        } else {
            val dir = appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                ?: return@withContext false
            val targetDir = File(dir, "BadgeForAndroid").apply { mkdirs() }
            val target = File(targetDir, "${safeName}_${System.currentTimeMillis()}.$ext")
            runCatching {
                target.writeBytes(pngBytes)
                true
            }.getOrDefault(false)
        }
    }

    /** 将导出 PNG/GIF 写入 cacheDir/share 供系统分享使用，并清理历史分享缓存。 */
    suspend fun writeSharePng(
        pngBytes: ByteArray,
        displayName: String,
        isGif: Boolean = false
    ): File = withContext(Dispatchers.IO) {
        val shareDir = File(appContext.cacheDir, "share").apply { mkdirs() }
        shareDir.listFiles()?.forEach { old ->
            if (old.isFile) runCatching { old.delete() }
        }
        val safeName = sanitizeExportFilename(displayName)
        val ext = if (isGif) "gif" else "png"
        val outFile = File(shareDir, "$safeName.$ext")
        outFile.writeBytes(pngBytes)
        outFile
    }

    private fun exifMatrix(orientation: Int): Matrix? = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { setScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { setRotate(180f) }
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { setScale(1f, -1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply {
            setRotate(90f)
            postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { setRotate(90f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply {
            setRotate(-90f)
            postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { setRotate(270f) }
        else -> null
    }

    companion object {
        const val WHITE_RING_RATIO = 0.06f
        const val MAX_LOCAL_GIF_BYTES = 10 * 1024 * 1024
        private const val MAX_DECODE_SIDE = 2048
        private const val DEFAULT_JPEG_LIMIT_BYTES = 256 * 1024
        private val JPEG_QUALITIES = intArrayOf(85, 78, 68, 55, 42, 30)
        private val COVER_JPEG_QUALITIES = intArrayOf(85, 78, 68, 55, 42, 30, 22, 16)
        private val draftSeq = AtomicLong(0L)

        fun isGifHeader(bytes: ByteArray, length: Int = bytes.size): Boolean =
            WofiGifCodec.isGifHeader(bytes, length)

        val THEME_DRAWABLES: List<Int> = listOf(
            R.drawable.gojo_00,
            R.drawable.gojo_01,
            R.drawable.gojo_02,
            R.drawable.gojo_03,
            R.drawable.gojo_04,
            R.drawable.gojo_05,
            R.drawable.gojo_06,
            R.drawable.gojo_07,
            R.drawable.gojo_08,
            R.drawable.gojo_09,
            R.drawable.gojo_10,
            R.drawable.gojo_11,
            R.drawable.theme_aurora,
            R.drawable.theme_neon_sunset,
            R.drawable.theme_deep_sea,
            R.drawable.theme_sakura,
            R.drawable.theme_mint_mist,
            R.drawable.theme_nebula,
            R.drawable.theme_amber_dunes,
            R.drawable.theme_citrus_pop,
            R.drawable.theme_frost_crystal,
            R.drawable.theme_ink_red,
            R.drawable.theme_pixel_galaxy,
            R.drawable.theme_neon_ribbon
        )

        fun computeSampleSize(width: Int, height: Int, maxSide: Int = MAX_DECODE_SIDE): Int {
            if (width <= 0 || height <= 0 || maxSide <= 0) return 1
            var sample = 1L
            val side = max(width, height).toLong()
            val limit = maxSide.toLong()
            while ((side + sample - 1L) / sample > limit && sample < Int.MAX_VALUE / 2) {
                sample *= 2L
            }
            return sample.toInt()
        }

        fun sanitizeExportFilename(raw: String): String {
            val cleaned = raw.trim()
                .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f\\s]+"), "_")
                .replace(Regex("_+"), "_")
                .trim('_', '.')
                .take(40)
                .trimEnd('_', '.')
            return cleaned.ifEmpty { "badge_work" }
        }

        /**
         * 计算任意旋转角度下保证图片完全覆盖圆形徽章的屏幕坐标平移上限并裁剪。
         * 做法是把位移旋回图片自身局部轴，按局部余量裁剪后再旋回屏幕坐标。
         */
        fun clampShiftForRotation(
            shiftX: Float,
            shiftY: Float,
            zoom: Float,
            ratio: Float,
            rotationDegrees: Float
        ): Pair<Float, Float> {
            val safeZoom = if (zoom.isFinite() && zoom > 0f) zoom else 1f
            val safeRatio = if (ratio.isFinite() && ratio > 0f) ratio else 1f
            val safeRot = if (rotationDegrees.isFinite()) rotationDegrees else 0f
            val safeX = if (shiftX.isFinite()) shiftX else 0f
            val safeY = if (shiftY.isFinite()) shiftY else 0f
            val maxLocalX = (safeZoom * max(1f, safeRatio) - 1f) / 2f
            val maxLocalY = (safeZoom * max(1f, 1f / safeRatio) - 1f) / 2f
            val rad = Math.toRadians(safeRot.toDouble())
            val c = cos(rad).toFloat()
            val s = sin(rad).toFloat()
            val localX = (safeX * c + safeY * s).coerceIn(-maxLocalX, maxLocalX)
            val localY = (-safeX * s + safeY * c).coerceIn(-maxLocalY, maxLocalY)
            return (localX * c - localY * s) to (localX * s + localY * c)
        }

        fun computeCropBounds(
            edge: Float,
            zoom: Float,
            ratio: Float,
            shiftX: Float,
            shiftY: Float
        ): CropBounds {
            val safeZoom = if (zoom.isFinite() && zoom > 0f) zoom else 1f
            val safeRatio = if (ratio.isFinite() && ratio > 0f) ratio else 1f
            val safeShiftX = if (shiftX.isFinite()) shiftX else 0f
            val safeShiftY = if (shiftY.isFinite()) shiftY else 0f

            val drawW = edge * safeZoom * max(1f, safeRatio)
            val drawH = edge * safeZoom * max(1f, 1f / safeRatio)
            val cx = edge / 2f + safeShiftX * edge
            val cy = edge / 2f + safeShiftY * edge
            return CropBounds(
                left = cx - drawW / 2f,
                top = cy - drawH / 2f,
                right = cx + drawW / 2f,
                bottom = cy + drawH / 2f
            )
        }
    }
}
