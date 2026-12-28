package com.pengtou.badgelite.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CastProtocolTest {
    @Test
    fun announcePacketEncodes22BytesLittleEndian() {
        val pkt = CastProtocol.buildAnnounce(
            sessionId = 0x12345678L,
            tcpPort = 45822,
            payloadLen = 40960,
            crc = 0xCAFEBABEL
        )
        assertEquals(22, pkt.size)
        assertEquals("BCC1", String(pkt, 0, 4))
        assertEquals(1, pkt[4].toInt())
        assertEquals(1, pkt[5].toInt())
        assertEquals(1, pkt[6].toInt())
        assertEquals(0, pkt[7].toInt())
        val bb = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x12345678L, bb.getInt(8).toLong() and 0xFFFFFFFFL)
        assertEquals(45822, bb.getShort(12).toInt() and 0xFFFF)
        assertEquals(40960, bb.getInt(14))
        assertEquals(0xCAFEBABEL, bb.getInt(18).toLong() and 0xFFFFFFFFL)
    }

    @Test
    fun announceRevealFlagUsesFlags2Only() {
        val immediate = CastProtocol.buildAnnounce(12345L, 45822, 1024, 0x11223344L, reveal = false)
        val reveal = CastProtocol.buildAnnounce(12345L, 45822, 1024, 0x11223344L, reveal = true)
        assertEquals(CastProtocol.FLAG_IMMEDIATE.toByte(), immediate[7])
        assertEquals(CastProtocol.FLAG_REVEAL.toByte(), reveal[7])
        assertEquals(CastProtocol.FLAG_REVEAL, 2)
        // 除 flags 外其余字段保持一致
        for (i in 0 until 22) {
            if (i != 7) assertEquals(immediate[i], reveal[i])
        }
    }

    @Test
    fun parseRequestValidatesMagicAndDecodesUnsignedIds() {
        val buf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("BCQ1".toByteArray())
        buf.putInt(0x89ABCDEF.toInt())
        buf.putInt(0x00001024)
        val req = CastProtocol.parseRequest(buf.array())
        assertNotNull(req)
        assertEquals(0x89ABCDEFL, req!!.sessionId)
        assertEquals(0x00001024L, req.deviceId)

        // deviceId 为 0 也有效
        val zeroDevice = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .put("BCQ1".toByteArray()).putInt(7).putInt(0).array()
        assertEquals(0L, CastProtocol.parseRequest(zeroDevice)!!.deviceId)

        assertNull(CastProtocol.parseRequest("XXXX12345678".toByteArray()))
        assertNull(CastProtocol.parseRequest("BCQ1".toByteArray()))
        assertNull(CastProtocol.parseRequest(ByteArray(13)))
    }

    @Test
    fun responseHeaderEncodes18BytesLittleEndianAndZeroesNonOkPayloadFields() {
        val hdr = CastProtocol.buildResponseHeader(status = 0, format = 1, width = 466, height = 466, payloadLen = 12345, crc = 0xDEADBEEFL)
        assertEquals(18, hdr.size)
        assertEquals("BCR1", String(hdr, 0, 4))
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, bb.get(4).toInt())
        assertEquals(1, bb.get(5).toInt())
        assertEquals(466, bb.getShort(6).toInt() and 0xFFFF)
        assertEquals(466, bb.getShort(8).toInt() and 0xFFFF)
        assertEquals(12345, bb.getInt(10))
        assertEquals(0xDEADBEEFL, bb.getInt(14).toLong() and 0xFFFFFFFFL)

        for (status in listOf(CastProtocol.STATUS_ENDED, CastProtocol.STATUS_BUSY, 3, 4)) {
            val nonOk = CastProtocol.buildResponseHeader(status = status, payloadLen = 9999, crc = 123L)
            assertEquals(status, nonOk[4].toInt() and 0xFF)
            for (i in 5 until 18) assertEquals(0, nonOk[i].toInt())
        }
    }

    @Test
    fun verificationCodeMatchesFirmwareSessionModuloSixDigits() {
        assertEquals("000000", CastProtocol.verificationCode(0L))
        assertEquals("000042", CastProtocol.verificationCode(42L))
        assertEquals("456789", CastProtocol.verificationCode(123456789L))
        assertEquals("000001", CastProtocol.verificationCode(1_000_001L))
        assertEquals("967295", CastProtocol.verificationCode(0xFFFFFFFFL))
        assertEquals(6, CastProtocol.verificationCode(0xFEDCBA98L).length)
    }
}
