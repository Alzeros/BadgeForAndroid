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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

data class CastBindTarget(
    val localAddress: InetAddress,
    val broadcastAddress: InetAddress
)

interface CastNetworkResolver {
    fun resolve(): CastBindTarget?
}

/**
 * Picks the local Wi-Fi / hotspot interface and its broadcast address.
 * Returns null when no usable transport is available (e.g. cellular only).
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
                        val bcast = ia.broadcast ?: LIMITED_BROADCAST
                        return CastBindTarget(localAddress = addr, broadcastAddress = bcast)
                    }
                }
            }
            return null
        }

        // 按前缀优先级匹配 Wi-Fi / 热点接口（同一接口上可能有多个地址）
        val matched = candidates
            .mapNotNull { iface ->
                val lower = iface.name.lowercase()
                val priority = preferredPrefixes.indexOfFirst { lower.startsWith(it) }
                if (priority >= 0) priority to iface else null
            }
            .sortedBy { it.first }
            .map { it.second }
        pickFrom(matched)?.let { return it }

        // 若系统报告当前默认网络为 Wi-Fi，则尝试其链路地址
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
                    val iface = NetworkInterface.getByInetAddress(v4.address)
                    val bcast = (try {
                        iface?.interfaceAddresses?.firstOrNull { it.address == v4.address }?.broadcast
                    } catch (_: Throwable) {
                        null
                    }) ?: LIMITED_BROADCAST
                    return CastBindTarget(localAddress = v4.address, broadcastAddress = bcast)
                }
            }
        } catch (_: Throwable) {
            // 忽略无权限或系统异常
        }
        return null
    }

    private companion object {
        val LIMITED_BROADCAST: InetAddress = InetAddress.getByName("255.255.255.255")
    }
}

/**
 * Serves one cast session: periodically broadcasts `BCC1` announce datagrams over UDP
 * and lets devices pull the JPEG over TCP (`BCQ1` request → `BCR1` header + body → 1-byte ACK).
 *
 * [onCount] is invoked on an IO thread with the deduplicated number of devices that acknowledged.
 */
class WifiCastServer(
    private val onCount: (Int) -> Unit,
    private val networkResolver: CastNetworkResolver,
    private val preferredTcpPort: Int = CastProtocol.TCP_PORT,
    private val preferredUdpPort: Int = CastProtocol.UDP_PORT,
    private val drainTimeoutMs: Long = CastProtocol.DRAIN_TIMEOUT_MS,
    private val targetUdpPort: Int = CastProtocol.UDP_PORT
) {
    private val lifecycleMutex = Mutex()
    private val running = AtomicBoolean(false)
    private val random = SecureRandom()
    private val activeSockets = CopyOnWriteArraySet<Socket>()
    private val delivered = ConcurrentHashMap.newKeySet<Long>()

    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null
    private var announceJob: Job? = null
    private var acceptJob: Job? = null

    @Volatile var activeTcpPort: Int = preferredTcpPort
        private set
    @Volatile var activeSessionId: Long = 0L
        private set

    suspend fun start(jpeg: ByteArray, crc: Long) = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            if (running.get()) return@withLock
            if (jpeg.isEmpty() || jpeg.size > CastProtocol.MAX_JPEG_BYTES) {
                throw IllegalArgumentException("image size")
            }
            val target = networkResolver.resolve() ?: throw IllegalStateException("no transport")

            val sid = ((System.currentTimeMillis() and 0xFFFFFFFFL) xor
                (random.nextInt().toLong() and 0xFFFFFFFFL))
                .let { if (it == 0L) 1L else it }
            val crcUint = crc and 0xFFFFFFFFL

            val server = openServerSocket() ?: throw IllegalStateException("listen failed")
            val udp = try {
                openUdpSocket(target.localAddress)
            } catch (e: Throwable) {
                closeQuietly(server)
                throw IllegalStateException("udp failed", e)
            }

            synchronized(delivered) {
                delivered.clear()
                activeSessionId = sid
            }
            activeTcpPort = server.localPort
            serverSocket = server
            udpSocket = udp

            val castScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = castScope
            running.set(true)

            val announcePacket = CastProtocol.buildAnnounce(sid, activeTcpPort, jpeg.size, crcUint)

            acceptJob = castScope.launch {
                while (running.get() && isActive) {
                    val client = try {
                        server.accept()
                    } catch (_: Throwable) {
                        if (running.get() && isActive) {
                            // 瞬时错误（如 fd 耗尽）稍后重试，而不是永久停止接收
                            delay(50)
                            continue
                        }
                        break
                    }
                    if (!running.get()) {
                        closeQuietly(client)
                        break
                    }
                    if (activeSockets.size >= CastProtocol.MAX_CONNECTIONS) {
                        // 记录被拒绝的连接，stop() 时可以一起排空/关闭
                        if (!registerClient(client)) break
                        castScope.launch { sendRejectAndClose(client, 2, castScope) }
                        continue
                    }
                    if (!registerClient(client)) break
                    castScope.launch { handleClient(client, sid, jpeg, crcUint, castScope) }
                }
            }

            announceJob = castScope.launch {
                while (running.get() && isActive) {
                    try {
                        val dgram = DatagramPacket(
                            announcePacket,
                            announcePacket.size,
                            target.broadcastAddress,
                            targetUdpPort
                        )
                        udp.send(dgram)
                    } catch (_: Throwable) {
                        // 下个周期自动重试
                    }
                    delay(CastProtocol.ANNOUNCE_INTERVAL_MS)
                }
            }
        }
    }

    /**
     * Registers an accepted socket for lifecycle management. Re-checks [running] after adding
     * so a concurrent [stop] either sees the socket or lets this thread clean it up itself.
     */
    private fun registerClient(client: Socket): Boolean {
        activeSockets.add(client)
        if (!running.get()) {
            activeSockets.remove(client)
            closeQuietly(client)
            return false
        }
        return true
    }

    private fun openServerSocket(): ServerSocket? {
        if (preferredTcpPort > 0) {
            val preferred = ServerSocket()
            try {
                preferred.reuseAddress = true
                preferred.bind(InetSocketAddress("0.0.0.0", preferredTcpPort))
                return preferred
            } catch (_: Throwable) {
                // 回退到临时端口
                closeQuietly(preferred)
            }
        }
        val fallback = ServerSocket()
        return try {
            fallback.reuseAddress = true
            fallback.bind(InetSocketAddress("0.0.0.0", 0))
            fallback
        } catch (_: Throwable) {
            closeQuietly(fallback)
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
                // 回退到随机源端口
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

    private fun handleClient(
        client: Socket,
        expectedSessionId: Long,
        jpeg: ByteArray,
        crc: Long,
        hostScope: CoroutineScope
    ) {
        try {
            client.soTimeout = CastProtocol.CONNECT_TIMEOUT_MS
            val dis = DataInputStream(client.getInputStream())
            val reqBytes = ByteArray(CastProtocol.REQUEST_BYTES)
            dis.readFully(reqBytes)

            val req = CastProtocol.parseRequest(reqBytes)
            if (req == null) {
                sendRejectAndClose(client, 3, hostScope)
                return
            }
            if (!running.get() || req.sessionId != expectedSessionId) {
                sendRejectAndClose(client, 1, hostScope)
                return
            }

            val out = client.getOutputStream()
            sendWithWatchdog(hostScope, client) {
                out.write(CastProtocol.buildResponseHeader(status = 0, payloadLen = jpeg.size, crc = crc))
                var offset = 0
                while (offset < jpeg.size) {
                    val len = minOf(32768, jpeg.size - offset)
                    out.write(jpeg, offset, len)
                    offset += len
                }
                out.flush()
            }

            client.soTimeout = CastProtocol.ACK_TIMEOUT_MS
            val ack = dis.read()
            if (ack == 0) {
                synchronized(delivered) {
                    // 旧会话残留的处理线程在新会话启动后不得计入新会话
                    if (activeSessionId == expectedSessionId && delivered.add(req.deviceId)) {
                        onCount(delivered.size)
                    }
                }
            }
        } catch (_: Throwable) {
            // 连接异常直接清理
        } finally {
            activeSockets.remove(client)
            closeQuietly(client)
        }
    }

    /**
     * Runs a blocking write while a watchdog coroutine closes [client] after
     * [CastProtocol.SEND_TIMEOUT_MS]; `Socket.setSoTimeout` does not cover writes.
     */
    private fun sendWithWatchdog(hostScope: CoroutineScope, client: Socket, block: () -> Unit) {
        val watchdog = hostScope.launch {
            delay(CastProtocol.SEND_TIMEOUT_MS.toLong())
            closeQuietly(client)
        }
        try {
            block()
        } finally {
            watchdog.cancel()
        }
    }

    private fun sendRejectAndClose(client: Socket, status: Int, hostScope: CoroutineScope) {
        try {
            val out = client.getOutputStream()
            sendWithWatchdog(hostScope, client) {
                out.write(CastProtocol.buildResponseHeader(status = status))
                out.flush()
            }
        } catch (_: Throwable) {
            // 忽略写失败
        } finally {
            activeSockets.remove(client)
            closeQuietly(client)
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO + NonCancellable) {
        lifecycleMutex.withLock {
            if (!running.compareAndSet(true, false)) return@withLock
            announceJob?.cancel()
            announceJob = null
            closeQuietly(udpSocket)
            udpSocket = null
            closeQuietly(serverSocket)
            serverSocket = null
            acceptJob?.cancel()
            acceptJob = null

            val oldScope = scope
            scope = null

            // 给在途下载留出收尾时间；stop 本身不受调用方取消影响，避免泄漏 socket
            if (activeSockets.isNotEmpty() && drainTimeoutMs > 0) {
                val deadline = System.currentTimeMillis() + drainTimeoutMs
                while (activeSockets.isNotEmpty() && System.currentTimeMillis() < deadline) {
                    delay(50)
                }
            }
            for (sock in activeSockets.toList()) {
                closeQuietly(sock)
                activeSockets.remove(sock)
            }
            synchronized(delivered) {
                activeSessionId = 0L
            }
            oldScope?.cancel()
        }
    }

    private fun closeQuietly(closeable: Closeable?) {
        try {
            closeable?.close()
        } catch (_: Throwable) {
        }
    }
}
