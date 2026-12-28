package com.pengtou.badgelite.data

import com.pengtou.badgelite.data.cast.CastBindTarget
import com.pengtou.badgelite.data.cast.CastNetworkResolver
import com.pengtou.badgelite.data.cast.CastSessionState
import com.pengtou.badgelite.data.cast.WifiCastServer
import com.pengtou.badgelite.protocol.CastProtocol
import com.pengtou.badgelite.protocol.JpegValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

class WifiCastServerTest {
    private val loopbackResolver = object : CastNetworkResolver {
        override fun resolve(): CastBindTarget {
            val lo = InetAddress.getLoopbackAddress()
            return CastBindTarget(localAddress = lo, broadcastAddress = lo)
        }
    }

    private class StateProbe {
        val latest = AtomicReference<CastSessionState?>(null)
        val history = CopyOnWriteArrayList<CastSessionState>()
        val onState: (CastSessionState) -> Unit = { s ->
            history.add(s)
            latest.set(s)
        }

        fun phase(): String? = latest.get()?.phase

        suspend fun awaitPhase(target: String, timeoutMs: Long = 3000L): CastSessionState {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val s = latest.get()
                if (s != null && s.phase == target) return s
                delay(15)
            }
            throw AssertionError("等待阶段 $target 超时，当前=$latest，历史=${history.map { it.phase + ":" + it.count + "/" + it.ready + "/" + it.errors }}")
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

    private class Pulled(val status: Int, val body: ByteArray, val rawHeader: ByteBuffer)

    private fun pullOnce(port: Int, sid: Long, did: Long, sendAck: Boolean = true, magic: String = "BCQ1"): Pulled {
        Socket(loopback(), port).use { sock ->
            sock.soTimeout = 3000
            val out = sock.getOutputStream()
            out.write(requestBytes(sid, did, magic))
            out.flush()
            val dis = DataInputStream(sock.getInputStream())
            val hdr = readResponseHeader(dis)
            val status = hdr.get(4).toInt() and 0xFF
            val len = hdr.getInt(10)
            val body = if (status == 0 && len > 0) ByteArray(len).also { dis.readFully(it) } else ByteArray(0)
            if (status == 0 && sendAck) {
                out.write(byteArrayOf(0x00))
                out.flush()
            }
            return Pulled(status, body, hdr)
        }
    }

    @Test
    fun immediateModeDeliversDeduplicatesDevicesAndDrainsOnStop() = runBlocking {
        val probe = StateProbe()
        val jpeg = ByteArray(2048) { (it * 7).toByte() }
        val crc = JpegValidator.jpegCrc32UInt(jpeg)
        val server = WifiCastServer(
            onState = probe.onState,
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            sessionDurationMs = 8000L
        )
        server.start(jpeg, crc, reveal = false)
        val port = server.activeTcpPort
        val sid = server.activeSessionId
        try {
            val initial = probe.awaitPhase("casting")
            assertTrue(port > 0)
            assertTrue(sid != 0L)
            assertEquals(CastProtocol.verificationCode(sid), initial.code)
            assertEquals(6, initial.code.length)
            assertTrue(initial.seconds in 1..8)

            val r1 = pullOnce(port, sid, 101L)
            assertEquals(0, r1.status)
            assertArrayEquals(jpeg, r1.body)
            pullOnce(port, sid, 101L)
            pullOnce(port, sid, 202L)

            val wrongSid = pullOnce(port, sid xor 1L, 303L, sendAck = false)
            assertEquals(CastProtocol.STATUS_ENDED, wrongSid.status)
            assertEquals(0, wrongSid.body.size)
            for (i in 5 until 18) assertEquals(0, wrongSid.rawHeader.get(i).toInt())

            probe.awaitPhase("casting")
            val deadline = System.currentTimeMillis() + 2000
            while ((probe.latest.get()?.count ?: 0) < 2 && System.currentTimeMillis() < deadline) delay(20)
            assertEquals(2, probe.latest.get()?.count)

            // 一个在途连接在 stop 后完成回执，随后会话收尾为 done
            val inflight = Socket(loopback(), port)
            try {
                inflight.soTimeout = 3000
                inflight.getOutputStream().write(requestBytes(sid, 303L))
                inflight.getOutputStream().flush()
                val dis = DataInputStream(inflight.getInputStream())
                val hdr = readResponseHeader(dis)
                assertEquals(0, hdr.get(4).toInt() and 0xFF)
                val body = ByteArray(hdr.getInt(10))
                dis.readFully(body)
                assertArrayEquals(jpeg, body)

                val stopJob = async(Dispatchers.IO) { server.stop() }
                probe.awaitPhase("draining")
                stopJob.await()

                inflight.getOutputStream().write(byteArrayOf(0x00))
                inflight.getOutputStream().flush()
                val done = probe.awaitPhase("done", 3000L)
                assertEquals(3, done.count)
                assertEquals(0, done.ready)
                assertEquals(0L, server.activeSessionId)

                // 监听已释放，端口可重新绑定
                ServerSocket().use { probeSock ->
                    probeSock.reuseAddress = true
                    probeSock.bind(InetSocketAddress("0.0.0.0", port))
                }
            } finally {
                inflight.close()
            }
            server.stop()
        } finally {
            server.stopImmediate()
        }
    }

    @Test
    fun revealModeWaitsForReadyAndRevealsOnlyReadyDevices() = runBlocking {
        val probe = StateProbe()
        val jpeg = ByteArray(4096) { (it * 5).toByte() }
        val crc = JpegValidator.jpegCrc32UInt(jpeg)
        val server = WifiCastServer(
            onState = probe.onState,
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            sessionDurationMs = 10000L,
            readyTimeoutMs = 6000L,
            drawAckTimeoutMs = 2500L
        )
        server.start(jpeg, crc, reveal = true)
        val port = server.activeTcpPort
        val sid = server.activeSessionId

        val peerA = Socket(loopback(), port)
        val peerB = Socket(loopback(), port)
        try {
            probe.awaitPhase("casting")

            fun readBody(sock: Socket, did: Long) {
                sock.soTimeout = 3000
                sock.getOutputStream().write(requestBytes(sid, did))
                sock.getOutputStream().flush()
                val dis = DataInputStream(sock.getInputStream())
                val hdr = readResponseHeader(dis)
                assertEquals(0, hdr.get(4).toInt() and 0xFF)
                val body = ByteArray(hdr.getInt(10))
                dis.readFully(body)
                assertArrayEquals(jpeg, body)
            }

            readBody(peerA, 111L)
            readBody(peerB, 222L)

            // B 未发送 READY，此时 reveal 不应视为就绪
            assertEquals(0, probe.latest.get()?.ready ?: 0)

            peerA.getOutputStream().write(byteArrayOf(CastProtocol.SIGNAL_READY.toByte()))
            peerA.getOutputStream().flush()

            val readyStateDeadline = System.currentTimeMillis() + 2000
            while ((probe.latest.get()?.ready ?: 0) < 1 && System.currentTimeMillis() < readyStateDeadline) delay(20)
            val readyState = probe.latest.get()!!
            assertEquals("casting", readyState.phase)
            assertEquals(1, readyState.ready)
            assertEquals(0, readyState.count)

            // A 收到 SHOW 前不能先收到展示回执；B 会在 show() 时被服务端断开而不收到 SHOW
            server.show()
            assertEquals("draining", probe.awaitPhase("draining").phase)

            // B：只应读到 EOF 或连接关闭，绝不能收到 0x11 SHOW
            peerB.soTimeout = 2000
            val bByte = try {
                peerB.getInputStream().read()
            } catch (_: IOException) {
                -1
            }
            assertNotEquals(CastProtocol.SIGNAL_SHOW, bByte)

            // A：应收到 0x11 SHOW，随后回复 0 回执
            peerA.soTimeout = 2000
            val showByte = peerA.getInputStream().read()
            assertEquals(CastProtocol.SIGNAL_SHOW, showByte)
            peerA.getOutputStream().write(byteArrayOf(0x00))
            peerA.getOutputStream().flush()

            val done = probe.awaitPhase("done", 3000L)
            val trace = probe.history.joinToString { "${it.phase}(c=${it.count},r=${it.ready},e=${it.errors})" }
            assertEquals("count 不符，轨迹=$trace, done=$done", 1, done.count)
            assertEquals(0, done.ready)
            assertEquals("errors 不符，轨迹=$trace", 0, done.errors)
            assertEquals(0L, server.activeSessionId)
        } finally {
            peerA.close()
            peerB.close()
            server.stopImmediate()
        }
    }

    @Test
    fun revealShowWithoutReadyDevicesIsNoOpAndBroadcastsFlags2() = runBlocking {
        val receiver = DatagramSocket(null).apply {
            reuseAddress = false
            bind(InetSocketAddress(loopback(), 0))
            soTimeout = 3000
        }
        val probe = StateProbe()
        val jpeg = ByteArray(1024) { (it * 3).toByte() }
        val crc = JpegValidator.jpegCrc32UInt(jpeg)
        val server = WifiCastServer(
            onState = probe.onState,
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            targetUdpPort = receiver.localPort,
            sessionDurationMs = 6000L
        )
        try {
            server.start(jpeg, crc, reveal = true)
            probe.awaitPhase("casting")

            val pkt1 = DatagramPacket(ByteArray(64), 64)
            receiver.receive(pkt1)
            assertEquals(CastProtocol.ANNOUNCE_BYTES, pkt1.length)
            val expected = CastProtocol.buildAnnounce(server.activeSessionId, server.activeTcpPort, jpeg.size, crc, reveal = true)
            assertArrayEquals(expected, pkt1.data.copyOf(pkt1.length))
            assertEquals(2, pkt1.data[7].toInt() and 0xFF)

            val pkt2 = DatagramPacket(ByteArray(64), 64)
            receiver.receive(pkt2)
            assertArrayEquals(expected, pkt2.data.copyOf(pkt2.length))

            // 没有已就绪设备时 show() 不改变阶段
            server.show()
            delay(150)
            assertEquals("casting", probe.phase())

            server.stopImmediate()
            assertEquals("done", probe.awaitPhase("done").phase)
        } finally {
            receiver.close()
            server.stopImmediate()
        }
    }

    @Test
    fun malformedRequestsGetEndedStatusWithoutErrorCount() = runBlocking {
        val probe = StateProbe()
        val server = WifiCastServer(
            onState = probe.onState,
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            sessionDurationMs = 5000L
        )
        server.start(ByteArray(256) { it.toByte() }, 0L)
        try {
            probe.awaitPhase("casting")
            val res = pullOnce(server.activeTcpPort, 1L, 2L, sendAck = false, magic = "XXXX")
            assertEquals(CastProtocol.STATUS_ENDED, res.status)
            assertEquals(0, res.body.size)
            assertEquals(0, res.rawHeader.getInt(10))
            delay(100)
            assertEquals(0, probe.latest.get()?.errors)
        } finally {
            server.stopImmediate()
        }
    }

    @Test
    fun seventeenthConcurrentClientReceivesBusyStatus() = runBlocking {
        val probe = StateProbe()
        val server = WifiCastServer(
            onState = probe.onState,
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            sessionDurationMs = 10000L,
            requestTimeoutMs = 10000L
        )
        server.start(ByteArray(256) { it.toByte() }, JpegValidator.jpegCrc32UInt(ByteArray(256)), reveal = false)
        val port = server.activeTcpPort
        val sid = server.activeSessionId
        val held = mutableListOf<Socket>()
        try {
            probe.awaitPhase("casting")
            repeat(CastProtocol.MAX_CONNECTIONS) {
                val sock = Socket(loopback(), port)
                sock.soTimeout = 3000
                sock.getOutputStream().write(byteArrayOf(0x42))
                sock.getOutputStream().flush()
                held.add(sock)
            }
            delay(150)

            var busyStatus = -1
            val deadline = System.currentTimeMillis() + 3000
            while (busyStatus != CastProtocol.STATUS_BUSY && System.currentTimeMillis() < deadline) {
                val status = try {
                    Socket(loopback(), port).use { sock ->
                        sock.soTimeout = 1000
                        sock.getOutputStream().write(requestBytes(sid, 1L))
                        sock.getOutputStream().flush()
                        val hdr = readResponseHeader(DataInputStream(sock.getInputStream()))
                        hdr.get(4).toInt() and 0xFF
                    }
                } catch (_: IOException) {
                    -1
                }
                if (status == CastProtocol.STATUS_BUSY) busyStatus = status else delay(20)
            }
            assertEquals(CastProtocol.STATUS_BUSY, busyStatus)
        } finally {
            held.forEach { runCatching { it.close() } }
            server.stopImmediate()
        }
    }

    @Test
    fun timeoutAndUnackedDisconnectCountErrors() = runBlocking {
        val probe = StateProbe()
        val jpeg = ByteArray(512) { (it * 11).toByte() }
        val server = WifiCastServer(
            onState = probe.onState,
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            sessionDurationMs = 8000L,
            requestTimeoutMs = 400L,
            immediateAckTimeoutMs = 600L
        )
        server.start(jpeg, JpegValidator.jpegCrc32UInt(jpeg))
        try {
            probe.awaitPhase("casting")
            // 1. 连接后不发请求，请求读取超时关闭
            val idle = Socket(loopback(), server.activeTcpPort)
            idle.soTimeout = 2000
            val idleRead = try {
                idle.getInputStream().read()
            } catch (_: IOException) {
                -1
            }
            idle.close()
            assertEquals(-1, idleRead)

            val deadline = System.currentTimeMillis() + 2000
            while ((probe.latest.get()?.errors ?: 0) < 1 && System.currentTimeMillis() < deadline) delay(20)
            assertEquals(1, probe.latest.get()?.errors)

            // 2. 拉取正文后不发送回执直接关闭 → 计入未确认
            pullOnce(server.activeTcpPort, server.activeSessionId, 999L, sendAck = false)
            val deadline2 = System.currentTimeMillis() + 2000
            while ((probe.latest.get()?.errors ?: 0) < 2 && System.currentTimeMillis() < deadline2) delay(20)
            assertEquals(2, probe.latest.get()?.errors)
            assertEquals(0, probe.latest.get()?.count)
        } finally {
            server.stopImmediate()
        }
    }

    @Test
    fun fixedTcpPortOccupiedFailsInsteadOfUsingEphemeralPort() = runBlocking {
        val blocker = ServerSocket()
        blocker.reuseAddress = true
        blocker.bind(InetSocketAddress("0.0.0.0", 0))
        val busyPort = blocker.localPort
        val probe = StateProbe()
        val server = WifiCastServer(
            onState = probe.onState,
            networkResolver = loopbackResolver,
            preferredTcpPort = busyPort,
            preferredUdpPort = 0
        )
        try {
            var failed = false
            try {
                server.start(ByteArray(256), 0L)
            } catch (_: IllegalStateException) {
                failed = true
            }
            assertTrue("固定 TCP 端口被占用时必须失败，不能回退到临时端口", failed)
            assertEquals(0L, server.activeSessionId)
        } finally {
            server.stopImmediate()
            blocker.close()
        }
    }

    @Test
    fun startValidatesImageAndTransportAndStopImmediateClosesActivePeers() = runBlocking {
        val probe = StateProbe()
        val server = WifiCastServer(
            onState = probe.onState,
            networkResolver = loopbackResolver,
            preferredTcpPort = 0,
            preferredUdpPort = 0,
            sessionDurationMs = 5000L,
            immediateAckTimeoutMs = 5000L
        )
        var rejected = false
        try {
            server.start(ByteArray(0), 0L)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)

        val noTransport = WifiCastServer(
            onState = {},
            networkResolver = object : CastNetworkResolver {
                override fun resolve(): CastBindTarget? = null
            },
            preferredTcpPort = 0,
            preferredUdpPort = 0
        )
        var noTransportFailed = false
        try {
            noTransport.start(ByteArray(16), 0L)
        } catch (_: IllegalStateException) {
            noTransportFailed = true
        }
        assertTrue(noTransportFailed)
        noTransport.stopImmediate()

        val jpeg = ByteArray(1024) { it.toByte() }
        server.start(jpeg, JpegValidator.jpegCrc32UInt(jpeg))
        probe.awaitPhase("casting")
        val sock = Socket(loopback(), server.activeTcpPort)
        try {
            sock.soTimeout = 2000
            sock.getOutputStream().write(requestBytes(server.activeSessionId, 42L))
            sock.getOutputStream().flush()
            val dis = DataInputStream(sock.getInputStream())
            val hdr = readResponseHeader(dis)
            assertEquals(0, hdr.get(4).toInt() and 0xFF)
            dis.skipBytes(hdr.getInt(10))

            val t0 = System.currentTimeMillis()
            server.stopImmediate()
            assertTrue(System.currentTimeMillis() - t0 < 1500L)
            assertEquals("done", probe.phase())
            val afterStop = try {
                sock.getInputStream().read()
            } catch (_: IOException) {
                -1
            }
            assertEquals(-1, afterStop)
            assertEquals(0L, server.activeSessionId)
        } finally {
            sock.close()
            server.stopImmediate()
        }
    }
}
