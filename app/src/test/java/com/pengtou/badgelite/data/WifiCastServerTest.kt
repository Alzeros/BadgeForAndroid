package com.pengtou.badgelite.data

import com.pengtou.badgelite.data.cast.CastBindTarget
import com.pengtou.badgelite.data.cast.CastNetworkResolver
import com.pengtou.badgelite.data.cast.WifiCastServer
import com.pengtou.badgelite.protocol.CastProtocol
import com.pengtou.badgelite.protocol.JpegValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList

class WifiCastServerTest {
    private val loopbackResolver = object : CastNetworkResolver {
        override fun resolve(): CastBindTarget {
            val lo = InetAddress.getLoopbackAddress()
            return CastBindTarget(localAddress = lo, broadcastAddress = lo)
        }
    }

    @Test
    fun servesJpegDeduplicatesDeviceIdAndRejectsBadRequests() = runBlocking {
        val counts = CopyOnWriteArrayList<Int>()
        val jpeg = ByteArray(1024) { (it * 7).toByte() }
        val crc = JpegValidator.jpegCrc32UInt(jpeg)
        val server = WifiCastServer(
            onCount = { counts.add(it) },
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            drainTimeoutMs = 300L
        )
        server.start(jpeg, crc)
        try {
            val port = server.activeTcpPort
            val sessionId = server.activeSessionId
            assertTrue(port > 0)
            assertTrue(sessionId != 0L)

            // 1. 合法请求（deviceId = 101）
            fun pull(sid: Long, did: Long, sendAck: Boolean = true): Pair<Int, ByteArray> {
                Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
                    sock.soTimeout = 3000
                    val req = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                        .put("BCQ1".toByteArray())
                        .putInt(sid.toInt())
                        .putInt(did.toInt())
                        .array()
                    sock.getOutputStream().write(req)
                    sock.getOutputStream().flush()
                    val dis = DataInputStream(sock.getInputStream())
                    val hdr = ByteArray(18)
                    dis.readFully(hdr)
                    assertEquals("BCR1", String(hdr, 0, 4))
                    val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                    val status = bb.get(4).toInt() and 0xFF
                    val len = bb.getInt(10)
                    val body = if (status == 0 && len > 0) ByteArray(len).also { dis.readFully(it) } else ByteArray(0)
                    if (status == 0 && sendAck) {
                        sock.getOutputStream().write(byteArrayOf(0x00))
                        sock.getOutputStream().flush()
                    }
                    return status to body
                }
            }

            val (st1, body1) = pull(sessionId, 101L)
            assertEquals(0, st1)
            assertArrayEquals(jpeg, body1)

            // 2. 相同 deviceId 重复拉取不重复计数
            val (st2, _) = pull(sessionId, 101L)
            assertEquals(0, st2)

            // 3. 新设备 deviceId = 202 计数变为 2
            val (st3, _) = pull(sessionId, 202L)
            assertEquals(0, st3)

            // 4. 错误 sessionId 返回 status = 1
            val (st4, _) = pull(sessionId xor 1L, 303L, sendAck = false)
            assertEquals(1, st4)

            // 等待服务端处理回执
            val deadline = System.currentTimeMillis() + 2000
            while ((counts.lastOrNull() ?: 0) < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            assertEquals(listOf(1, 2), counts)
        } finally {
            server.stop()
        }
    }

    private fun loopback(): InetAddress = InetAddress.getLoopbackAddress()

    private fun requestBytes(sessionId: Long, deviceId: Long, magic: String = "BCQ1"): ByteArray =
        ByteBuffer.allocate(CastProtocol.REQUEST_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .put(magic.toByteArray())
            .putInt(sessionId.toInt())
            .putInt(deviceId.toInt())
            .array()

    private fun readResponseHeader(input: DataInputStream): ByteBuffer {
        val hdr = ByteArray(CastProtocol.RESPONSE_HEADER_BYTES)
        input.readFully(hdr)
        assertEquals("BCR1", String(hdr, 0, 4))
        return ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
    }

    @Test
    fun broadcastsAnnounceDatagramRepeatedlyOnLoopback() = runBlocking {
        val lo = loopback()
        val receiver = DatagramSocket(null).apply {
            reuseAddress = false
            bind(InetSocketAddress(lo, 0))
        }
        val jpeg = ByteArray(512) { (it * 3).toByte() }
        val crc = JpegValidator.jpegCrc32UInt(jpeg)
        val server = WifiCastServer(
            onCount = {},
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            drainTimeoutMs = 100L,
            targetUdpPort = receiver.localPort
        )
        try {
            receiver.soTimeout = 3000
            server.start(jpeg, crc)
            val expected = CastProtocol.buildAnnounce(
                server.activeSessionId,
                server.activeTcpPort,
                jpeg.size,
                crc
            )
            val pkt = DatagramPacket(ByteArray(64), 64)
            receiver.receive(pkt)
            assertEquals(CastProtocol.ANNOUNCE_BYTES, pkt.length)
            assertArrayEquals(expected, pkt.data.copyOf(pkt.length))

            // 周期重发，内容与首次完全一致
            val second = DatagramPacket(ByteArray(64), 64)
            receiver.receive(second)
            assertEquals(CastProtocol.ANNOUNCE_BYTES, second.length)
            assertArrayEquals(expected, second.data.copyOf(second.length))
        } finally {
            receiver.close()
            server.stop()
        }
    }

    @Test
    fun stopDrainsInFlightDownloadAndReleasesListener() = runBlocking {
        val counts = CopyOnWriteArrayList<Int>()
        val jpeg = ByteArray(2048) { (it * 11).toByte() }
        val crc = JpegValidator.jpegCrc32UInt(jpeg)
        val server = WifiCastServer(
            onCount = { counts.add(it) },
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            drainTimeoutMs = 3000L
        )
        server.start(jpeg, crc)
        val port = server.activeTcpPort
        val sessionId = server.activeSessionId
        try {
            Socket(loopback(), port).use { sock ->
                sock.soTimeout = 2000
                sock.getOutputStream().write(requestBytes(sessionId, 777L))
                sock.getOutputStream().flush()
                val dis = DataInputStream(sock.getInputStream())
                val hdr = readResponseHeader(dis)
                assertEquals(0, hdr.get(4).toInt() and 0xFF)
                val len = hdr.getInt(10)
                assertEquals(jpeg.size, len)
                val body = ByteArray(len)
                dis.readFully(body)
                assertArrayEquals(jpeg, body)
                assertTrue(counts.isEmpty())

                val stopJob = async(Dispatchers.IO) { server.stop() }
                // 等待监听端口关闭，确认 stop 已进入排空在途连接的阶段
                val deadline = System.currentTimeMillis() + 2000
                var listenerClosed = false
                while (System.currentTimeMillis() < deadline) {
                    try {
                        Socket().apply {
                            connect(InetSocketAddress(loopback(), port), 100)
                        }.close()
                        Thread.sleep(10)
                    } catch (_: IOException) {
                        listenerClosed = true
                        break
                    }
                }
                assertTrue(listenerClosed)
                assertTrue("stop 应在排空在途下载，而不是提前关闭连接", counts.isEmpty())

                // 在排空期间完成回执
                sock.getOutputStream().write(byteArrayOf(0x00))
                sock.getOutputStream().flush()
                stopJob.await()
            }
            assertEquals(listOf(1), counts)
            assertEquals(0L, server.activeSessionId)

            // 停止后监听端口已释放，可重新绑定
            var rebound = false
            val probeDeadline = System.currentTimeMillis() + 1000
            while (!rebound && System.currentTimeMillis() < probeDeadline) {
                try {
                    ServerSocket().use { probe ->
                        probe.reuseAddress = true
                        probe.bind(InetSocketAddress("0.0.0.0", port))
                    }
                    rebound = true
                } catch (_: IOException) {
                    Thread.sleep(20)
                }
            }
            assertTrue(rebound)
            // 重复 stop 安全
            server.stop()
        } finally {
            server.stop()
        }
    }

    @Test
    fun rejectsMalformedRequestWithStatus3() = runBlocking {
        val jpeg = ByteArray(256) { it.toByte() }
        val server = WifiCastServer(
            onCount = {},
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            drainTimeoutMs = 100L
        )
        server.start(jpeg, JpegValidator.jpegCrc32UInt(jpeg))
        try {
            Socket(loopback(), server.activeTcpPort).use { sock ->
                sock.soTimeout = 2000
                sock.getOutputStream().write(requestBytes(1L, 2L, magic = "XXXX"))
                sock.getOutputStream().flush()
                val hdr = readResponseHeader(DataInputStream(sock.getInputStream()))
                assertEquals(3, hdr.get(4).toInt() and 0xFF)
                assertEquals(0, hdr.getInt(10))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun rejectsConnectionsBeyondMaxConnectionsWithStatus2() = runBlocking {
        val jpeg = ByteArray(256) { it.toByte() }
        val crc = JpegValidator.jpegCrc32UInt(jpeg)
        val server = WifiCastServer(
            onCount = {},
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            drainTimeoutMs = 200L
        )
        server.start(jpeg, crc)
        val port = server.activeTcpPort
        val sessionId = server.activeSessionId
        val held = mutableListOf<Socket>()
        try {
            repeat(CastProtocol.MAX_CONNECTIONS) {
                val sock = Socket(loopback(), port)
                sock.soTimeout = 2000
                // 只发送半个请求，使处理协程阻塞在读取请求上，从而占满并发额度
                sock.getOutputStream().write(byteArrayOf(0x42))
                sock.getOutputStream().flush()
                held.add(sock)
            }
            var busyStatus = -1
            val deadline = System.currentTimeMillis() + 3000
            while (busyStatus != 2 && System.currentTimeMillis() < deadline) {
                val status = try {
                    Socket(loopback(), port).use { sock ->
                        sock.soTimeout = 1000
                        sock.getOutputStream().write(requestBytes(sessionId, 1L))
                        sock.getOutputStream().flush()
                        val hdr = readResponseHeader(DataInputStream(sock.getInputStream()))
                        hdr.get(4).toInt() and 0xFF
                    }
                } catch (_: IOException) {
                    -1
                }
                if (status == 2) {
                    busyStatus = 2
                } else {
                    Thread.sleep(20)
                }
            }
            assertEquals(2, busyStatus)
        } finally {
            held.forEach { runCatching { it.close() } }
            server.stop()
        }
    }

    @Test
    fun stopClosesIdleConnectionAfterDrainTimeout() = runBlocking {
        val jpeg = ByteArray(512) { (it * 5).toByte() }
        val drainTimeoutMs = 200L
        val server = WifiCastServer(
            onCount = {},
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            drainTimeoutMs = drainTimeoutMs
        )
        server.start(jpeg, JpegValidator.jpegCrc32UInt(jpeg))
        val idle = Socket(loopback(), server.activeTcpPort)
        try {
            idle.soTimeout = 2000
            // 完成一次正文拉取但不发 ACK，确保连接已在 activeSockets 且 handler 正等待 ACK
            val out = idle.getOutputStream()
            out.write(requestBytes(server.activeSessionId, 4242L))
            out.flush()
            val dis = DataInputStream(idle.getInputStream())
            val hdr = readResponseHeader(dis)
            assertEquals(0, hdr.get(4).toInt() and 0xFF)
            val len = hdr.getInt(10)
            assertEquals(jpeg.size, len)
            val body = ByteArray(len)
            dis.readFully(body)
            assertArrayEquals(jpeg, body)

            // 读超时短于服务端 ACK 超时：若 stop 未关闭连接，读取会超时并判失败
            idle.soTimeout = 1000
            val started = System.currentTimeMillis()
            server.stop()
            val elapsed = System.currentTimeMillis() - started
            assertTrue("stop 应等待排空超时后再强制关闭空闲连接（elapsed=$elapsed）", elapsed >= drainTimeoutMs)
            assertEquals(0L, server.activeSessionId)

            val closed = try {
                idle.getInputStream().read() == -1
            } catch (_: SocketTimeoutException) {
                false
            } catch (_: IOException) {
                true
            }
            assertTrue("stop 返回后连接应已关闭", closed)
        } finally {
            runCatching { idle.close() }
            server.stop()
        }
    }

    @Test
    fun startValidatesImageAndTransportBeforeBinding() = runBlocking {
        val server = WifiCastServer(
            onCount = {},
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            drainTimeoutMs = 100L
        )
        var rejected = false
        try {
            server.start(ByteArray(0), 0L)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
        assertEquals(0L, server.activeSessionId)

        rejected = false
        try {
            server.start(ByteArray(CastProtocol.MAX_JPEG_BYTES + 1), 0L)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)

        val noTransport = object : CastNetworkResolver {
            override fun resolve(): CastBindTarget? = null
        }
        val unavailable = WifiCastServer(
            onCount = {},
            networkResolver = noTransport,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            drainTimeoutMs = 100L
        )
        var noTransportFailed = false
        try {
            unavailable.start(ByteArray(16), 0L)
        } catch (_: IllegalStateException) {
            noTransportFailed = true
        }
        assertTrue(noTransportFailed)
        assertEquals(0L, unavailable.activeSessionId)

        // 失败后不影响正常启动
        server.start(ByteArray(16), 0L)
        try {
            assertTrue(server.activeTcpPort > 0)
            assertTrue(server.activeSessionId != 0L)
        } finally {
            server.stop()
        }
    }

    @Test
    fun fallsBackToEphemeralTcpPortWhenPreferredPortIsOccupied() = runBlocking {
        val blocker = ServerSocket(0, 1, InetAddress.getByName("0.0.0.0"))
        val busyPort = blocker.localPort
        val jpeg = ByteArray(256) { (it * 3).toByte() }
        val crc = JpegValidator.jpegCrc32UInt(jpeg)
        val server = WifiCastServer(
            onCount = {},
            networkResolver = loopbackResolver,
            preferredTcpPort = busyPort,
            preferredUdpPort = 0,
            drainTimeoutMs = 200L
        )
        try {
            server.start(jpeg, crc)
            val port = server.activeTcpPort
            assertTrue(port > 0)
            assertTrue(port != busyPort)
            Socket(loopback(), port).use { sock ->
                sock.soTimeout = 2000
                sock.getOutputStream().write(requestBytes(server.activeSessionId, 9L))
                sock.getOutputStream().flush()
                val dis = DataInputStream(sock.getInputStream())
                val hdr = readResponseHeader(dis)
                assertEquals(0, hdr.get(4).toInt() and 0xFF)
                val body = ByteArray(hdr.getInt(10))
                dis.readFully(body)
                assertArrayEquals(jpeg, body)
            }
        } finally {
            server.stop()
            blocker.close()
        }
    }
}
