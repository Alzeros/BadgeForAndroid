package com.pengtou.badgelite.data.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.pengtou.badgelite.R
import com.pengtou.badgelite.data.storage.LocalWorksLogic
import com.pengtou.badgelite.protocol.JpegValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min

data class CropBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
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

    suspend fun renderCroppedBadgePng(
        source: Bitmap,
        zoom: Float,
        ratio: Float,
        shiftX: Float,
        shiftY: Float,
        whiteEdge: Boolean
    ): ByteArray = withContext(Dispatchers.Default) {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap is invalid or recycled"
        }
        val edgeInt = JpegValidator.EDGE
        val edge = edgeInt.toFloat()
        val fallbackRatio = source.width.toFloat() / source.height.toFloat()
        val effectiveRatio = if (ratio.isFinite() && ratio > 0f) ratio else fallbackRatio
        val bounds = computeCropBounds(edge, zoom, effectiveRatio, shiftX, shiftY)

        val output = Bitmap.createBitmap(edgeInt, edgeInt, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            val clipPath = Path().apply {
                addCircle(edge / 2f, edge / 2f, edge / 2f, Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(clipPath)
            val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(
                source,
                null,
                RectF(bounds.left, bounds.top, bounds.right, bounds.bottom),
                bitmapPaint
            )
            if (whiteEdge) {
                val strokeWidth = edge * WHITE_RING_RATIO
                val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = Color.WHITE
                    this.strokeWidth = strokeWidth
                }
                canvas.drawCircle(edge / 2f, edge / 2f, (edge - strokeWidth) / 2f, ringPaint)
            }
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
        private const val MAX_DECODE_SIDE = 2048
        private const val DEFAULT_JPEG_LIMIT_BYTES = 256 * 1024
        private val JPEG_QUALITIES = intArrayOf(85, 78, 68, 55, 42, 30)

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
