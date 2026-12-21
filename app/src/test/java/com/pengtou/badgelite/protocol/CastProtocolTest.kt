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
    fun parseRequestValidatesMagicAndDecodesUnsignedIds() {
        val buf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("BCQ1".toByteArray())
        buf.putInt(0x89ABCDEF.toInt())
        buf.putInt(0x00001024)
        val req = CastProtocol.parseRequest(buf.array())
        assertNotNull(req)
        assertEquals(0x89ABCDEFL, req!!.sessionId)
        assertEquals(0x00001024L, req.deviceId)

        assertNull(CastProtocol.parseRequest("XXXX12345678".toByteArray()))
        assertNull(CastProtocol.parseRequest("BCQ1".toByteArray()))
    }

    @Test
    fun responseHeaderEncodes18BytesLittleEndian() {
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
    }
}
