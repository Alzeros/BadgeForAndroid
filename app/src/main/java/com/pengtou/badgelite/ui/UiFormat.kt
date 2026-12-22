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
