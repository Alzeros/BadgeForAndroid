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

    fun endpoint(input: String): String {
        var url = input.trim().trimEnd('/')
        if (!HTTPS_PATTERN.matches(url)) return ""
        if (url.endsWith("/v1")) url += "/images/generations"
        if (url.endsWith("/v1/images")) url += "/generations"
        return url
    }

    fun isValidKey(key: String): Boolean = KEY_PATTERN.matches(key)

    fun buildPrompt(idea: String, styleIndex: Int): String {
        val stylePart = if (styleIndex in STYLE_CUES.indices) "。风格：${STYLE_CUES[styleIndex]}" else ""
        return "${idea.trim()}$stylePart。方形构图，主体居中，适合圆形徽章，重要内容避开四角。"
    }

    private fun JsonObject.nonEmptyString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

    fun describeFailure(status: Int, body: String, key: String): String {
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
            429 -> "请求过多或额度不足"
            else -> "服务暂时不可用"
        }
        return "生成失败（$status）\n${safe.ifEmpty { fallback }}"
    }
}
