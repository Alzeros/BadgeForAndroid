package com.pengtou.badgelite.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WofiGifCodecTest {

    private fun buildMinimalGif(
        width: Int = 16,
        height: Int = 16,
        frames: Int = 2,
        includePlainText: Boolean = false,
        disposal: Int = 1
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        out.write(width and 0xFF); out.write((width ushr 8) and 0xFF)
        out.write(height and 0xFF); out.write((height ushr 8) and 0xFF)
        out.write(0x80) // Global Color Table flag, 2 colors
        out.write(0x00) // bg index
        out.write(0x00) // pixel aspect ratio
        // Global palette: black, white
        out.write(byteArrayOf(0, 0, 0, 255.toByte(), 255.toByte(), 255.toByte()))
        if (includePlainText) {
            out.write(0x21); out.write(0x01)
            out.write(12); out.write(ByteArray(12))
            out.write(0)
        }
        repeat(frames) {
            // GCE
            out.write(0x21); out.write(0xF9); out.write(4)
            out.write((disposal shl 2) and 0x1C)
            out.write(10); out.write(0) // 100 ms
            out.write(0); out.write(0)
            // Image descriptor (1x1 at 0,0)
            out.write(0x2C)
            out.write(0); out.write(0); out.write(0); out.write(0)
            out.write(1); out.write(0); out.write(1); out.write(0)
            out.write(0)
            // LZW min code size + non-empty sub-block + terminator
            out.write(2)
            out.write(2); out.write(0x4C); out.write(0x01)
            out.write(0)
        }
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun buildMinimalBaselineJpeg(width: Int = 466, height: Int = 466): ByteArray {
        val out = ByteArrayOutputStream()
        // SOI
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        // SOF0 (length 17)
        out.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08))
        out.write((height ushr 8) and 0xFF); out.write(height and 0xFF)
        out.write((width ushr 8) and 0xFF); out.write(width and 0xFF)
        out.write(byteArrayOf(0x03, 1, 0x11, 0, 2, 0x11, 0, 3, 0x11, 0))
        // Dummy SOS + payload + EOI
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 1, 1, 0, 0, 0x3F, 0))
        out.write(ByteArray(16))
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    @Test
    fun inspectForBadgeValidatesFirmwareConstraints() {
        val ok = buildMinimalGif(width = 308, height = 308, frames = 3)
        val info = WofiGifCodec.inspectForBadge(ok)
        assertEquals(308, info.width)
        assertEquals(308, info.height)
        assertEquals(3, info.frames)
        assertEquals(ok.size, info.bytes)

        val tooWide = buildMinimalGif(width = 467, height = 100, frames = 1)
        assertThrows(IllegalArgumentException::class.java) {
            WofiGifCodec.inspectForBadge(tooWide)
        }

        val tooManyFrames = buildMinimalGif(width = 16, height = 16, frames = 61)
        assertThrows(IllegalArgumentException::class.java) {
            WofiGifCodec.inspectForBadge(tooManyFrames)
        }

        val plainText = buildMinimalGif(width = 16, height = 16, frames = 1, includePlainText = true)
        assertThrows(IllegalArgumentException::class.java) {
            WofiGifCodec.inspectForBadge(plainText)
        }

        val badDisposal = buildMinimalGif(width = 16, height = 16, frames = 1, disposal = 4)
        assertThrows(IllegalArgumentException::class.java) {
            WofiGifCodec.inspectForBadge(badDisposal)
        }

        assertThrows(IllegalArgumentException::class.java) {
            WofiGifCodec.inspectForBadge(ok, maxBytes = ok.size - 1)
        }
    }

    @Test
    fun packAndExtractWofiG1RoundTripsLosslesslyAndKeepsBaselineSof0() {
        val gif = buildMinimalGif(width = 120, height = 120, frames = 2)
        val cover = buildMinimalBaselineJpeg()
        assertTrue(JpegValidator.isBaselineSof0(cover))

        val packedNoZoom = WofiGifCodec.packWofiG1(cover, gif, zoom = false)
        assertTrue(JpegValidator.isBaselineSof0(packedNoZoom))
        val extractedNoZoom = WofiGifCodec.extractWofiG1(packedNoZoom)
        assertNotNull(extractedNoZoom)
        assertFalse(extractedNoZoom!!.zoom)
        assertArrayEquals(gif, extractedNoZoom.gifBytes)

        val packedZoom = WofiGifCodec.packWofiG1(cover, gif, zoom = true)
        val extractedZoom = WofiGifCodec.extractWofiG1(packedZoom)
        assertNotNull(extractedZoom)
        assertTrue(extractedZoom!!.zoom)
        assertArrayEquals(gif, extractedZoom.gifBytes)

        assertNull(WofiGifCodec.extractWofiG1(cover))
        assertNull(WofiGifCodec.parseWofiG2Ref(packedNoZoom))
    }

    @Test
    fun parseWofiG2RefParsesBigEndianLengthAndCrc() {
        val cover = buildMinimalBaselineJpeg()
        val gifSize = 301330 // 0x00049912
        val crc = 0xDEADBEEFL
        val refHeader = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xEF.toByte(), 0x00, 0x12,
            0x57, 0x4F, 0x46, 0x49, 0x2D, 0x47, 0x32,
            0x01, // zoom = true
            ((gifSize ushr 24) and 0xFF).toByte(),
            ((gifSize ushr 16) and 0xFF).toByte(),
            ((gifSize ushr 8) and 0xFF).toByte(),
            (gifSize and 0xFF).toByte(),
            ((crc ushr 24) and 0xFF).toByte(),
            ((crc ushr 16) and 0xFF).toByte(),
            ((crc ushr 8) and 0xFF).toByte(),
            (crc and 0xFF).toByte()
        )
        val tagged = refHeader + cover.copyOfRange(2, cover.size)
        val parsed = WofiGifCodec.parseWofiG2Ref(tagged)
        assertNotNull(parsed)
        assertEquals(gifSize, parsed!!.gifSizeBytes)
        assertEquals("deadbeef", parsed.gifCrcHex)
        assertTrue(parsed.zoom)
        assertNull(WofiGifCodec.extractWofiG1(tagged))

        // Invalid zoom flag
        val badZoom = tagged.copyOf().apply { this[13] = 2 }
        assertNull(WofiGifCodec.parseWofiG2Ref(badZoom))

        // Exceeds 320 KiB limit
        val tooBig = tagged.copyOf().apply {
            val oversized = WofiGifCodec.GIF_G2_LIMIT + 1
            this[14] = ((oversized ushr 24) and 0xFF).toByte()
            this[15] = ((oversized ushr 16) and 0xFF).toByte()
            this[16] = ((oversized ushr 8) and 0xFF).toByte()
            this[17] = (oversized and 0xFF).toByte()
        }
        assertNull(WofiGifCodec.parseWofiG2Ref(tooBig))
    }
}
