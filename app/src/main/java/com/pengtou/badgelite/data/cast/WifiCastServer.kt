package com.pengtou.badgelite.data.cast

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.pengtou.badgelite.protocol.CastProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class CastBindTarget(
    val localAddress: InetAddress,
    val broadcastAddress: InetAddress
)

interface CastNetworkResolver {
    fun resolve(): CastBindTarget?
}

/**
 * Picks the local Wi-Fi / hotspot interface and its broadcast address.
 * Binding the UDP socket to this local IP ensures datagrams carry a source IP
 * inside the same subnet (firmware drops off-subnet or non-unicast sources).
 */
class AndroidCastNetworkResolver(private val context: Context) : CastNetworkResolver {
    private val preferredPrefixes = listOf("wlan", "ap", "swlan", "softap", "tether")

    override fun resolve(): CastBindTarget? {
        val ifaces = try {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        } catch (_: Throwable) {
            return null
        }

        val candidates = ifaces.filter { iface ->
            try {
                iface.isUp && !iface.isLoopback && !iface.isVirtual
            } catch (_: Throwable) {
                false
            }
        }

        fun pickFrom(list: List<NetworkInterface>): CastBindTarget? {
            for (iface in list) {
                val addresses = (try {
                    iface.interfaceAddresses
                } catch (_: Throwable) {
                    null
                }) ?: continue
                for (ia in addresses) {
                    val addr = ia.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val bcast = subnetBroadcastOf(ia) ?: LIMITED_BROADCAST
                        return CastBindTarget(localAddress = addr, broadcastAddress = bcast)
                    }
                }
            }
            return null
        }

        val matched = candidates
            .mapNotNull { iface ->
                val lower = iface.name.lowercase()
                val priority = preferredPrefixes.indexOfFirst { lower.startsWith(it) }
                if (priority >= 0) priority to iface else null
            }
            .sortedBy { it.first }
            .map { it.second }
        pickFrom(matched)?.let { return it }

        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val net = cm?.activeNetwork
            val caps = net?.let { cm.getNetworkCapabilities(it) }
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                val linkProps = cm.getLinkProperties(net)
                val v4 = linkProps?.linkAddresses?.firstOrNull {
                    val addr = it.address
                    addr is Inet4Address && !addr.isLinkLocalAddress && !addr.isLoopbackAddress
                }
                if (v4 != null) {
                    val prefix = v4.prefixLength
                    val computed = runCatching {
                        if (prefix in 1..30) {
                            val ipInt = java.nio.ByteBuffer.wrap(v4.address.address).int
                            val bcastInt = ipInt or (-1 shl (32 - prefix)).inv()
                            InetAddress.getByAddress(
                                byteArrayOf(
                                    (bcastInt shr 24).toByte(),
                                    (bcastInt shr 16).toByte(),
                                    (bcastInt shr 8).toByte(),
                                    bcastInt.toByte()
                                )
                            )
                        } else null
                    }.getOrNull()
                    val iface = NetworkInterface.getByInetAddress(v4.address)
                    val bcast = (try {
                        iface?.interfaceAddresses?.firstOrNull { it.address == v4.address }?.let { subnetBroadcastOf(it) }
                    } catch (_: Throwable) {
                        null
                    }) ?: computed ?: LIMITED_BROADCAST
                    return CastBindTarget(localAddress = v4.address, broadcastAddress = bcast)
                }
            }
        } catch (_: Throwable) {
            // 忽略无权限或系统异常
        }
        return null
    }

    private fun subnetBroadcastOf(ia: InterfaceAddress): InetAddress? {
        ia.broadcast?.let { return it }
        return try {
            val addr = ia.address as? Inet4Address ?: return null
            val prefix = ia.networkPrefixLength.toInt()
            if (prefix !in 1..30) return null
            val ipInt = java.nio.ByteBuffer.wrap(addr.address).int
            val bcastInt = ipInt or (-1 shl (32 - prefix)).inv()
            InetAddress.getByAddress(
                byteArrayOf(
                    (bcastInt shr 24).toByte(),
                    (bcastInt shr 16).toByte(),
                    (bcastInt shr 8).toByte(),
                    bcastInt.toByte()
                )
            )
        } catch (_: Throwable) {
            null
        }
    }

    private companion object {
        val LIMITED_BROADCAST: InetAddress = InetAddress.getByName("255.255.255.255")
    }
}

data class CastSessionState(
    val phase: String,
    val code: String,
    val seconds: Int,
    val ready: Int,
    val count: Int,
    val errors: Int
)

/**
 * Single foreground cast session aligned with firmware `tongpin.c` and HarmonyOS `WifiCast.ets`:
 * - UDP `BCC1` announces every 500 ms (alternating subnet broadcast and 255.255.255.255),
 *   carrying flags=0 (immediate) or flags=2 (timed reveal) and fixed TCP port 45822.
 * - TCP `BCQ1` request → `BCR1` status + JPEG body.
 * - Immediate mode waits for 1-byte ack 0; reveal mode waits for `0x10` READY, then `show()`
 *   stops discovery, sends `0x11` SHOW only to READY peers and collects their final ack.
 * - Leaving the page uses [stopImmediate]; pressing Stop or countdown end uses [stop] (drain).
 */
class WifiCastServer(
    private val onState: (CastSessionState) -> Unit,
    private val networkResolver: CastNetworkResolver,
    private val preferredTcpPort: Int = CastProtocol.TCP_PORT,
    private val preferredUdpPort: Int = CastProtocol.UDP_PORT,
    private val targetUdpPort: Int = CastProtocol.UDP_PORT,
    private val sessionDurationMs: Long = CastProtocol.SESSION_DURATION_MS,
    private val announceIntervalMs: Long = CastProtocol.ANNOUNCE_INTERVAL_MS,
    private val requestTimeoutMs: Long = CastProtocol.REQUEST_TIMEOUT_MS,
    private val sendTimeoutMs: Long = CastProtocol.SEND_TIMEOUT_MS,
    private val readyTimeoutMs: Long = CastProtocol.READY_TIMEOUT_MS,
    private val drawAckTimeoutMs: Long = CastProtocol.DRAW_ACK_TIMEOUT_MS,
    private val immediateAckTimeoutMs: Long = CastProtocol.IMMEDIATE_ACK_TIMEOUT_MS
) {
    private class ClientPeer(val socket: Socket) {
        @Volatile var stage: String = "request"
        @Volatile var deviceId: Long = -1L
        @Volatile var closed: Boolean = false
        @Volatile var deadlineMs: Long = 0L
    }

    private val lock = Any()
    private val lifecycleMutex = kotlinx.coroutines.sync.Mutex()
    private val random = SecureRandom()
    private val publishedSeq = AtomicLong(0L)
    private val stateSeq = AtomicLong(0L)
    private val everStarted = AtomicBoolean(false)

    private var phase: String = "opening"
    private var reveal: Boolean = false
    private var endAtMs: Long = 0L
    private var sessionId: Long = 0L
    private var count: Int = 0
    private var errors: Int = 0
    private var failedSends: Int = 0
    private var limited: Boolean = false

    private val clients = ArrayList<ClientPeer>()
    private val delivered = HashSet<Long>()
    private var jpegBytes: ByteArray = ByteArray(0)

    private var scope: CoroutineScope? = null
    private var tickerJob: Job? = null
    private var drainJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null
    private var target: CastBindTarget? = null

    @Volatile var activeTcpPort: Int = preferredTcpPort
        private set
    @Volatile var activeSessionId: Long = 0L
        private set

    val sessionCode: String
        get() = synchronized(lock) { if (sessionId == 0L) "" else CastProtocol.verificationCode(sessionId) }

    suspend fun start(jpeg: ByteArray, crc: Long, reveal: Boolean = false) = withContext(Dispatchers.IO) {
        require(jpeg.isNotEmpty() && jpeg.size <= CastProtocol.MAX_JPEG_BYTES) { "image size" }
        lifecycleMutex.lock()
        try {
            val targetNow = synchronized(lock) {
                if (phase != "opening" || everStarted.get()) return@withContext
                everStarted.set(true)
                networkResolver.resolve()
            } ?: throw IllegalStateException("no transport")

            val rawSid = random.nextInt().toLong() and 0xFFFFFFFFL
            val sid = if (rawSid == 0L) 1L else rawSid
            val crcUint = crc and 0xFFFFFFFFL

            val server = openServerSocket() ?: run {
                throw IllegalStateException("listen failed")
            }
            val udp = try {
                openUdpSocket(targetNow.localAddress)
            } catch (e: Throwable) {
                closeQuietly(server)
                throw IllegalStateException("udp failed", e)
            }

            val castScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val proceed = synchronized(lock) {
                if (phase != "opening") {
                    false
                } else {
                    sessionId = sid
                    this@WifiCastServer.reveal = reveal
                    jpegBytes = jpeg
                    target = targetNow
                    endAtMs = System.currentTimeMillis() + sessionDurationMs
                    failedSends = 0
                    limited = false
                    phase = "casting"
                    scope = castScope
                    serverSocket = server
                    udpSocket = udp
                    activeSessionId = sid
                    activeTcpPort = server.localPort
                    true
                }
            }
            if (!proceed) {
                closeQuietly(udp)
                closeQuietly(server)
                castScope.cancel()
                return@withContext
            }

            val announcePacket = CastProtocol.buildAnnounce(
                sessionId = sid,
                tcpPort = server.localPort,
                payloadLen = jpeg.size,
                crc = crcUint,
                reveal = reveal
            )

            castScope.launch { acceptLoop(server, sid, jpeg, crcUint, castScope) }
            val ticker = castScope.launch {
                while (isActive) {
                    val st = synchronized(lock) { phase }
                    if (st != "casting") break
                    if (System.currentTimeMillis() >= endAtMs) {
                        beginDrain(show = false)
                        break
                    }
                    publish()
                    val udpSock = synchronized(lock) { udpSocket }
                    if (udpSock != null) {
                        val broadcastTarget = synchronized(lock) {
                            val t = if (limited) LIMITED_BROADCAST else (target?.broadcastAddress ?: LIMITED_BROADCAST)
                            limited = !limited
                            t
                        }
                        try {
                            val dgram = DatagramPacket(
                                announcePacket,
                                announcePacket.size,
                                broadcastTarget,
                                targetUdpPort
                            )
                            udpSock.send(dgram)
                            synchronized(lock) { failedSends = 0 }
                        } catch (_: Throwable) {
                            val fail = synchronized(lock) {
                                failedSends++
                                failedSends >= 3 && phase == "casting"
                            }
                            if (fail) {
                                finish(failed = true)
                                break
                            }
                        }
                    }
                    delay(announceIntervalMs)
                }
            }
            synchronized(lock) { tickerJob = ticker }

            publish()
        } finally {
            lifecycleMutex.unlock()
        }
    }

    /** 统一揭晓：停止通告/监听，只向已 READY 的设备发送 SHOW。 */
    fun show() {
        val expired = synchronized(lock) { phase == "casting" && System.currentTimeMillis() >= endAtMs }
        if (expired) {
            stopSession(immediate = false)
            return
        }
        val canShow = synchronized(lock) {
            reveal && phase == "casting" && clients.any { it.stage == "ready" }
        }
        if (canShow) beginDrain(show = true)
    }

    /** 正常停止：停止发现，给在途即时传输留出排空时间后结束为 done。 */
    suspend fun stop() = withContext(Dispatchers.IO + NonCancellable) {
        stopSession(immediate = false)
    }

    /** 立即结束：直接关闭所有监听与连接（离开页面、切后台、替换旧会话时使用）。 */
    suspend fun stopImmediate() = withContext(Dispatchers.IO + NonCancellable) {
        stopSession(immediate = true)
    }

    private fun stopSession(immediate: Boolean) {
        val current = synchronized(lock) { phase }
        if (immediate || current == "opening") {
            finish(failed = false)
        } else if (current == "casting") {
            beginDrain(show = false)
        }
    }

    private suspend fun acceptLoop(
        server: ServerSocket,
        expectedSessionId: Long,
        jpeg: ByteArray,
        crc: Long,
        hostScope: CoroutineScope
    ) {
        while (hostScope.isActive && isPhase("casting")) {
            val client = try {
                server.accept()
            } catch (_: Throwable) {
                if (isPhase("casting") && hostScope.isActive) {
                    delay(50)
                    continue
                }
                break
            }
            val peer = synchronized(lock) {
                if (phase != "casting" || clients.size >= CastProtocol.MAX_ACCEPTED_CLIENTS) {
                    null
                } else {
                    ClientPeer(client).also { clients.add(it) }
                }
            }
            if (peer == null) {
                closeQuietly(client)
                continue
            }
            try {
                client.tcpNoDelay = true
            } catch (_: Throwable) {
            }
            peer.deadlineMs = System.currentTimeMillis() + requestTimeoutMs
            hostScope.launch { handlePeer(peer, expectedSessionId, jpeg, crc, hostScope) }
        }
    }

    private suspend fun handlePeer(
        peer: ClientPeer,
        expectedSessionId: Long,
        jpeg: ByteArray,
        crc: Long,
        hostScope: CoroutineScope
    ) {
        try {
            val input = peer.socket.getInputStream()
            val reqBytes = ByteArray(CastProtocol.REQUEST_BYTES)
            var used = 0
            while (used < CastProtocol.REQUEST_BYTES) {
                if (!isPeerOpen(peer)) return
                val remaining = peer.deadlineMs - System.currentTimeMillis()
                if (remaining <= 0L) {
                    closePeer(peer, error = true)
                    return
                }
                peer.socket.soTimeout = minOf(remaining, READ_SLICE_MS).coerceAtLeast(1L).toInt()
                val n = try {
                    input.read(reqBytes, used, CastProtocol.REQUEST_BYTES - used)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                if (n < 0) {
                    closePeer(peer, error = true)
                    return
                }
                used += n
            }
            if (!isPeerOpen(peer)) return

            val req = CastProtocol.parseRequest(reqBytes)
            val deviceId = if (req != null && req.sessionId == expectedSessionId) req.deviceId else null
            val status = synchronized(lock) {
                if (peer.closed || phase != "casting") {
                    -1
                } else {
                    val idx = clients.indexOf(peer)
                    when {
                        deviceId == null -> CastProtocol.STATUS_ENDED
                        idx < 0 -> CastProtocol.STATUS_ENDED
                        idx >= CastProtocol.MAX_CONNECTIONS -> CastProtocol.STATUS_BUSY
                        else -> CastProtocol.STATUS_OK
                    }
                }
            }
            if (status < 0) return

            peer.stage = "header"
            peer.deadlineMs = System.currentTimeMillis() + sendTimeoutMs
            val out = peer.socket.getOutputStream()
            val sentOk = try {
                withWriteWatchdog(peer) {
                    val header = CastProtocol.buildResponseHeader(
                        status = status,
                        payloadLen = if (status == CastProtocol.STATUS_OK) jpeg.size else 0,
                        crc = if (status == CastProtocol.STATUS_OK) crc else 0L
                    )
                    out.write(header)
                    out.flush()
                    if (status == CastProtocol.STATUS_OK) {
                        var offset = 0
                        while (offset < jpeg.size) {
                            val len = minOf(32768, jpeg.size - offset)
                            out.write(jpeg, offset, len)
                            offset += len
                        }
                        out.flush()
                    }
                }
                true
            } catch (_: Throwable) {
                false
            }
            if (!sentOk || !isPeerOpen(peer)) {
                if (isPeerOpen(peer)) closePeer(peer, error = true)
                return
            }
            if (status != CastProtocol.STATUS_OK) {
                closePeer(peer, error = false)
                return
            }

            val devId = deviceId ?: run {
                closePeer(peer, error = false)
                return
            }
            peer.deviceId = devId

            if (reveal) {
                peer.stage = "prepare"
                peer.deadlineMs = System.currentTimeMillis() + readyTimeoutMs
                val signal = readByteUntilDeadline(peer, input)
                if (!isPeerOpen(peer)) return
                if (signal != CastProtocol.SIGNAL_READY || !isPhase("casting")) {
                    closePeer(peer, error = true)
                    return
                }
                peer.stage = "ready"
                peer.deadlineMs = System.currentTimeMillis() + maxOf(1L, endAtMs - System.currentTimeMillis() + 200L)
                publish()

                while (isPeerOpen(peer)) {
                    val b = readByteUntilDeadline(peer, input)
                    if (!isPeerOpen(peer)) return
                    if (b == 0 && peer.stage == "ack") {
                        recordDelivery(devId)
                        closePeer(peer, error = false)
                        return
                    }
                    closePeer(peer, error = true)
                    return
                }
            } else {
                peer.stage = "ack"
                peer.deadlineMs = System.currentTimeMillis() + immediateAckTimeoutMs
                val b = readByteUntilDeadline(peer, input)
                if (!isPeerOpen(peer)) return
                if (b == 0) {
                    recordDelivery(devId)
                    closePeer(peer, error = false)
                } else {
                    closePeer(peer, error = true)
                }
            }
        } catch (_: Throwable) {
            if (isPeerOpen(peer)) closePeer(peer, error = true)
        }
    }

    private fun readByteUntilDeadline(peer: ClientPeer, input: InputStream): Int {
        while (true) {
            if (!isPeerOpen(peer)) return -3
            val remaining = peer.deadlineMs - System.currentTimeMillis()
            if (remaining <= 0L) return -2
            peer.socket.soTimeout = minOf(remaining, READ_SLICE_MS).coerceAtLeast(1L).toInt()
            try {
                val b = input.read()
                return if (b < 0) -1 else b
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: Throwable) {
                return -3
            }
        }
    }

    private suspend fun withWriteWatchdog(peer: ClientPeer, block: () -> Unit) {
        val watchdog = scope?.launch {
            delay(sendTimeoutMs)
            if (!peer.closed) closeQuietly(peer.socket)
        }
        try {
            block()
        } finally {
            watchdog?.cancel()
        }
    }

    private fun recordDelivery(deviceId: Long) {
        synchronized(lock) {
            if (phase != "casting" && phase != "draining") return
            delivered.add(deviceId)
            count = delivered.size
        }
    }

    private fun closePeer(peer: ClientPeer, error: Boolean) {
        val finishNow: Boolean
        val shouldPublish: Boolean
        synchronized(lock) {
            if (peer.closed) return
            peer.closed = true
            peer.stage = "closed"
            clients.remove(peer)
            if (error) errors++
            finishNow = phase == "draining" && clients.isEmpty()
            shouldPublish = phase == "casting" || phase == "draining"
        }
        closeQuietly(peer.socket)
        when {
            finishNow -> finish(failed = false)
            shouldPublish -> publish()
        }
    }

    private fun beginDrain(show: Boolean) {
        val toDropClean = ArrayList<ClientPeer>()
        val toShow = ArrayList<ClientPeer>()
        val graceMs: Long
        val ticker: Job?
        val udp: DatagramSocket?
        val server: ServerSocket?
        val hostScope: CoroutineScope?

        synchronized(lock) {
            if (phase != "casting") return
            phase = "draining"
            val now = System.currentTimeMillis()
            graceMs = if (show) drawAckTimeoutMs else immediateAckTimeoutMs
            for (p in clients.toList()) {
                if (show && p.stage == "ready") {
                    p.stage = "ack"
                    p.deadlineMs = now + drawAckTimeoutMs
                    toShow.add(p)
                } else if (reveal || p.stage == "request") {
                    toDropClean.add(p)
                }
            }
            ticker = tickerJob
            tickerJob = null
            udp = udpSocket
            udpSocket = null
            server = serverSocket
            serverSocket = null
            hostScope = scope
            val drainDelay = graceMs + CastProtocol.DRAIN_EXTRA_MS
            drainJob = hostScope?.launch {
                delay(drainDelay)
                finish(failed = false)
            }
        }

        ticker?.cancel()
        closeQuietly(udp)
        closeQuietly(server)

        for (p in toDropClean) {
            closePeer(p, error = false)
        }
        if (hostScope != null) {
            for (p in toShow) {
                if (!isPeerOpen(p)) continue
                hostScope.launch {
                    try {
                        p.socket.getOutputStream().write(byteArrayOf(CastProtocol.SIGNAL_SHOW.toByte()))
                        p.socket.getOutputStream().flush()
                    } catch (_: Throwable) {
                        if (isPeerOpen(p)) closePeer(p, error = true)
                    }
                }
            }
        }
        publish()
    }

    private fun finish(failed: Boolean) {
        val peersToClose: List<ClientPeer>
        val ticker: Job?
        val drain: Job?
        val udp: DatagramSocket?
        val server: ServerSocket?

        synchronized(lock) {
            if (phase == "done" || phase == "failed") return
            phase = if (failed) "failed" else "done"
            peersToClose = clients.toList()
            clients.clear()
            for (p in peersToClose) {
                p.closed = true
                p.stage = "closed"
            }
            ticker = tickerJob
            tickerJob = null
            drain = drainJob
            drainJob = null
            udp = udpSocket
            udpSocket = null
            server = serverSocket
            serverSocket = null
            jpegBytes = ByteArray(0)
            activeSessionId = 0L
        }

        ticker?.cancel()
        drain?.cancel()
        closeQuietly(udp)
        closeQuietly(server)
        for (p in peersToClose) closeQuietly(p.socket)

        publish()
    }

    private fun publish() {
        val seq: Long
        val snapshot: CastSessionState
        synchronized(lock) {
            val readyIds = HashSet<Long>()
            for (p in clients) {
                if (p.stage == "ready") readyIds.add(p.deviceId)
            }
            val diff = endAtMs - System.currentTimeMillis()
            val seconds = if (endAtMs > 0L && diff > 0L) ((diff + 999L) / 1000L).toInt() else 0
            val code = if (sessionId == 0L) "" else CastProtocol.verificationCode(sessionId)
            snapshot = CastSessionState(
                phase = phase,
                code = code,
                seconds = seconds,
                ready = readyIds.size,
                count = count,
                errors = errors
            )
            seq = stateSeq.incrementAndGet()
        }
        deliverSnapshot(snapshot, seq)
    }

    private fun deliverSnapshot(snapshot: CastSessionState, seq: Long) {
        while (true) {
            val prev = publishedSeq.get()
            if (prev >= seq) return
            if (publishedSeq.compareAndSet(prev, seq)) {
                try {
                    onState(snapshot)
                } catch (_: Throwable) {
                }
                return
            }
        }
    }

    private fun isPhase(expected: String): Boolean = synchronized(lock) { phase == expected }

    private fun isPeerOpen(peer: ClientPeer): Boolean = !peer.closed

    private fun openServerSocket(): ServerSocket? {
        val server = ServerSocket()
        return try {
            server.reuseAddress = true
            server.bind(InetSocketAddress("0.0.0.0", preferredTcpPort))
            // 固件只回连通告里的 TCP 端口且强制等于 45822，不能用临时端口替代固定端口
            if (preferredTcpPort > 0 && server.localPort != preferredTcpPort) {
                closeQuietly(server)
                null
            } else {
                server
            }
        } catch (_: Throwable) {
            closeQuietly(server)
            null
        }
    }

    private fun openUdpSocket(localAddress: InetAddress): DatagramSocket {
        if (preferredUdpPort > 0) {
            val preferred = DatagramSocket(null)
            try {
                preferred.reuseAddress = true
                preferred.broadcast = true
                preferred.bind(InetSocketAddress(localAddress, preferredUdpPort))
                return preferred
            } catch (_: Throwable) {
                closeQuietly(preferred)
            }
        }
        val fallback = DatagramSocket(null)
        try {
            fallback.reuseAddress = true
            fallback.broadcast = true
            fallback.bind(InetSocketAddress(localAddress, 0))
            return fallback
        } catch (e: Throwable) {
            closeQuietly(fallback)
            throw e
        }
    }

    private fun closeQuietly(closeable: Closeable?) {
        try {
            closeable?.close()
        } catch (_: Throwable) {
        }
    }

    private companion object {
        val LIMITED_BROADCAST: InetAddress = InetAddress.getByName("255.255.255.255")
        const val READ_SLICE_MS = 200L
    }
}
