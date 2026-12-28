package com.pengtou.badgelite.ui

import com.pengtou.badgelite.protocol.JpegValidator
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class UiFormatTest {
    @Test
    fun transferInfoTextZeroOrNegativeIsPreparing() {
        assertEquals("准备图片中…", transferInfoText(0))
        assertEquals("准备图片中…", transferInfoText(-1))
    }

    @Test
    fun transferInfoTextFullFrameIsOriginal() {
        assertEquals("原图 · 424.1 KB", transferInfoText(JpegValidator.FRAME_BYTES))
        assertEquals("原图 · 424.1 KB", transferInfoText(434312))
    }

    @Test
    fun transferInfoTextOtherSizeIsJpeg() {
        assertEquals("JPEG · 64.0 KB", transferInfoText(65516))
        assertEquals("JPEG · 1.0 KB", transferInfoText(1024))
    }

    @Test
    fun transferInfoTextUsesRootLocaleDecimalPoint() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("JPEG · 64.0 KB", transferInfoText(65516))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun intervalLabelBoundaries() {
        assertEquals("关闭", intervalLabel(0))
        assertEquals("5 秒", intervalLabel(5))
        assertEquals("1 分钟", intervalLabel(60))
        assertEquals("2 分钟", intervalLabel(120))
        assertEquals("5 分钟", intervalLabel(300))
        assertEquals("59 秒", intervalLabel(59))
        assertEquals("6 秒", intervalLabel(6))
    }

    @Test
    fun formatStorageSizeBoundaries() {
        assertEquals("0 KB", formatStorageSize(0))
        assertEquals("0 KB", formatStorageSize(-100))
        assertEquals("512 B", formatStorageSize(512))
        assertEquals("1.0 KB", formatStorageSize(1024))
        assertEquals("15.5 KB", formatStorageSize(15 * 1024 + 512))
        assertEquals("1.00 MB", formatStorageSize(1024L * 1024L))
        assertEquals("2.50 MB", formatStorageSize(2L * 1024L * 1024L + 512L * 1024L))
    }

    @Test
    fun gallerySyncSummarySeparatesCachedFetchedAndFailed() {
        assertEquals("设备图库暂无图片", formatGallerySyncSummary(0, 0, 0, 0))
        assertEquals("已同步 5/5 张（复用 3 · 新读取 2）", formatGallerySyncSummary(5, 3, 2, 0))
        assertEquals(
            "已同步 4/5 张，1 张未同步（吧唧拒绝操作：mini）",
            formatGallerySyncSummary(5, 3, 1, 1, "吧唧拒绝操作：mini")
        )
        assertEquals("已同步 2/4 张，2 张未同步", formatGallerySyncSummary(4, 1, 1, 2, ""))
    }

    @Test
    fun gallerySyncSummaryClampsCountsAndSanitizesError() {
        assertEquals("已同步 2/2 张（复用 2 · 新读取 1）", formatGallerySyncSummary(2, 2, 1, 0))
        val longMsg = "第一行\n第二行" + "x".repeat(80)
        val s = formatGallerySyncSummary(3, 0, 1, 2, longMsg)
        assertEquals(false, s.contains('\n'))
        assertEquals(true, s.startsWith("已同步 1/3 张，2 张未同步（第一行 第二行"))
    }
}
