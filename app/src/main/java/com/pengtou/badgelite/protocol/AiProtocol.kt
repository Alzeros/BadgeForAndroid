package com.pengtou.badgelite.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class AiServiceConfig(
    val url: String,
    val model: String,
    val key: String
) {
    override fun toString(): String = "AiServiceConfig(url=$url, model=$model, key=***)"
}

enum class AiImageSize(val apiValue: String, val label: String, val shortLabel: String) {
    S1024("1024x1024", "1024 × 1024（标准）", "1024×1024"),
    S512("512x512", "512 × 512（省流）", "512×512"),
    S1536("1536x1536", "1536 × 1536（高清）", "1536×1536"),
    S2048("2048x2048", "2048 × 2048（超清）", "2048×2048"),
    PORTRAIT("1024x1536", "1024 × 1536（竖版）", "竖版 2:3"),
    LANDSCAPE("1536x1024", "1536 × 1024（横版）", "横版 3:2")
}

enum class AiImageShape(val label: String, val promptHint: String) {
    CIRCLE("圆形徽章", "方形构图，主体居中，适合圆形徽章，重要内容避开四角"),
    SQUARE("方形全幅", "方形构图，画面饱满均衡，细节清晰"),
    PORTRAIT("人像居中", "居中特写构图，主体突出，背景简洁干净"),
    STICKER("徽章贴纸", "主体完整居中，四周适度留白，适合裁成圆形贴纸")
}

enum class AiWatermarkMode(val label: String, val apiValue: Boolean?) {
    DEFAULT("默认", null),
    OFF("去水印", false),
    ON("允许", true)
}

enum class AiImageQuality(val label: String, val apiValue: String?) {
    AUTO("默认", null),
    STANDARD("标准", "standard"),
    HD("高清", "hd")
}

data class AiGenerateOptions(
    val size: AiImageSize = AiImageSize.S1024,
    val shape: AiImageShape = AiImageShape.CIRCLE,
    val watermark: AiWatermarkMode = AiWatermarkMode.DEFAULT,
    val quality: AiImageQuality = AiImageQuality.AUTO
) {
    /** 是否携带了并非所有 OpenAI 兼容接口都接受的扩展字段（水印 / 画质）。 */
    fun hasExtendedFields(): Boolean =
        watermark != AiWatermarkMode.DEFAULT || quality != AiImageQuality.AUTO

    /** 去掉扩展字段后的降级版本，用于严格接口 400 时自动重试。 */
    fun withoutExtendedFields(): AiGenerateOptions =
        copy(watermark = AiWatermarkMode.DEFAULT, quality = AiImageQuality.AUTO)
}

object AiProtocol {
    const val DEFAULT_URL = "https://www.xsf1.cc/v1/images/generations"
    const val DEFAULT_MODEL = "gpt-image-2.5-sunburst"

    val STYLES = listOf("动漫", "像素", "写实", "国风", "Q版")
    val STYLE_CUES = listOf(
        "动漫插画，清晰线稿，赛璐璐上色",
        "像素艺术，方块轮廓，有限色板",
        "写实摄影，自然光影，真实材质",
        "东方国风，水墨晕染，工笔细节",
        "Q版插画，圆润大头比例，明快配色"
    )

    private val HTTPS_PATTERN = Regex("^https://[A-Za-z0-9.-]+(:[0-9]{1,5})?(/[A-Za-z0-9._~-]+)*$")
    private val KEY_PATTERN = Regex("^[!-~]{8,1024}$")
    private val BEARER_OR_SK = Regex("Bearer\\s+\\S+|sk-[\\w-]+", RegexOption.IGNORE_CASE)
    private val MODERATION_BLOCKED = Regex("\\bmoderation_blocked\\b", RegexOption.IGNORE_CASE)
    private val REQUEST_ID_IN_TEXT = Regex("request[ _-]?id\\s*[:：=]?\\s*([a-z0-9_-]{8,96})\\b", RegexOption.IGNORE_CASE)
    private val VALID_REQUEST_ID = Regex("^(?:req_[a-z0-9_-]{8,90}|[a-f0-9-]{16,64})$", RegexOption.IGNORE_CASE)
    private val LONG_TOKEN = Regex("[a-z0-9_-]{32,}", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("\\s+")
    private val HOST_ONLY_HTTPS = Regex("^https://[A-Za-z0-9.-]+(:[0-9]{1,5})?$")
    private val IPV4_LITERAL = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    private val PRIVATE_HOST_SUFFIXES = listOf(
        ".localhost", ".local", ".internal", ".lan", ".intranet", ".corp", ".private", ".home.arpa"
    )
    private val IMAGE_MODEL_HINTS = listOf(
        "image", "dall-e", "dalle", "flux", "sdxl", "sd3", "sd-", "stable-diffusion",
        "midjourney", "kolors", "cogview", "ideogram", "imagen", "recraft", "seedream",
        "wanx", "sensenova", "nano-banana", "playground", "kandinsky", "jimeng",
        "t2i", "text-to-image", "paint", "draw"
    )

    /**
     * 校验并规范化 HTTPS 地址：端口需在 1..65535，主机与路径不得含空段或 `.`/`..`。
     * 校验失败返回 null，避免把无法访问的地址写进安全存储或发起请求。
     */
    private fun normalizeHttps(input: String): String? {
        val url = input.trim().trimEnd('/')
        if (!HTTPS_PATTERN.matches(url)) return null
        val rest = url.removePrefix("https://")
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        val path = if (slash >= 0) rest.substring(slash) else ""

        val colon = authority.lastIndexOf(':')
        if (colon >= 0) {
            val portText = authority.substring(colon + 1)
            val port = portText.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            if (portText.length > 1 && portText.startsWith('0')) return null
        }
        val host = if (colon >= 0) authority.substring(0, colon) else authority
        if (host.isEmpty() || host.startsWith('.') || host.endsWith('.') || host.contains("..")) return null
        if (path.split('/').any { it == "." || it == ".." }) return null
        return url
    }

    fun endpoint(input: String): String {
        val url = normalizeHttps(input) ?: return ""
        return when {
            url.endsWith("/images/generations") -> url
            url.endsWith("/models") -> url.removeSuffix("/models") + "/images/generations"
            url.endsWith("/v1") -> "$url/images/generations"
            url.endsWith("/images") -> "$url/generations"
            HOST_ONLY_HTTPS.matches(url) -> "$url/v1/images/generations"
            else -> url
        }
    }

    fun modelsEndpoint(input: String): String {
        val url = normalizeHttps(input) ?: return ""
        return when {
            url.endsWith("/models") -> url
            url.endsWith("/images/generations") -> url.removeSuffix("/images/generations") + "/models"
            url.endsWith("/images") -> url.removeSuffix("/images") + "/models"
            url.endsWith("/v1") -> "$url/models"
            HOST_ONLY_HTTPS.matches(url) -> "$url/v1/models"
            else -> "$url/models"
        }
    }

    /**
     * 静态校验服务端返回的图片链接主机：必须是公网可路由的域名或公网 IPv4，
     * 拒绝回环 / 内网 / 链路本地 / 保留地址、裸 IPv6 字面量与内网后缀，防止客户端 SSRF。
     */
    fun isPublicImageHost(host: String): Boolean {
        val h = host.trim().lowercase()
        if (h.isEmpty() || h.length > 253) return false
        if (h.startsWith('[') || h.contains(':')) return false

        val ipv4 = IPV4_LITERAL.matchEntire(h)
        if (ipv4 != null) {
            val octets = (1..4).map { ipv4.groupValues[it].toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return isPublicIpv4(octets)
        }

        if (h.startsWith('.') || h.endsWith('.') || h.contains("..")) return false
        if (!h.contains('.')) return false
        if (h == "localhost") return false
        if (PRIVATE_HOST_SUFFIXES.any { h.endsWith(it) }) return false
        return true
    }

    private fun isPublicIpv4(octets: List<Int>): Boolean {
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 0 -> false // 0.0.0.0/8
            a == 10 -> false // 10.0.0.0/8
            a == 127 -> false // 回环
            a == 100 && b in 64..127 -> false // CGNAT 100.64.0.0/10
            a == 169 && b == 254 -> false // 链路本地
            a == 172 && b in 16..31 -> false // 172.16.0.0/12
            a == 192 && b == 0 -> false // 192.0.0.0/24
            a == 192 && b == 168 -> false // 192.168.0.0/16
            a == 198 && (b == 18 || b == 19) -> false // 基准测试网段
            a >= 224 -> false // 组播与保留
            else -> true
        }
    }

    fun isLikelyImageModel(modelId: String): Boolean {
        val lower = modelId.lowercase()
        return IMAGE_MODEL_HINTS.any { lower.contains(it) }
    }

    fun sortModelsForImage(models: Collection<String>): List<String> =
        models.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.any(Char::isWhitespace) }
            .distinct()
            .sortedWith(
                compareByDescending<String> { isLikelyImageModel(it) }
                    .thenBy { it.lowercase() }
            )
            .toList()

    fun isValidKey(key: String): Boolean = KEY_PATTERN.matches(key)

    fun buildPrompt(
        idea: String,
        styleIndex: Int,
        shape: AiImageShape = AiImageShape.CIRCLE,
        watermark: AiWatermarkMode = AiWatermarkMode.DEFAULT
    ): String {
        val stylePart = if (styleIndex in STYLE_CUES.indices) "。风格：${STYLE_CUES[styleIndex]}" else ""
        val watermarkPart = if (watermark == AiWatermarkMode.OFF) "，无文字、无签名、无水印" else ""
        return "${idea.trim()}$stylePart。${shape.promptHint}$watermarkPart。"
    }

    private fun JsonObject.nonEmptyString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

    fun describeFailure(status: Int, body: String, key: String, action: String = "生成"): String {
        var reason = ""
        var requestId = ""
        try {
            val root = Json.parseToJsonElement(body) as? JsonObject
            if (root != null) {
                requestId = root.nonEmptyString("request_id").orEmpty()
                val errorEl = root["error"]
                when {
                    errorEl is JsonPrimitive && errorEl.isString -> {
                        reason = errorEl.content
                    }
                    errorEl is JsonObject -> {
                        requestId = errorEl.nonEmptyString("request_id") ?: requestId
                        reason = listOfNotNull(
                            errorEl.nonEmptyString("param"),
                            errorEl.nonEmptyString("code"),
                            errorEl.nonEmptyString("message") ?: errorEl.nonEmptyString("type")
                        ).joinToString(" · ")
                    }
                }
                if (reason.isEmpty()) {
                    reason = root.nonEmptyString("message")
                        ?: root.nonEmptyString("detail")
                        ?: ""
                }
            }
        } catch (_: Exception) {
            if (!body.trim().startsWith("<")) reason = body.take(2048)
        }

        val withKeyMasked = if (key.isNotEmpty()) reason.replace(key, "[已隐藏]") else reason
        val masked = BEARER_OR_SK.replace(withKeyMasked, "[已隐藏]")
        if (MODERATION_BLOCKED.containsMatchIn(masked)) {
            val match = REQUEST_ID_IN_TEXT.find(masked)
            val id = requestId.ifEmpty { match?.groupValues?.getOrNull(1).orEmpty() }
            val valid = VALID_REQUEST_ID.matches(id) && (key.isEmpty() || !id.contains(key))
            return "本次生成未通过服务端安全审核。请更换创作内容。如认为是误判，可联系服务商。" +
                if (valid) "\n请求编号：$id" else ""
        }
        val safe = WHITESPACE.replace(LONG_TOKEN.replace(masked, "[已隐藏]"), " ").trim().take(220)
        val fallback = when (status) {
            400 -> "请求被拒绝，服务未说明原因。请核对模型和接口地址。"
            401, 403 -> "请检查密钥和模型权限"
            404 -> "服务端未找到对应接口，请核对地址"
            429 -> "请求过多或额度不足"
            else -> "服务暂时不可用"
        }
        return "${action}失败（$status）\n${safe.ifEmpty { fallback }}"
    }
}
