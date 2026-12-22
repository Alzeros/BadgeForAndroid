package com.pengtou.badgelite.data.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pengtou.badgelite.data.image.ImageProcessor
import com.pengtou.badgelite.protocol.AiGenerateOptions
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException

sealed class GenerateResult {
    data class Success(val bitmap: Bitmap) : GenerateResult()
    data class Failure(val message: String) : GenerateResult()
}

sealed class ModelsResult {
    data class Success(val models: List<String>) : ModelsResult()
    data class Failure(val message: String) : ModelsResult()
}

@Serializable
private data class GeneratedImageDto(
    @SerialName("b64_json")
    val b64Json: String? = null,
    val url: String? = null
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

private sealed class DownloadStep {
    class Bytes(val bytes: ByteArray) : DownloadStep()
    class Redirect(val location: String?) : DownloadStep()
}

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
        options: AiGenerateOptions = AiGenerateOptions(),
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
                var snapshot = postGenerate(config, prompt, options)

                // 严格 OpenAI 兼容接口可能拒绝非标准的 watermark / quality 字段而返回 400。
                // 400 不会产生图片，因此降级为默认参数重试一次不会重复计费。
                if (snapshot.code == 400 &&
                    options.hasExtendedFields() &&
                    !MODERATION_BLOCKED_MARKER.containsMatchIn(snapshot.bodyText.orEmpty())
                ) {
                    val firstSnapshot = snapshot
                    snapshot = postGenerate(config, prompt, options.withoutExtendedFields())
                    if (snapshot.code != 200 && snapshot.code == firstSnapshot.code) {
                        snapshot = firstSnapshot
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

                val bodyText = snapshot.bodyText.orEmpty()
                val b64 = parseB64Json(bodyText)
                val imageUrl = if (b64 == null) parseImageUrl(bodyText) else null
                if (b64 == null && imageUrl == null) {
                    return@withContext GenerateResult.Failure(
                        AiProtocol.describeFailure(snapshot.code, bodyText, config.key)
                    )
                }
                // Release the large JSON response text before base64/bitmap decoding.
                snapshot.bodyText = null

                val bitmap = if (b64 != null) {
                    decodeImageFromBase64(b64, bitmapDecoder)
                } else {
                    downloadImageFromUrl(imageUrl!!, bitmapDecoder)
                }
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

    private suspend fun postGenerate(
        config: AiServiceConfig,
        prompt: String,
        options: AiGenerateOptions
    ): ResponseSnapshot {
        val payload = encodeRequestBody(config.model, prompt, options)
        val request = Request.Builder()
            .url(config.url)
            .header("Authorization", "Bearer ${config.key}")
            .post(payload.toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = client.newCall(request)
        return cancelCallOnCancellation(call) {
            executeCancellably(call).use { response ->
                val responseBody = response.body ?: throw IOException("Empty response body")
                ResponseSnapshot(
                    code = response.code,
                    bodyText = readResponseText(responseBody)
                )
            }
        }
    }

    /**
     * 下载服务端返回的图片链接。共享客户端禁用了自动重定向，因此这里手动跟随有限次
     * HTTPS 重定向，并在每一跳重新做公网地址校验，防止被引导到内网地址。
     */
    private suspend fun downloadImageFromUrl(
        imageUrl: String,
        bitmapDecoder: (ByteArray) -> Bitmap?
    ): Bitmap {
        var current = validateImageUrl(imageUrl) ?: throw IOException("图片链接不被允许")
        var hops = 0
        while (true) {
            val request = Request.Builder()
                .url(current)
                .get()
                .build()
            val call = client.newCall(request)
            val step = cancelCallOnCancellation(call) {
                executeCancellably(call).use { response ->
                    if (response.code in 300..399) {
                        DownloadStep.Redirect(response.header("Location"))
                    } else if (!response.isSuccessful) {
                        throw IOException("Image URL download failed: HTTP ${response.code}")
                    } else {
                        val body = response.body ?: throw IOException("Empty image body")
                        val contentLength = body.contentLength()
                        if (contentLength > MAX_RESPONSE_BYTES.toLong()) {
                            throw ResponseTooLargeException(MAX_RESPONSE_BYTES)
                        }
                        DownloadStep.Bytes(readLimited(body.byteStream(), MAX_RESPONSE_BYTES, contentLength))
                    }
                }
            }

            when (step) {
                is DownloadStep.Bytes -> {
                    currentCoroutineContext().ensureActive()
                    return bitmapDecoder(step.bytes)
                        ?: throw IllegalStateException("Bitmap decode returned null")
                }
                is DownloadStep.Redirect -> {
                    val location = step.location?.trim().orEmpty()
                    if (location.isEmpty()) throw IOException("图片链接重定向缺少目标地址")
                    if (++hops > MAX_IMAGE_REDIRECTS) throw IOException("图片链接重定向次数过多")
                    val resolved = current.toHttpUrlOrNull()?.resolve(location)?.toString()
                        ?: throw IOException("图片链接重定向目标无效")
                    current = validateImageUrl(resolved) ?: throw IOException("图片链接不被允许")
                }
            }
        }
    }

    /**
     * 校验图片链接：必须是 HTTPS、无内嵌凭据、主机为公网域名或公网 IP，
     * 并在真正发起请求前解析 DNS，确保不会指向回环 / 内网 / 链路本地地址。
     */
    private fun validateImageUrl(raw: String): String? {
        val parsed = raw.trim().toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps) return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        val host = parsed.host
        if (!AiProtocol.isPublicImageHost(host)) return null
        val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return null
        if (addresses.isEmpty() || addresses.any { !isPublicAddress(it) }) return null
        return parsed.toString()
    }

    private fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress ||
            address.isAnyLocalAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        if (bytes.size == 4) {
            val o0 = bytes[0].toInt() and 0xFF
            val o1 = bytes[1].toInt() and 0xFF
            if (o0 == 0 || o0 >= 240) return false
            if (o0 == 100 && o1 in 64..127) return false
            if (o0 == 192 && o1 == 0) return false
            if (o0 == 198 && (o1 == 18 || o1 == 19)) return false
        }
        return true
    }

    /** 拉取 OpenAI 兼容 `/v1/models` 模型列表，自动优先排序生图模型。 */
    suspend fun fetchModels(modelsUrl: String, key: String): ModelsResult {
        val normalizedUrl = AiProtocol.modelsEndpoint(modelsUrl)
        if (normalizedUrl.isEmpty() || !AiProtocol.isValidKey(key)) {
            return ModelsResult.Failure("请先填写有效的 HTTPS 地址和 API Key")
        }
        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(normalizedUrl)
                    .header("Authorization", "Bearer $key")
                    .header("Accept", "application/json")
                    .get()
                    .build()

                val call = client.newCall(request)
                val snapshot = cancelCallOnCancellation(call) {
                    executeCancellably(call).use { response ->
                        val responseBody = response.body ?: throw IOException("Empty response body")
                        ResponseSnapshot(
                            code = response.code,
                            bodyText = readResponseText(responseBody, MAX_MODELS_RESPONSE_BYTES)
                        )
                    }
                }

                if (snapshot.code != 200) {
                    return@withContext ModelsResult.Failure(
                        AiProtocol.describeFailure(
                            status = snapshot.code,
                            body = snapshot.bodyText.orEmpty(),
                            key = key,
                            action = "获取模型"
                        )
                    )
                }

                currentCoroutineContext().ensureActive()
                val parsed = parseModelIds(snapshot.bodyText.orEmpty())
                if (parsed == null) {
                    return@withContext ModelsResult.Failure("返回格式无法解析，请手动填写模型名称")
                }
                ModelsResult.Success(AiProtocol.sortModelsForImage(parsed))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                ModelsResult.Failure("无法连接服务端获取模型列表，请检查地址与网络")
            }
        }
    }

    private suspend fun readResponseText(
        responseBody: ResponseBody,
        maxBytes: Int = MAX_RESPONSE_BYTES
    ): String {
        val contentLength = responseBody.contentLength()
        if (contentLength > maxBytes.toLong()) {
            throw ResponseTooLargeException(maxBytes)
        }
        val bodyBytes = readLimited(responseBody.byteStream(), maxBytes, contentLength)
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
        const val MAX_MODELS_RESPONSE_BYTES = 2 * 1024 * 1024
        const val MAX_IMAGE_REDIRECTS = 3
        internal const val DEFAULT_IMAGE_SIZE = "1024x1024"
        private const val READ_BUFFER_SIZE = 16 * 1024

        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val responseJson = Json { ignoreUnknownKeys = true }
        private val MODERATION_BLOCKED_MARKER = Regex("\\bmoderation_blocked\\b", RegexOption.IGNORE_CASE)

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

        internal fun encodeRequestBody(
            model: String,
            prompt: String,
            options: AiGenerateOptions = AiGenerateOptions()
        ): String = buildJsonObject {
            put("model", model)
            put("prompt", prompt)
            put("size", options.size.apiValue)
            put("n", 1)
            options.quality.apiValue?.let { put("quality", it) }
            options.watermark.apiValue?.let { put("watermark", it) }
        }.toString()

        internal fun parseB64Json(bodyText: String): String? {
            val response = responseJson.decodeFromString(ImageResponseDto.serializer(), bodyText)
            return response.data?.firstOrNull()?.b64Json?.takeIf { it.isNotEmpty() }
        }

        internal fun parseImageUrl(bodyText: String): String? {
            val response = responseJson.decodeFromString(ImageResponseDto.serializer(), bodyText)
            val url = response.data?.firstOrNull()?.url?.trim().orEmpty()
            if (url.isEmpty() || !url.startsWith("https://")) return null
            if (url.any { it.isWhitespace() }) return null
            val parsed = url.toHttpUrlOrNull() ?: return null
            if (!parsed.isHttps) return null
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
            if (!AiProtocol.isPublicImageHost(parsed.host)) return null
            return parsed.toString()
        }

        internal fun parseModelIds(bodyText: String): List<String>? {
            val root = try {
                responseJson.parseToJsonElement(bodyText)
            } catch (_: Exception) {
                return null
            }
            val array: JsonArray = when (root) {
                is JsonArray -> root
                is JsonObject -> (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray) ?: return null
                else -> return null
            }
            val ids = mutableListOf<String>()
            for (el in array) {
                when (el) {
                    is JsonPrimitive -> if (el.isString && el.content.isNotBlank()) ids.add(el.content)
                    is JsonObject -> {
                        val id = (el["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                            ?: (el["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (!id.isNullOrBlank()) ids.add(id)
                    }
                    else -> Unit
                }
            }
            return ids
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
