package com.pengtou.badgelite.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class UpdateRelease(
    val version: String,
    val tagName: String,
    val notes: String,
    val apkUrl: String?,
    val apkName: String?,
    val pageUrl: String
)

@Serializable
private data class ReleaseAssetDto(
    val name: String? = null,
    @SerialName("browser_download_url")
    val downloadUrl: String? = null
)

@Serializable
private data class ReleaseDto(
    @SerialName("tag_name")
    val tagName: String? = null,
    val body: String? = null,
    @SerialName("html_url")
    val htmlUrl: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<ReleaseAssetDto>? = null
)

/** 解析 GitHub Releases API 返回的最新版本信息，并比较版本号。 */
object UpdateProtocol {
    const val LATEST_RELEASE_API =
        "https://api.github.com/repos/Alzeros/BadgeForAndroid/releases/latest"
    private const val MAX_NOTES_LENGTH = 4000

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** 去掉前缀 v 并校验为纯数字版本（1~4 段）；不合法时返回 null。 */
    fun normalizeVersion(raw: String): String? {
        val trimmed = raw.trim().removePrefix("v").removePrefix("V")
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split('.')
        if (parts.size !in 1..4) return null
        if (parts.any { part -> part.isEmpty() || part.length > 6 || part.any { !it.isDigit() } }) {
            return null
        }
        return parts.joinToString(".") { it.toInt().toString() }
    }

    /** candidate 是否比 current 新；任意一方格式不合法时返回 false。 */
    fun isNewerVersion(candidate: String, current: String): Boolean {
        val a = parseParts(candidate) ?: return false
        val b = parseParts(current) ?: return false
        val length = maxOf(a.size, b.size)
        for (i in 0 until length) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun parseParts(raw: String): List<Int>? =
        normalizeVersion(raw)?.split('.')?.mapNotNull { it.toIntOrNull() }

    /**
     * 解析 `/releases/latest` 响应 JSON。
     * 草稿、预发布、缺少合法 tag 或 JSON 非法时返回 null。
     */
    fun parseLatestRelease(raw: String): UpdateRelease? {
        val dto = try {
            json.decodeFromString<ReleaseDto>(raw)
        } catch (_: Exception) {
            return null
        }
        if (dto.draft || dto.prerelease) return null
        val tag = dto.tagName?.trim().orEmpty()
        val version = normalizeVersion(tag) ?: return null
        val apk = dto.assets.orEmpty()
            .mapNotNull { asset ->
                val name = asset.name?.trim().orEmpty()
                val url = asset.downloadUrl?.trim().orEmpty()
                if (!name.endsWith(".apk", ignoreCase = true) || !url.startsWith("https://")) {
                    null
                } else {
                    name to url
                }
            }
            .let { list ->
                list.firstOrNull { it.first.startsWith("BadgeForAndroid-", ignoreCase = true) }
                    ?: list.firstOrNull()
            }
        return UpdateRelease(
            version = version,
            tagName = tag,
            notes = dto.body.orEmpty().trim().take(MAX_NOTES_LENGTH),
            apkUrl = apk?.second,
            apkName = apk?.first,
            pageUrl = dto.htmlUrl?.trim()?.takeIf { it.startsWith("https://") }.orEmpty()
        )
    }
}
