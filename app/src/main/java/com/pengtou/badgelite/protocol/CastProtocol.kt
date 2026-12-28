package com.pengtou.badgelite.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

data class CastRequest(
    val sessionId: Long,
    val deviceId: Long
)

object CastProtocol {
    const val UDP_PORT = 45821
    const val TCP_PORT = 45822

    /** 最多同时向 16 台设备发图；第 17 个在途连接收到 Busy，第 18 个直接关闭。 */
    const val MAX_CONNECTIONS = 16
    const val MAX_ACCEPTED_CLIENTS = MAX_CONNECTIONS + 1

    const val MAX_JPEG_BYTES = 262144

    /** 图库单张 JPEG 上限：64 KiB 页减去 20 字节头部。不超过它才能在设备上长按收藏。 */
    const val GALLERY_JPEG_LIMIT_BYTES = 65536 - 20

    const val ANNOUNCE_INTERVAL_MS = 500L
    const val SESSION_DURATION_MS = 30000L
    const val ANNOUNCE_BYTES = 22
    const val REQUEST_BYTES = 12
    const val RESPONSE_HEADER_BYTES = 18

    // 与固件 tongpin.c / tongpin_wire.h 对齐的标志位与状态码
    const val FLAG_IMMEDIATE = 0
    const val FLAG_REVEAL = 2
    const val SIGNAL_READY = 0x10
    const val SIGNAL_SHOW = 0x11

    const val STATUS_OK = 0
    const val STATUS_ENDED = 1
    const val STATUS_BUSY = 2

    // 各阶段超时：请求读取、响应发送、READY 等待、SHOW 后回执、即时模式回执
    const val REQUEST_TIMEOUT_MS = 3000L
    const val SEND_TIMEOUT_MS = 10000L
    const val READY_TIMEOUT_MS = 12000L
    const val DRAW_ACK_TIMEOUT_MS = 5000L
    const val IMMEDIATE_ACK_TIMEOUT_MS = READY_TIMEOUT_MS + DRAW_ACK_TIMEOUT_MS
    const val DRAIN_EXTRA_MS = 500L

    fun buildAnnounce(
        sessionId: Long,
        tcpPort: Int,
        payloadLen: Int,
        crc: Long,
        reveal: Boolean = false
    ): ByteArray {
        val buf = ByteBuffer.allocate(ANNOUNCE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x42); buf.put(0x43); buf.put(0x43); buf.put(0x31) // BCC1
        buf.put(1) // version
        buf.put(1) // type = ANN
        buf.put(1) // format = JPEG
        buf.put(if (reveal) FLAG_REVEAL.toByte() else FLAG_IMMEDIATE.toByte())
        buf.putInt((sessionId and 0xFFFFFFFFL).toInt())
        buf.putShort((tcpPort and 0xFFFF).toShort())
        buf.putInt(payloadLen)
        buf.putInt((crc and 0xFFFFFFFFL).toInt())
        return buf.array()
    }

    fun parseRequest(bytes: ByteArray): CastRequest? {
        if (bytes.size != REQUEST_BYTES) return null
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
        if (status == STATUS_OK) {
            buf.put((format and 0xFF).toByte())
            buf.putShort((width and 0xFFFF).toShort())
            buf.putShort((height and 0xFFFF).toShort())
            buf.putInt(payloadLen)
            buf.putInt((crc and 0xFFFFFFFFL).toInt())
        } else {
            repeat(RESPONSE_HEADER_BYTES - 5) { buf.put(0) }
        }
        return buf.array()
    }

    /** 六位核对码：设备屏幕与 App 显示 sessionId % 1000000（不足六位前补零）。 */
    fun verificationCode(sessionId: Long): String {
        val mod = (sessionId and 0xFFFFFFFFL) % 1_000_000L
        return String.format(Locale.ROOT, "%06d", mod)
    }
}
