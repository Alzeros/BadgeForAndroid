package com.pengtou.badgelite.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegValidatorTest {
    @Test
    fun crc32MatchesStandardIeeeVectorAndPadsLeadingZeros() {
        assertEquals("cbf43926", JpegValidator.jpegCrc32("123456789".toByteArray()))
        assertEquals(0xcbf43926L, JpegValidator.jpegCrc32UInt("123456789".toByteArray()))
        assertEquals("00000000", JpegValidator.jpegCrc32(ByteArray(0)))
        assertEquals(0L, JpegValidator.jpegCrc32UInt(ByteArray(0)))
    }

    @Test
    fun isBaselineSof0AcceptsValid466x466AndRejectsProgressiveOrWrongSize() {
        fun makeMinimalJpeg(sofMarker: Int, width: Int, height: Int, precision: Int = 8, components: Int = 3): ByteArray {
            val out = mutableListOf<Byte>()
            // SOI
            out.add(0xFF.toByte()); out.add(0xD8.toByte())
            // APP0 dummy (length = 10)
            out.add(0xFF.toByte()); out.add(0xE0.toByte()); out.add(0x00); out.add(0x0A)
            repeat(8) { out.add(0x00) }
            // SOF segment (length = 17)
            out.add(0xFF.toByte()); out.add(sofMarker.toByte()); out.add(0x00); out.add(0x11)
            out.add(precision.toByte())
            out.add(((height ushr 8) and 0xFF).toByte()); out.add((height and 0xFF).toByte())
            out.add(((width ushr 8) and 0xFF).toByte()); out.add((width and 0xFF).toByte())
            out.add(components.toByte())
            repeat(9) { out.add(0x01) }
            // SOS + EOI
            out.add(0xFF.toByte()); out.add(0xDA.toByte()); out.add(0x00); out.add(0x02)
            out.add(0xFF.toByte()); out.add(0xD9.toByte())
            return out.toByteArray()
        }

        assertTrue(JpegValidator.isBaselineSof0(makeMinimalJpeg(0xC0, 466, 466)))
        assertFalse(JpegValidator.isBaselineSof0(makeMinimalJpeg(0xC2, 466, 466)))
        assertFalse(JpegValidator.isBaselineSof0(makeMinimalJpeg(0xC0, 464, 466)))
        assertFalse(JpegValidator.isBaselineSof0(makeMinimalJpeg(0xC0, 466, 466, precision = 12)))
        assertFalse(JpegValidator.isBaselineSof0(makeMinimalJpeg(0xC0, 466, 466, components = 1)))
        assertFalse(JpegValidator.isBaselineSof0(ByteArray(10)))
    }

    @Test
    fun isBaselineSof0RejectsShortSofNearEndOfBufferWithoutThrowing() {
        fun makeShortSof32Bytes(sofMarker: Int): ByteArray {
            val out = mutableListOf<Byte>()
            // SOI (2 bytes)
            out.add(0xFF.toByte()); out.add(0xD8.toByte())
            // APP0 (24 bytes: marker 2 + length 22 including length field)
            out.add(0xFF.toByte()); out.add(0xE0.toByte()); out.add(0x00); out.add(0x16)
            repeat(20) { out.add(0x00) }
            // Malformed short SOF segment with size = 2 near end of buffer (4 bytes)
            out.add(0xFF.toByte()); out.add(sofMarker.toByte()); out.add(0x00); out.add(0x02)
            // EOI (2 bytes)
            out.add(0xFF.toByte()); out.add(0xD9.toByte())
            return out.toByteArray()
        }

        val sof0Short = makeShortSof32Bytes(0xC0)
        assertEquals(32, sof0Short.size)
        assertFalse(JpegValidator.isBaselineSof0(sof0Short))

        val sof2Short = makeShortSof32Bytes(0xC2)
        assertEquals(32, sof2Short.size)
        assertFalse(JpegValidator.isBaselineSof0(sof2Short))
    }

    @Test
    fun isBaselineSof0SkipsDhtBeforeSof0AndRejectsSosBeforeSof0AndEoiOverlap() {
        fun buildWithPrefixSegment(prefixMarker: Int): ByteArray {
            val out = mutableListOf<Byte>()
            // SOI
            out.add(0xFF.toByte()); out.add(0xD8.toByte())
            // Prefix segment (length = 6)
            out.add(0xFF.toByte()); out.add(prefixMarker.toByte()); out.add(0x00); out.add(0x06)
            repeat(4) { out.add(0x00) }
            // Valid SOF0 466x466 (length = 17)
            out.add(0xFF.toByte()); out.add(0xC0.toByte()); out.add(0x00); out.add(0x11)
            out.add(8)
            out.add(((466 ushr 8) and 0xFF).toByte()); out.add((466 and 0xFF).toByte())
            out.add(((466 ushr 8) and 0xFF).toByte()); out.add((466 and 0xFF).toByte())
            out.add(3)
            repeat(9) { out.add(0x01) }
            // SOS + EOI
            out.add(0xFF.toByte()); out.add(0xDA.toByte()); out.add(0x00); out.add(0x02)
            out.add(0xFF.toByte()); out.add(0xD9.toByte())
            return out.toByteArray()
        }

        // DHT (0xC4) before SOF0 should be skipped
        assertTrue(JpegValidator.isBaselineSof0(buildWithPrefixSegment(0xC4)))
        // SOS (0xDA) before SOF0 should be rejected
        assertFalse(JpegValidator.isBaselineSof0(buildWithPrefixSegment(0xDA)))

        // SOF0 segment whose length overlaps trailing EOI bytes must be rejected
        val overlappingEoi = mutableListOf<Byte>()
        overlappingEoi.add(0xFF.toByte()); overlappingEoi.add(0xD8.toByte())
        overlappingEoi.add(0xFF.toByte()); overlappingEoi.add(0xE0.toByte()); overlappingEoi.add(0x00); overlappingEoi.add(0x0E)
        repeat(12) { overlappingEoi.add(0x00) }
        // SOF0 claiming size=17, with last 2 bytes actually being EOI (FF D9)
        overlappingEoi.add(0xFF.toByte()); overlappingEoi.add(0xC0.toByte()); overlappingEoi.add(0x00); overlappingEoi.add(0x11)
        overlappingEoi.add(8)
        overlappingEoi.add(((466 ushr 8) and 0xFF).toByte()); overlappingEoi.add((466 and 0xFF).toByte())
        overlappingEoi.add(((466 ushr 8) and 0xFF).toByte()); overlappingEoi.add((466 and 0xFF).toByte())
        overlappingEoi.add(3)
        repeat(7) { overlappingEoi.add(0x01) }
        overlappingEoi.add(0xFF.toByte()); overlappingEoi.add(0xD9.toByte())
        assertEquals(37, overlappingEoi.size)
        assertFalse(JpegValidator.isBaselineSof0(overlappingEoi.toByteArray()))
    }

    @Test
    fun rgb565ConversionHandlesTransparencyAndLittleEndian() {
        val transparent = 0x00FFFFFF
        val pureRed = 0xFFFF0000.toInt()
        val pureGreen = 0xFF00FF00.toInt()
        val pureBlue = 0xFF0000FF.toInt()
        val rgb565 = JpegValidator.argbPixelsToRgb565Le(intArrayOf(transparent, pureRed, pureGreen, pureBlue))
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0xF8.toByte(), 0xE0.toByte(), 0x07, 0x1F, 0x00),
            rgb565
        )
        val back = JpegValidator.rgb565LeToArgbPixels(rgb565)
        assertEquals(0xFF000000.toInt(), back[0])
        assertEquals(pureRed, back[1])
        assertEquals(pureGreen, back[2])
        assertEquals(pureBlue, back[3])
    }
}
