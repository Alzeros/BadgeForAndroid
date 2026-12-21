package com.pengtou.badgelite.protocol

import java.util.zip.CRC32

object JpegValidator {
    const val EDGE = 466
    const val FRAME_BYTES = EDGE * EDGE * 2

    fun jpegCrc32UInt(data: ByteArray): Long {
        val crc = CRC32()
        crc.update(data)
        return crc.value and 0xFFFFFFFFL
    }

    fun jpegCrc32(data: ByteArray): String =
        jpegCrc32UInt(data).toString(16).padStart(8, '0')

    fun isBaselineSof0(data: ByteArray): Boolean {
        if (data.size < 32) return false
        if ((data[0].toInt() and 0xFF) != 0xFF || (data[1].toInt() and 0xFF) != 0xD8) return false
        if ((data[data.size - 2].toInt() and 0xFF) != 0xFF || (data[data.size - 1].toInt() and 0xFF) != 0xD9) return false
        var offset = 2
        while (offset + 4 < data.size && (data[offset].toInt() and 0xFF) == 0xFF) {
            while (offset < data.size && (data[offset].toInt() and 0xFF) == 0xFF) offset++
            if (offset + 3 > data.size) return false
            val marker = data[offset++].toInt() and 0xFF
            val size = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
            if (size < 2 || offset + size > data.size - 2 || marker == 0xDA) return false
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                if (marker != 0xC0 || size != 17) return false
                val precision = data[offset + 2].toInt() and 0xFF
                val height = ((data[offset + 3].toInt() and 0xFF) shl 8) or (data[offset + 4].toInt() and 0xFF)
                val width = ((data[offset + 5].toInt() and 0xFF) shl 8) or (data[offset + 6].toInt() and 0xFF)
                val components = data[offset + 7].toInt() and 0xFF
                return precision == 8 && components == 3 && height == EDGE && width == EDGE
            }
            offset += size
        }
        return false
    }

    fun argbPixelsToRgb565Le(pixels: IntArray): ByteArray {
        val out = ByteArray(pixels.size * 2)
        var j = 0
        for (px in pixels) {
            val a = (px ushr 24) and 0xFF
            val v = if (a == 0) {
                0
            } else {
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                ((r ushr 3) shl 11) or ((g ushr 2) shl 5) or (b ushr 3)
            }
            out[j++] = (v and 0xFF).toByte()
            out[j++] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun rgb565LeToArgbPixels(raw: ByteArray): IntArray {
        val count = raw.size / 2
        val pixels = IntArray(count)
        var i = 0
        for (idx in 0 until count) {
            val color = (raw[i].toInt() and 0xFF) or ((raw[i + 1].toInt() and 0xFF) shl 8)
            i += 2
            val r5 = (color ushr 11) and 0x1F
            val g6 = (color ushr 5) and 0x3F
            val b5 = color and 0x1F
            val r = (r5 shl 3) or (r5 ushr 2)
            val g = (g6 shl 2) or (g6 ushr 4)
            val b = (b5 shl 3) or (b5 ushr 2)
            pixels[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return pixels
    }
}
