package com.pengtou.badgelite.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pengtou.badgelite.data.image.ImageProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * 圆形动图播放组件（零外部依赖）：
 * - API 28+ 使用系统 ImageDecoder + AnimatedImageDrawable；
 * - API 26–27 回退到 Movie + 静态首帧兜底。
 * 视图本身不拦截触摸事件，避免影响首页左右滑动切图或图库卡片点击。
 */
@Composable
fun GifCircleImage(
    file: File,
    maxEdgePx: Int = 466,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(BadgeColors.SecondarySurface)
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            GifCircleImageApi28(file = file, maxEdgePx = maxEdgePx)
        } else {
            GifCircleImageLegacy(file = file, maxEdgePx = maxEdgePx)
        }
    }
}

@Composable
fun GifBadgePill(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xB8000000))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "GIF",
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
    }
}

private val OvalOutlineProvider = object : ViewOutlineProvider() {
    override fun getOutline(view: View, outline: Outline) {
        outline.setOval(0, 0, view.width, view.height)
    }
}

@RequiresApi(Build.VERSION_CODES.P)
@Composable
private fun GifCircleImageApi28(
    file: File,
    maxEdgePx: Int
) {
    val path = file.absolutePath
    val loaded by produceState(
        initialValue = LoadedGifDrawable(path, null),
        key1 = path,
        key2 = maxEdgePx
    ) {
        value = LoadedGifDrawable(path, decodeAnimatedDrawable(file, maxEdgePx))
    }
    val drawable = loaded.takeIf { it.path == path }?.drawable
    DisposableEffect(drawable) {
        onDispose {
            (drawable as? Animatable)?.stop()
        }
    }
    AndroidView(
        factory = { context -> NonInteractiveCircleImageView(context) },
        modifier = Modifier.fillMaxSize(),
        onReset = { view ->
            (view.drawable as? Animatable)?.stop()
            view.setImageDrawable(null)
        },
        onRelease = { view ->
            (view.drawable as? Animatable)?.stop()
            view.setImageDrawable(null)
        },
        update = { view ->
            if (view.drawable !== drawable) {
                (view.drawable as? Animatable)?.stop()
                view.setImageDrawable(drawable)
            }
            (drawable as? Animatable)?.let { anim ->
                if (!anim.isRunning) anim.start()
            }
        }
    )
}

@RequiresApi(Build.VERSION_CODES.P)
private suspend fun decodeAnimatedDrawable(file: File, maxEdgePx: Int): Drawable? =
    withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext null
        try {
            val source = ImageDecoder.createSource(file)
            val decoded = ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                decoder.setTargetSampleSize(
                    ImageProcessor.computeSampleSize(info.size.width, info.size.height, maxEdgePx)
                )
            }
            if (decoded is AnimatedImageDrawable) {
                decoded.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            }
            decoded
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

private data class LoadedGifDrawable(
    val path: String,
    val drawable: Drawable?
)

private class NonInteractiveCircleImageView(context: Context) : ImageView(context) {
    init {
        scaleType = ScaleType.CENTER_CROP
        isClickable = false
        isLongClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        clipToOutline = true
        outlineProvider = OvalOutlineProvider
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false
}

@Suppress("DEPRECATION")
@Composable
private fun GifCircleImageLegacy(
    file: File,
    maxEdgePx: Int
) {
    val path = file.absolutePath
    val loaded by produceState(
        initialValue = LoadedLegacyGif(path, null, null),
        key1 = path,
        key2 = maxEdgePx
    ) {
        value = decodeLegacyGif(file, maxEdgePx)
    }
    val content = loaded.takeIf { it.path == path }
    AndroidView(
        factory = { context -> NonInteractiveMovieGifView(context) },
        modifier = Modifier.fillMaxSize(),
        onReset = { view -> view.clearContent() },
        onRelease = { view -> view.clearContent() },
        update = { view ->
            view.setContent(path, content?.movie, content?.fallbackBitmap)
        }
    )
}

@Suppress("DEPRECATION")
private suspend fun decodeLegacyGif(file: File, maxEdgePx: Int): LoadedLegacyGif =
    withContext(Dispatchers.IO) {
        val path = file.absolutePath
        if (!file.isFile) return@withContext LoadedLegacyGif(path, null, null)
        val movie = try {
            Movie.decodeFile(path)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val fallback = if (movie == null || movie.width() <= 0 || movie.height() <= 0) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = ImageProcessor.computeSampleSize(
                            bounds.outWidth,
                            bounds.outHeight,
                            maxEdgePx
                        )
                    }
                    BitmapFactory.decodeFile(path, opts)
                } else {
                    null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        LoadedLegacyGif(path, movie, fallback)
    }

@Suppress("DEPRECATION")
private data class LoadedLegacyGif(
    val path: String,
    val movie: Movie?,
    val fallbackBitmap: Bitmap?
)

@Suppress("DEPRECATION")
private class NonInteractiveMovieGifView(context: Context) : View(context) {
    private var movie: Movie? = null
    private var fallbackBitmap: Bitmap? = null
    private var startTimeMs: Long = 0L
    private var currentKey: String? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = false
        isLongClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        clipToOutline = true
        outlineProvider = OvalOutlineProvider
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    fun setContent(key: String, nextMovie: Movie?, nextFallback: Bitmap?) {
        if (currentKey == key && movie === nextMovie && fallbackBitmap === nextFallback) return
        currentKey = key
        movie = nextMovie
        fallbackBitmap = nextFallback
        startTimeMs = SystemClock.uptimeMillis()
        invalidate()
    }

    fun clearContent() {
        currentKey = null
        movie = null
        fallbackBitmap = null
        startTimeMs = 0L
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        clearContent()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val m = movie
        if (m != null && m.width() > 0 && m.height() > 0) {
            val duration = m.duration()
            val relTime = if (duration > 0) {
                ((SystemClock.uptimeMillis() - startTimeMs) % duration).toInt()
            } else {
                0
            }
            m.setTime(relTime)
            val mw = m.width().toFloat()
            val mh = m.height().toFloat()
            val scale = max(vw / mw, vh / mh)
            val dx = (vw - mw * scale) / 2f
            val dy = (vh - mh * scale) / 2f
            canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            m.draw(canvas, 0f, 0f)
            canvas.restore()
            if (duration > 0 && isAttachedToWindow) {
                postInvalidateOnAnimation()
            }
            return
        }
        val bmp = fallbackBitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 } ?: return
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val scale = max(vw / bw, vh / bh)
        val dx = (vw - bw * scale) / 2f
        val dy = (vh - bh * scale) / 2f
        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)
        canvas.drawBitmap(bmp, 0f, 0f, paint)
        canvas.restore()
    }
}
