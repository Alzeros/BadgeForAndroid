package com.pengtou.badgelite.protocol

import java.util.Locale

data class GifInspection(
    val width: Int,
    val height: Int,
    val frames: Int,
    val bytes: Int
)

data class ExtractedWofiG1(
    val gifBytes: ByteArray,
    val zoom: Boolean
)

data class WofiG2Ref(
    val gifSizeBytes: Int,
    val gifCrcHex: String,
    val zoom: Boolean
)

/**
 * WOFI-G1（APP15 内嵌小动图）与 WOFI-G2（APP15 独立大动图引用）纯协议编解码与校验器，
 * 严格镜像固件 muse_gif_decode.c / muse_gif.c / muse_gif_store.c。
 */
object WofiGifCodec {
    const val GIF_EDGE = 466
    const val GIF_MAX_FRAMES = 60
    const val GIF_G2_LIMIT = 320 * 1024
    const val JPEG_STORE_LIMIT = 65536 - 20 // 65516
    const val G1_HEADER_OVERHEAD = 12 // FF EF + len(2) + "WOFI-G1"(7) + zoom(1)
    const val MIN_COVER_BUDGET = 1024
    const val G1_MAX_GIF_BYTES = JPEG_STORE_LIMIT - G1_HEADER_OVERHEAD - MIN_COVER_BUDGET // 64480
    const val G2_REF_BYTES = 22

    private val G1_TAG = byteArrayOf(0x57, 0x4F, 0x46, 0x49, 0x2D, 0x47, 0x31) // "WOFI-G1"
    private val G2_PREFIX = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xEF.toByte(), 0x00, 0x12,
        0x57, 0x4F, 0x46, 0x49, 0x2D, 0x47, 0x32 // "WOFI-G2"
    )

    fun isGifHeader(bytes: ByteArray, length: Int = bytes.size): Boolean =
        length >= 6 &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()

    private fun u8(data: ByteArray, idx: Int): Int = data[idx].toInt() and 0xFF

    private fun le16(data: ByteArray, idx: Int): Int = u8(data, idx) or (u8(data, idx + 1) shl 8)

    private fun be32(data: ByteArray, idx: Int): Long =
        (u8(data, idx).toLong() shl 24) or
            (u8(data, idx + 1).toLong() shl 16) or
            (u8(data, idx + 2).toLong() shl 8) or
            u8(data, idx + 3).toLong()

    private fun skipSubBlocks(data: ByteArray, start: Int): Int {
        var p = start
        while (p < data.size) {
            val len = u8(data, p++)
            if (len == 0) return p
            if (data.size - p < len) return -1
            p += len
        }
        return -1
    }

    /** 校验 GIF 是否满足固件 `badge_gif_parse` 硬限制；不合法抛出清晰中文 IllegalArgumentException。 */
    fun inspectForBadge(data: ByteArray, maxBytes: Int = GIF_G2_LIMIT): GifInspection {
        require(data.size >= 14 && isGifHeader(data)) { "GIF 文件格式无效，仅支持标准 GIF87a / GIF89a" }
        if (data.size > maxBytes) {
            val kb = "%.1f".format(Locale.ROOT, data.size / 1024.0)
            val limitKb = "%.1f".format(Locale.ROOT, maxBytes / 1024.0)
            throw IllegalArgumentException("动图体积过大（$kb KB），当前上限 $limitKb KB")
        }
        val width = le16(data, 6)
        val height = le16(data, 8)
        require(width in 1..GIF_EDGE && height in 1..GIF_EDGE) {
            "动图分辨率需 ≤ ${GIF_EDGE}×${GIF_EDGE}（当前 ${width}×${height}）"
        }
        var p = 13
        val packedGlobal = u8(data, 10)
        val globalColors = if ((packedGlobal and 0x80) != 0) 2 shl (packedGlobal and 7) else 0
        require(data.size - p >= globalColors * 3) { "GIF 全局调色板损坏" }
        p += globalColors * 3

        var frames = 0
        while (p < data.size) {
            val marker = u8(data, p++)
            if (marker == 0x3B) {
                require(frames in 1..GIF_MAX_FRAMES) { "GIF 未包含有效画面" }
                return GifInspection(width = width, height = height, frames = frames, bytes = data.size)
            }
            if (marker == 0x21) {
                require(p < data.size) { "GIF 扩展块不完整" }
                val label = u8(data, p++)
                if (label == 0xF9) {
                    require(data.size - p >= 6 && u8(data, p) == 4 && u8(data, p + 5) == 0) {
                        "GIF 图形控制块格式无效"
                    }
                    val disposal = (u8(data, p + 1) shr 2) and 7
                    require(disposal <= 3) { "GIF 包含吧唧不支持的帧处置方式（disposal=$disposal）" }
                    p += 6
                } else {
                    require(label != 0x01) { "GIF 包含吧唧不支持的纯文本扩展块" }
                    val next = skipSubBlocks(data, p)
                    require(next >= 0) { "GIF 扩展子块损坏" }
                    p = next
                }
                continue
            }
            require(marker == 0x2C && data.size - p >= 9) { "GIF 图像帧结构无效" }
            if (frames >= GIF_MAX_FRAMES) {
                throw IllegalArgumentException("动图帧数超过 $GIF_MAX_FRAMES 帧上限")
            }
            val rx = le16(data, p)
            val ry = le16(data, p + 2)
            val rw = le16(data, p + 4)
            val rh = le16(data, p + 6)
            val packedLocal = u8(data, p + 8)
            p += 9
            require(rw > 0 && rh > 0 && rx + rw <= width && ry + rh <= height) {
                "GIF 图像帧区域超出画布边界"
            }
            var frameColors = globalColors
            if ((packedLocal and 0x80) != 0) {
                frameColors = 2 shl (packedLocal and 7)
                require(data.size - p >= frameColors * 3) { "GIF 局部调色板损坏" }
                p += frameColors * 3
            }
            require(frameColors > 0) { "GIF 缺少调色板" }
            require(p < data.size) { "GIF 图像数据缺失" }
            val minCodeSize = u8(data, p)
            require(minCodeSize in 2..8) { "GIF 编码参数不受吧唧支持（LZW=$minCodeSize）" }
            val dataStart = p
            val next = skipSubBlocks(data, p + 1)
            require(next >= 0 && next - dataStart > 2) { "GIF 图像子块损坏" }
            p = next
            frames++
        }
        throw IllegalArgumentException("GIF 缺少结束标记")
    }

    /** 将原始小 GIF 作为私有 APP15（WOFI-G1）段插入 466×466 Baseline JPEG 的 SOI 之后。 */
    fun packWofiG1(coverJpeg: ByteArray, gifBytes: ByteArray, zoom: Boolean = false): ByteArray {
        require(
            coverJpeg.size >= 4 &&
                u8(coverJpeg, 0) == 0xFF && u8(coverJpeg, 1) == 0xD8 &&
                u8(coverJpeg, coverJpeg.size - 2) == 0xFF && u8(coverJpeg, coverJpeg.size - 1) == 0xD9
        ) { "封面 JPEG 格式无效" }
        inspectForBadge(gifBytes, maxBytes = G1_MAX_GIF_BYTES)
        val segLen = gifBytes.size + 10
        require(segLen in 24..65535) { "动图长度超出 APP15 段限制" }
        val total = coverJpeg.size + G1_HEADER_OVERHEAD + gifBytes.size
        require(total <= JPEG_STORE_LIMIT) { "动图与封面合计超过 $JPEG_STORE_LIMIT 字节上限" }

        val out = ByteArray(total)
        out[0] = 0xFF.toByte()
        out[1] = 0xD8.toByte()
        out[2] = 0xFF.toByte()
        out[3] = 0xEF.toByte()
        out[4] = ((segLen ushr 8) and 0xFF).toByte()
        out[5] = (segLen and 0xFF).toByte()
        System.arraycopy(G1_TAG, 0, out, 6, G1_TAG.size)
        out[13] = if (zoom) 1 else 0
        System.arraycopy(gifBytes, 0, out, 14, gifBytes.size)
        System.arraycopy(coverJpeg, 2, out, 14 + gifBytes.size, coverJpeg.size - 2)
        return out
    }

    /** 从回读的 JPEG 字节中提取 WOFI-G1 内嵌动图；不是 WOFI-G1 时返回 null。 */
    fun extractWofiG1(jpeg: ByteArray): ExtractedWofiG1? {
        if (jpeg.size < 14) return null
        if (u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != 0xD8 || u8(jpeg, 2) != 0xFF || u8(jpeg, 3) != 0xEF) {
            return null
        }
        for (i in G1_TAG.indices) {
            if (jpeg[6 + i] != G1_TAG[i]) return null
        }
        val zoomByte = u8(jpeg, 13)
        if (zoomByte > 1) return null
        val segLen = (u8(jpeg, 4) shl 8) or u8(jpeg, 5)
        if (segLen < 24) return null
        val gifLen = segLen - 10
        if (14 + gifLen >= jpeg.size) return null
        val gif = jpeg.copyOfRange(14, 14 + gifLen)
        if (!isGifHeader(gif)) return null
        return ExtractedWofiG1(gifBytes = gif, zoom = zoomByte == 1)
    }

    /** 解析回读封面 JPEG 中的 WOFI-G2 大动图引用；不是 WOFI-G2 时返回 null。 */
    fun parseWofiG2Ref(jpeg: ByteArray): WofiG2Ref? {
        if (jpeg.size < G2_REF_BYTES) return null
        for (i in G2_PREFIX.indices) {
            if (jpeg[i] != G2_PREFIX[i]) return null
        }
        val zoomByte = u8(jpeg, 13)
        if (zoomByte > 1) return null
        val gifSize = be32(jpeg, 14)
        if (gifSize !in 14L..GIF_G2_LIMIT.toLong()) return null
        val crcHex = be32(jpeg, 18).toString(16).padStart(8, '0')
        return WofiG2Ref(
            gifSizeBytes = gifSize.toInt(),
            gifCrcHex = crcHex,
            zoom = zoomByte == 1
        )
    }
}
