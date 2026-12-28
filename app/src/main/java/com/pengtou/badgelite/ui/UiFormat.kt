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

internal fun isHdPreviewWidth(width: Int): Boolean = width >= JpegValidator.EDGE

internal fun homeModeLabel(
    connected: Boolean,
    hasBoundLastImage: Boolean,
    homeHdProgress: Int
): String = when {
    connected && homeHdProgress >= 0 -> "正在同步高清 ${homeHdProgress.coerceIn(0, 100)}%"
    connected -> "正在展示"
    hasBoundLastImage -> "上次同步"
    else -> "手机预览 · 左右滑动切图"
}

internal fun formatUploadSpeedResult(bytes: Int, elapsedMs: Long): String {
    val kb = bytes / 1024.0
    val sec = elapsedMs.coerceAtLeast(1L) / 1000.0
    val speed = kb / sec
    return "发图实测 ${"%.1f".format(Locale.ROOT, kb)} KB · ${"%.1f".format(Locale.ROOT, sec)} 秒 · ${"%.1f".format(Locale.ROOT, speed)} KB/s（不写入槽位）"
}

internal fun formatReadSpeedResult(
    slot: Int,
    bytes: Int,
    elapsedMs: Long,
    packets: Int,
    maxPayloadBytes: Int,
    modeLabel: String = ""
): String {
    val kb = bytes / 1024.0
    val sec = elapsedMs.coerceAtLeast(1L) / 1000.0
    val speed = kb / sec
    val modeSuffix = if (modeLabel.isNotEmpty()) " · $modeLabel" else ""
    return "回读实测 ${"%.1f".format(Locale.ROOT, kb)} KB · ${"%.1f".format(Locale.ROOT, sec)} 秒 · ${"%.1f".format(Locale.ROOT, speed)} KB/s（槽位 $slot · $packets 包 · $maxPayloadBytes B/包$modeSuffix）"
}
