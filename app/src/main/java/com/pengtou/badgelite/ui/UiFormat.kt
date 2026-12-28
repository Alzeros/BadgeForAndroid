package com.pengtou.badgelite.ui

import com.pengtou.badgelite.protocol.JpegValidator
import java.util.Locale

internal fun transferInfoText(bytes: Int): String {
    if (bytes <= 0) return "准备图片中…"
    val kind = if (bytes == JpegValidator.FRAME_BYTES) "原图" else "JPEG"
    return "$kind · ${"%.1f".format(Locale.ROOT, bytes / 1024.0)} KB"
}

internal fun intervalLabel(sec: Int): String = when {
    sec == 0 -> "关闭"
    sec % 60 == 0 -> "${sec / 60} 分钟"
    else -> "$sec 秒"
}

internal fun formatStorageSize(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${"%.1f".format(Locale.ROOT, kb)} KB"
    val mb = kb / 1024.0
    return "${"%.2f".format(Locale.ROOT, mb)} MB"
}

internal fun formatGallerySyncSummary(
    total: Int,
    cached: Int,
    fetched: Int,
    failed: Int,
    lastError: String = ""
): String {
    if (total <= 0) return "设备图库暂无图片"
    val shown = (cached + fetched).coerceIn(0, total)
    if (failed <= 0) {
        return "已同步 $shown/$total 张（复用 $cached · 新读取 $fetched）"
    }
    val reason = lastError.trim().replace('\n', ' ').take(40)
    val suffix = if (reason.isNotEmpty()) "（$reason）" else ""
    return "已同步 $shown/$total 张，$failed 张未同步$suffix"
}
