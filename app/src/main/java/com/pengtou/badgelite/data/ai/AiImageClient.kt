package com.pengtou.badgelite.data.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pengtou.badgelite.data.image.ImageProcessor
import com.pengtou.badgelite.protocol.AiProtocol
import com.pengtou.badgelite.protocol.AiServiceConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException

sealed class GenerateResult {
    data class Success(val bitmap: Bitmap) : GenerateResult()
    data class Failure(val message: String) : GenerateResult()
}

@Serializable
internal data class ImageGenerateRequest(
    val model: String,
    val prompt: String,
    val size: String = AiImageClient.DEFAULT_IMAGE_SIZE,
    val n: Int = 1
)

@Serializable
private data class GeneratedImageDto(
    @SerialName("b64_json")
    val b64Json: String? = null
)

@Serializable
private data class ImageResponseDto(
    val data: List<GeneratedImageDto?>? = null
)

internal class ResponseTooLargeException(limitBytes: Int) :
    IOException("Response body exceeded $limitBytes bytes")

private class ResponseSnapshot(
    val code: Int,
    var bodyText: String?
)

/**
 * OpenAI-compatible `POST /v1/images/generations` client returning `b64_json`
 * decoded to [Bitmap], mirroring HarmonyOS Index.ets `generate()`.
 */
class AiImageClient internal constructor(
    private val client: OkHttpClient,
    private val bitmapDecoder: (ByteArray) -> Bitmap?
) {
    constructor() : this(
        client = defaultClient,
        bitmapDecoder = defaultBitmapDecoder
    )

    /**
     * Generates an image from [prompt] using [config].
     *
     * Note: [onReading] may be invoked on [Dispatchers.IO]; callers updating UI state
     * should use thread-safe state updates.
     */
    suspend fun generate(
        config: AiServiceConfig,
        prompt: String,
        onReading: () -> Unit = {}
    ): GenerateResult {
        val normalizedUrl = AiProtocol.endpoint(config.url)
        if (normalizedUrl.isEmpty() ||
            normalizedUrl != config.url ||
            !AiProtocol.isValidKey(config.key)
        ) {
            return GenerateResult.Failure("请重新配置 AI 服务")
        }

        return withContext(Dispatchers.IO) {
            var reading = false
            try {
                val payload = encodeRequestBody(config.model, prompt)
                val request = Request.Builder()
                    .url(config.url)
                    .header("Authorization", "Bearer ${config.key}")
                    .post(payload.toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                val call = client.newCall(request)
                val snapshot = cancelCallOnCancellation(call) {
                    executeCancellably(call).use { response ->
                        val responseBody = response.body ?: throw IOException("Empty response body")
                        ResponseSnapshot(
                            code = response.code,
                            bodyText = readResponseText(responseBody)
                        )
                    }
                }

                if (snapshot.code != 200) {
                    return@withContext GenerateResult.Failure(
                        AiProtocol.describeFailure(snapshot.code, snapshot.bodyText.orEmpty(), config.key)
                    )
                }

                currentCoroutineContext().ensureActive()
                reading = true
                onReading()

                val b64 = snapshot.bodyText?.let { parseB64Json(it) }
                    ?: return@withContext GenerateResult.Failure(
                        AiProtocol.describeFailure(snapshot.code, snapshot.bodyText.orEmpty(), config.key)
                    )
                // Release the large JSON response text before base64/bitmap decoding.
                snapshot.bodyText = null

                val bitmap = decodeImageFromBase64(b64, bitmapDecoder)
                try {
                    currentCoroutineContext().ensureActive()
                    GenerateResult.Success(bitmap)
                } catch (t: Throwable) {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    throw t
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                GenerateResult.Failure(
                    if (reading) {
                        "图片解析失败，请检查服务返回内容"
                    } else {
                        "网络异常或请求超时，请先核对用量再重试"
                    }
                )
            }
        }
    }

    private suspend fun readResponseText(responseBody: ResponseBody): String {
        val contentLength = responseBody.contentLength()
        if (contentLength > MAX_RESPONSE_BYTES.toLong()) {
            throw ResponseTooLargeException(MAX_RESPONSE_BYTES)
        }
        val bodyBytes = readLimited(responseBody.byteStream(), MAX_RESPONSE_BYTES, contentLength)
        return bodyBytes.toString(Charsets.UTF_8)
    }

    private suspend fun <T> cancelCallOnCancellation(
        call: Call,
        block: suspend () -> T
    ): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            suspendCancellableCoroutine<Unit> { cont ->
                cont.invokeOnCancellation {
                    if (!finished.get()) {
                        call.cancel()
                    }
                }
            }
        }
        try {
            block()
        } catch (t: Throwable) {
            call.cancel()
            throw t
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }

    private suspend fun executeCancellably(call: Call): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!cont.isActive) {
                        response.close()
                        return
                    }
                    cont.resume(response) { _, value, _ ->
                        value.close()
                        call.cancel()
                    }
                }
            })
        }

    companion object {
        const val MAX_RESPONSE_BYTES = 24 * 1024 * 1024
        internal const val DEFAULT_IMAGE_SIZE = "1024x1024"
        private const val READ_BUFFER_SIZE = 16 * 1024

        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val requestJson = Json { encodeDefaults = true }
        private val responseJson = Json { ignoreUnknownKeys = true }

        private val defaultClient: OkHttpClient by lazy { buildDefaultClient() }

        private val defaultBitmapDecoder: (ByteArray) -> Bitmap? = { bytes ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                null
            } else {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = ImageProcessor.computeSampleSize(
                        bounds.outWidth,
                        bounds.outHeight
                    )
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.also { decoded ->
                    if (decoded.width <= 0 || decoded.height <= 0) {
                        if (!decoded.isRecycled) decoded.recycle()
                        throw IllegalStateException("Decoded bitmap has invalid dimensions")
                    }
                }
            }
        }

        internal fun buildDefaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(240, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        internal fun encodeRequestBody(model: String, prompt: String): String =
            requestJson.encodeToString(
                ImageGenerateRequest.serializer(),
                ImageGenerateRequest(model = model, prompt = prompt)
            )

        internal fun parseB64Json(bodyText: String): String? {
            val response = responseJson.decodeFromString(ImageResponseDto.serializer(), bodyText)
            return response.data?.firstOrNull()?.b64Json?.takeIf { it.isNotEmpty() }
        }

        internal suspend fun readLimited(
            input: InputStream,
            maxBytes: Int = MAX_RESPONSE_BYTES,
            expectedSize: Long = -1L
        ): ByteArray {
            require(maxBytes >= 0) { "maxBytes must be non-negative" }
            val buffer = ByteArray(READ_BUFFER_SIZE)
            val out = if (expectedSize in 0L..maxBytes.toLong()) {
                ByteArrayOutputStream(expectedSize.toInt())
            } else {
                ByteArrayOutputStream()
            }
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (total > maxBytes.toLong()) {
                    throw ResponseTooLargeException(maxBytes)
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        private suspend fun decodeImageFromBase64(
            b64: String,
            bitmapDecoder: (ByteArray) -> Bitmap?
        ): Bitmap {
            currentCoroutineContext().ensureActive()
            val imageBytes = decodeBase64Image(b64)
            currentCoroutineContext().ensureActive()
            return bitmapDecoder(imageBytes)
                ?: throw IllegalStateException("Bitmap decode returned null")
        }

        private fun decodeBase64Image(b64: String): ByteArray {
            var hasAsciiWhitespace = false
            for (c in b64) {
                if (isAsciiWhitespace(c)) {
                    hasAsciiWhitespace = true
                    break
                }
            }
            if (!hasAsciiWhitespace) {
                return Base64.getDecoder().decode(b64)
            }
            val cleaned = buildString(b64.length) {
                for (c in b64) {
                    if (!isAsciiWhitespace(c)) append(c)
                }
            }
            return Base64.getDecoder().decode(cleaned)
        }

        private fun isAsciiWhitespace(c: Char): Boolean =
            c == '\n' || c == '\r' || c == ' ' || c == '\t'
    }
}
