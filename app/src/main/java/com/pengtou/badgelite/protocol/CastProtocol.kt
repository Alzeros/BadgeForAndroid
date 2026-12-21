package com.pengtou.badgelite.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CastRequest(
    val sessionId: Long,
    val deviceId: Long
)

object CastProtocol {
    const val UDP_PORT = 45821
    const val TCP_PORT = 45822
    const val MAX_CONNECTIONS = 16
    const val MAX_JPEG_BYTES = 262144
    const val ANNOUNCE_INTERVAL_MS = 500L
    const val ANNOUNCE_BYTES = 22
    const val REQUEST_BYTES = 12
    const val RESPONSE_HEADER_BYTES = 18
    const val CONNECT_TIMEOUT_MS = 15000
    const val SEND_TIMEOUT_MS = 10000
    const val ACK_TIMEOUT_MS = 2000
    const val DRAIN_TIMEOUT_MS = 3000L

    fun buildAnnounce(sessionId: Long, tcpPort: Int, payloadLen: Int, crc: Long): ByteArray {
        val buf = ByteBuffer.allocate(ANNOUNCE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x42); buf.put(0x43); buf.put(0x43); buf.put(0x31) // BCC1
        buf.put(1) // version
        buf.put(1) // type = ANN
        buf.put(1) // format = JPEG
        buf.put(0) // flags
        buf.putInt((sessionId and 0xFFFFFFFFL).toInt())
        buf.putShort((tcpPort and 0xFFFF).toShort())
        buf.putInt(payloadLen)
        buf.putInt((crc and 0xFFFFFFFFL).toInt())
        return buf.array()
    }

    fun parseRequest(bytes: ByteArray): CastRequest? {
        if (bytes.size < REQUEST_BYTES) return null
        if (bytes[0] != 0x42.toByte() || bytes[1] != 0x43.toByte() ||
            bytes[2] != 0x51.toByte() || bytes[3] != 0x31.toByte()
        ) return null
        val bb = ByteBuffer.wrap(bytes, 0, REQUEST_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val sessionId = bb.getInt(4).toLong() and 0xFFFFFFFFL
        val deviceId = bb.getInt(8).toLong() and 0xFFFFFFFFL
        return CastRequest(sessionId = sessionId, deviceId = deviceId)
    }

    fun buildResponseHeader(
        status: Int,
        format: Int = 1,
        width: Int = JpegValidator.EDGE,
        height: Int = JpegValidator.EDGE,
        payloadLen: Int = 0,
        crc: Long = 0L
    ): ByteArray {
        val buf = ByteBuffer.allocate(RESPONSE_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x42); buf.put(0x43); buf.put(0x52); buf.put(0x31) // BCR1
        buf.put((status and 0xFF).toByte())
        buf.put((format and 0xFF).toByte())
        buf.putShort((width and 0xFFFF).toShort())
        buf.putShort((height and 0xFFFF).toShort())
        buf.putInt(payloadLen)
        buf.putInt((crc and 0xFFFFFFFFL).toInt())
        return buf.array()
    }
}
