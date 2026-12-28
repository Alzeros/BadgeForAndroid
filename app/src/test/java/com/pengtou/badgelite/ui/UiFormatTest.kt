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

    @Test
    fun hdPreviewWidthMatchesBadgeEdge() {
        assertEquals(false, isHdPreviewWidth(0))
        assertEquals(false, isHdPreviewWidth(48))
        assertEquals(false, isHdPreviewWidth(465))
        assertEquals(true, isHdPreviewWidth(466))
        assertEquals(true, isHdPreviewWidth(512))
    }

    @Test
    fun homeModeLabelCoversProgressAndConnectionStates() {
        assertEquals("手机预览 · 左右滑动切图", homeModeLabel(false, false, -1))
        assertEquals("上次同步", homeModeLabel(false, true, 50))
        assertEquals("正在展示", homeModeLabel(true, true, -1))
        assertEquals("正在同步高清 0%", homeModeLabel(true, false, 0))
        assertEquals("正在同步高清 42%", homeModeLabel(true, false, 42))
        assertEquals("正在同步高清 100%", homeModeLabel(true, false, 150))
    }

    @Test
    fun speedResultFormatsUploadAndReadWithRootLocaleAndZeroGuard() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals(
                "发图实测 32.0 KB · 2.0 秒 · 16.0 KB/s（不写入槽位）",
                formatUploadSpeedResult(32 * 1024, 2000L)
            )
            assertEquals(
                "回读实测 32.0 KB · 4.0 秒 · 8.0 KB/s（槽位 2 · 310 包 · 106 B/包）",
                formatReadSpeedResult(2, 32 * 1024, 4000L, 310, 106)
            )
            assertEquals(
                "回读实测 55.4 KB · 2.0 秒 · 27.7 KB/s（槽位 13 · 239 包 · 238 B/包 · 流式）",
                formatReadSpeedResult(13, (55.4 * 1024).toInt(), 2000L, 239, 238, "流式")
            )
            assertEquals(
                "回读实测 55.4 KB · 10.0 秒 · 5.5 KB/s（槽位 13 · 239 包 · 238 B/包 · 直读）",
                formatReadSpeedResult(13, (55.4 * 1024).toInt(), 10000L, 239, 238, "直读")
            )
            // 0ms 不出现 Infinity/NaN，且下限为 1ms
            assertEquals(false, formatUploadSpeedResult(1024, 0L).contains("Infinity"))
            assertEquals(false, formatReadSpeedResult(1, 1024, 0L, 10, 106).contains("Infinity"))
            assertEquals(false, formatReadSpeedResult(1, 1024, -5L, 10, 106).contains("NaN"))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
