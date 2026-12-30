package com.pengtou.badgelite.data.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.LocationManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import com.pengtou.badgelite.data.image.ImageProcessor
import com.pengtou.badgelite.data.storage.LocalWorksRepository
import com.pengtou.badgelite.protocol.BadgeDevice
import com.pengtou.badgelite.protocol.BadgeProtocol
import com.pengtou.badgelite.protocol.BadgeStatus
import com.pengtou.badgelite.protocol.BondRef
import com.pengtou.badgelite.protocol.JpegValidator
import com.pengtou.badgelite.protocol.PictureMeta
import com.pengtou.badgelite.protocol.WofiGifCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Callback contract: callbacks are invoked synchronously on the manager's BLE/IO/worker
 * threads and are NOT guaranteed to run on the main thread. Dispatch is serialized by an
 * internal event lock so callbacks never overlap and a session's terminal
 * `onState(false, reason)` is always its last callback. Listeners must be thread-safe and
 * must not synchronously re-enter [BadgeBleManager] methods (post to the main thread or
 * update a StateFlow instead); doing so can deadlock or reorder events.
 */
interface BadgeBleListener {
    fun onBinding(id: String, name: String)
    fun onDevices(devices: List<BadgeDevice>)
    fun onState(ready: Boolean, message: String)
    fun onStatus(status: BadgeStatus)
    fun onProgress(done: Int, total: Int)
}

class ThumbnailInterruptedException : Exception("已中断图片读取")

enum class DeviceSlotMediaKind { STATIC, GIF_EMBEDDED, GIF_COVER_ONLY }

data class DeviceThumbnailResult(
    val bitmap: Bitmap,
    val mediaKind: DeviceSlotMediaKind = DeviceSlotMediaKind.STATIC,
    val gifBytes: ByteArray? = null
)

data class ReadBenchmarkResult(
    val slot: Int,
    val bytes: Int,
    val elapsedMs: Long,
    val packets: Int,
    val maxPayloadBytes: Int,
    val direct: Boolean,
    val burst: Boolean = false
)

private class ThumbnailBurstUnsupportedException : Exception()

private data class ImageReadResult(
    val data: ByteArray,
    val packets: Int,
    val maxPayloadBytes: Int,
    val burst: Boolean
)

@SuppressLint("MissingPermission")
class BadgeBleManager(
    context: Context,
    private val worksRepo: LocalWorksRepository,
    private val imageProcessor: ImageProcessor,
    private val listener: BadgeBleListener
) {
    companion object {
        private const val TAG = "BadgeBle"
        private const val UPLOAD_BURST_WINDOW = 12
        private const val READ_FAILED_MESSAGE = "蓝牙读取失败，请重新开启吧唧传图并连接"
        private const val WRITE_FAILED_MESSAGE = "蓝牙写入失败，请重新开启吧唧传图并连接"
        private val EXT_CMD_PREFIX = Regex("^[OW]")
        private val CTRL_CHARS = Regex("[\\x00\\r\\n]")
        private val CRC_HEX = Regex("^[0-9a-f]{8}$")
    }

    private enum class BondStatus { BONDED, UNBONDED, BONDING, UNKNOWN }

    private data class StatusLine(val line: String, val status: BadgeStatus)

    private val appContext: Context = context.applicationContext ?: context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Independent of scope so forget()'s clear is never cancelled by close()/onCleared.
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = btManager?.adapter

    // Serializes link publication/teardown, scan lifecycle and retry scheduling.
    // Lock order when nested: eventLock -> linkLock; eventLock -> scanLock -> retryLock.
    // eventLock is held while invoking listener callbacks so session events can be
    // linearized with drop()'s terminal onState(false, reason); linkLock and scanLock are
    // never held across listener callbacks.
    private val eventLock = Any()
    private val linkLock = Any()
    private val scanLock = Any()
    private val retryLock = Any()
    private val trustedLock = Any()
    private val trustedPersistMutex = Mutex()

    private val foundDevices = mutableListOf<BadgeDevice>()
    private val foundBtDevices = mutableMapOf<String, BluetoothDevice>()
    private var scanGeneration: Long = 0
    private var activeScanCallback: ScanCallback? = null
    private var autoScan: Boolean = false
    @Volatile private var scanTimerJob: Job? = null

    @Volatile private var link: Session? = null
    @Volatile private var trusted: BondRef? = null
    private var trustedRevision: Long = 0L // guarded by trustedLock
    private var trustedWriteJob: Job? = null // guarded by trustedLock
    @Volatile private var foreground: Boolean = false
    @Volatile private var manualStop: Boolean = false
    private var btStateReceiverRegistered: Boolean = false

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    clearRetry()
                    stopScan()
                    val s = link
                    if (s != null) drop(s, "蓝牙已关闭", scheduleAutoRetry = false)
                    else publishState(false, "蓝牙已关闭")
                }
                BluetoothAdapter.STATE_ON -> {
                    synchronized(retryLock) { retryDelayMs = 1500L }
                    if (foreground && !manualStop && link == null && trusted != null) {
                        reconnectInternal(requireNotStopped = true)
                    }
                }
            }
        }
    }

    init {
        try {
            ContextCompat.registerReceiver(
                appContext,
                btStateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
            btStateReceiverRegistered = true
        } catch (_: Throwable) {
            btStateReceiverRegistered = false
        }
    }

    private var retryTimerJob: Job? = null
    private var retryDelayMs: Long = 1500L

    private inner class Session(
        val btDevice: BluetoothDevice,
        val device: BadgeDevice,
        val automatic: Boolean
    ) {
        @Volatile var gatt: BluetoothGatt? = null
        @Volatile var authenticated: Boolean = false
        @Volatile var ready: Boolean = false
        val terminated = AtomicBoolean(false)
        val gattClosed = AtomicBoolean(false)
        val busy = AtomicBoolean(false)
        val discovering = AtomicBoolean(false)
        @Volatile var uploading: Boolean = false
        @Volatile var cancelled: Boolean = false
        @Volatile var committing: Boolean = false
        @Volatile var reliableOnly: Boolean = false
        @Volatile var metadata: Boolean = false
        @Volatile var mtu: Int = 23
        @Volatile var received: Int = 0
        @Volatile var total: Int = 0

        var cmdChar: BluetoothGattCharacteristic? = null
        var datChar: BluetoothGattCharacteristic? = null
        var staChar: BluetoothGattCharacteristic? = null

        val attMutex = Mutex()
        @Volatile var pendingServices: CompletableDeferred<List<android.bluetooth.BluetoothGattService>>? = null
        @Volatile var pendingRead: CompletableDeferred<ByteArray>? = null
        @Volatile var pendingWrite: CompletableDeferred<Int>? = null
        @Volatile var pendingDescriptor: CompletableDeferred<Int>? = null
        @Volatile var pendingMtu: CompletableDeferred<Int>? = null

        @Volatile var ackPredicate: ((String) -> Boolean)? = null
        @Volatile var ackDeferred: CompletableDeferred<String>? = null
        @Volatile var thumbDeferred: CompletableDeferred<ByteArray>? = null
        @Volatile var thumbChannel: Channel<ByteArray>? = null

        @Volatile var connectTimeoutJob: Job? = null
        @Volatile var bondReceiver: BroadcastReceiver? = null

        fun failAllPending(reason: String) {
            val err = IllegalStateException(reason)
            pendingServices?.completeExceptionally(err)
            pendingRead?.completeExceptionally(err)
            pendingWrite?.completeExceptionally(err)
            pendingDescriptor?.completeExceptionally(err)
            pendingMtu?.completeExceptionally(err)
            ackDeferred?.completeExceptionally(err)
            thumbDeferred?.completeExceptionally(err)
            thumbChannel?.close(err)
        }
    }

    private fun isActive(s: Session): Boolean = link === s && !s.terminated.get()

    // Linearization point for session events: the liveness check and the callback run
    // under eventLock, the same lock drop() holds while publishing its terminal
    // onState(false, reason). drop() takes eventLock first, then marks the session
    // terminated under linkLock while still holding eventLock, so any racing session
    // event either completes before onState(false) or observes the terminated session
    // and is discarded. No session event can follow onState(false).
    private fun sessionEvent(s: Session, event: () -> Unit): Boolean {
        synchronized(eventLock) {
            if (!isActive(s)) return false
            event()
            return true
        }
    }

    private fun sessionState(s: Session, ready: Boolean, message: String): Boolean =
        sessionEvent(s) { listener.onState(ready, message) }

    private fun sessionStatus(s: Session, status: BadgeStatus): Boolean =
        sessionEvent(s) { listener.onStatus(status) }

    private fun sessionProgress(s: Session, done: Int, total: Int): Boolean =
        sessionEvent(s) { listener.onProgress(done, total) }

    private fun publishState(ready: Boolean, message: String) {
        synchronized(eventLock) { listener.onState(ready, message) }
    }

    private fun publishDevices(devices: List<BadgeDevice>) {
        synchronized(eventLock) { listener.onDevices(devices) }
    }

    private fun announceBindingLocked() {
        val ref = trusted
        listener.onBinding(ref?.id.orEmpty(), ref?.name.orEmpty())
    }

    private fun announceBinding() {
        synchronized(eventLock) { announceBindingLocked() }
    }

    // All trusted-state mutations go through trustedLock + trustedRevision. Persistence
    // writes are serialized by trustedPersistMutex and skip themselves if a newer mutation
    // already owns the state; writes run on persistScope under NonCancellable so forget()
    // survives close()/scope cancellation.
    private fun setTrusted(value: BondRef?) {
        synchronized(trustedLock) {
            trusted = value
            val revision = ++trustedRevision
            trustedWriteJob = persistScope.launch { persistTrustedRevision(revision, value) }
        }
    }

    private fun bindTrustedForSession(s: Session, ref: BondRef): Boolean {
        synchronized(trustedLock) {
            if (!isActive(s)) return false
            trusted = ref
            val revision = ++trustedRevision
            trustedWriteJob = persistScope.launch { persistTrustedRevision(revision, ref) }
            return true
        }
    }

    private suspend fun persistTrustedRevision(revision: Long, value: BondRef?) {
        trustedPersistMutex.withLock {
            var current = false
            synchronized(trustedLock) {
                if (trustedRevision == revision) current = true
            }
            if (!current) return@withLock
            withContext(NonCancellable) {
                try {
                    worksRepo.saveTrustedDevice(value)
                } catch (e: Throwable) {
                    Log.w(TAG, "保存绑定设备失败", e)
                }
            }
        }
    }

    private fun closeGatt(s: Session, gatt: BluetoothGatt?) {
        if (gatt == null) return
        if (!s.gattClosed.compareAndSet(false, true)) return
        try { gatt.disconnect() } catch (_: Throwable) {}
        try { gatt.close() } catch (_: Throwable) {}
    }

    suspend fun initTrusted() {
        // Wait for any pending in-memory mutation write so the disk snapshot is not stale.
        val startRevision: Long
        val pendingWrite: Job?
        synchronized(trustedLock) {
            startRevision = trustedRevision
            pendingWrite = trustedWriteJob
        }
        pendingWrite?.join()
        val stored = worksRepo.readTrustedDevice()
        val applied = synchronized(trustedLock) {
            if (trustedRevision != startRevision) {
                false
            } else {
                trusted = stored
                true
            }
        }
        if (!applied) return
        announceBinding()
        if (foreground && !manualStop && link == null && scanTimerJob == null && trusted != null) {
            reconnectInternal(requireNotStopped = true)
        }
    }

    fun isReady(): Boolean = link?.ready == true
    fun isBusy(): Boolean = link?.busy?.get() == true
    fun boundId(): String = trusted?.id.orEmpty()

    fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun isLocationEnabledIfNeeded(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return true
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun queryBond(id: String): BondStatus {
        if (!hasBlePermissions()) return BondStatus.UNKNOWN
        val bt = adapter ?: return BondStatus.UNKNOWN
        if (!bt.isEnabled) return BondStatus.UNKNOWN
        return try {
            when (bt.getRemoteDevice(id).bondState) {
                BluetoothDevice.BOND_BONDED -> BondStatus.BONDED
                BluetoothDevice.BOND_NONE -> BondStatus.UNBONDED
                BluetoothDevice.BOND_BONDING -> BondStatus.BONDING
                else -> BondStatus.UNKNOWN
            }
        } catch (_: Throwable) {
            BondStatus.UNKNOWN
        }
    }

    private fun isBonded(id: String): Boolean = queryBond(id) == BondStatus.BONDED

    private fun clearRetry() {
        synchronized(retryLock) {
            retryTimerJob?.cancel()
            retryTimerJob = null
        }
    }

    fun setForeground(active: Boolean) {
        foreground = active
        if (!active) {
            clearRetry()
            stopScan()
            val s = link
            if (s != null && s.automatic && !s.ready) drop(s, "重连已暂停")
            return
        }
        announceBinding()
        if (!manualStop && link == null && scanTimerJob == null && trusted != null) {
            reconnectInternal(requireNotStopped = true)
        }
    }

    private fun scheduleRetry() {
        synchronized(retryLock) {
            if (!foreground || trusted == null || manualStop || link != null || scanTimerJob != null || retryTimerJob != null) return
            val delayMs = retryDelayMs
            retryDelayMs = minOf(retryDelayMs * 2, 30000L)
            val job = scope.launch(start = CoroutineStart.LAZY) {
                delay(delayMs)
                val self = coroutineContext[Job]
                synchronized(retryLock) {
                    if (retryTimerJob === self) retryTimerJob = null
                }
                if (isActive && !manualStop) retryReconnect()
            }
            retryTimerJob = job
            job.start()
        }
    }

    private fun findConnectedGattDevice(id: String): BluetoothDevice? {
        if (!hasBlePermissions()) return null
        return try {
            btManager?.getConnectedDevices(BluetoothProfile.GATT)
                ?.firstOrNull { it.address.equals(id, ignoreCase = true) }
        } catch (_: Throwable) {
            null
        }
    }

    fun reconnect() {
        synchronized(retryLock) { retryDelayMs = 1500L }
        val stale = link
        if (stale != null) {
            if (stale.ready) return
            drop(stale, "正在重新连接…", scheduleAutoRetry = false)
        }
        reconnectInternal(requireNotStopped = false)
    }

    private fun retryReconnect() {
        reconnectInternal(requireNotStopped = true)
    }

    private fun reconnectInternal(requireNotStopped: Boolean) {
        var failed = false
        var directRef: BondRef? = null
        synchronized(scanLock) {
            val ref = trusted ?: return
            if (!foreground || link != null) return
            if (requireNotStopped && manualStop) return
            manualStop = false
            clearRetry()
            stopScanLocked(null, cancelTimer = true)
            if (!hasBlePermissions() || adapter?.isEnabled != true || !isBonded(ref.id)) {
                failed = true
            } else {
                directRef = ref
            }
        }
        if (failed) {
            publishState(false, "请检查蓝牙、附近设备权限与系统配对；配对已失效时请重新绑定")
            scheduleRetry()
            return
        }
        val ref = directRef ?: return
        val btDev = findConnectedGattDevice(ref.id) ?: try {
            adapter?.getRemoteDevice(ref.id.uppercase(Locale.ROOT))
        } catch (_: Throwable) {
            null
        }
        if (btDev != null) {
            open(btDev, BadgeDevice(id = ref.id, name = ref.name, rssi = 0), automatic = true)
        } else {
            beginScan(auto = true)
        }
    }

    fun forget() {
        disconnect()
        setTrusted(null)
        synchronized(scanLock) {
            foundDevices.clear()
            foundBtDevices.clear()
        }
        synchronized(eventLock) {
            listener.onDevices(emptyList())
            announceBindingLocked()
            listener.onState(false, "已忘记此设备，请在系统蓝牙设置和吧唧端分别解除配对")
        }
    }

    fun scan() {
        var start = false
        synchronized(scanLock) {
            if (link != null) return
            clearRetry()
            manualStop = true
            start = true
        }
        if (start) beginScan(auto = false)
    }

    private fun beginScan(auto: Boolean) {
        var needRetry = false
        synchronized(eventLock) {
            var failure: String? = null
            var scanMessage: String? = null
            var clearDevices = false
            synchronized(scanLock) {
                if (auto && (!foreground || manualStop || trusted == null)) return
                stopScanLocked(null, cancelTimer = true)
                foundDevices.clear()
                foundBtDevices.clear()
                clearDevices = true

                val bt = adapter
                if (!hasBlePermissions() || bt == null || !bt.isEnabled) {
                    failure = "扫描失败，请打开蓝牙并允许蓝牙权限"
                } else if (!isLocationEnabledIfNeeded()) {
                    failure = "扫描失败，请打开定位服务与蓝牙权限"
                } else {
                    val scanner = bt.bluetoothLeScanner
                    if (scanner == null) {
                        failure = "扫描失败，请打开蓝牙并允许蓝牙权限"
                    } else {
                        val gen = ++scanGeneration
                        autoScan = auto
                        val callback = object : ScanCallback() {
                            override fun onScanResult(callbackType: Int, result: ScanResult) {
                                handleScanResult(gen, result)
                            }

                            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                                results.forEach { handleScanResult(gen, it) }
                            }

                            override fun onScanFailed(errorCode: Int) {
                                val stopped = synchronized(scanLock) { stopScanLocked(gen, cancelTimer = true) }
                                if (!stopped) return
                                publishState(false, "扫描失败，请打开蓝牙并允许蓝牙权限")
                                if (auto) scheduleRetry()
                            }
                        }
                        activeScanCallback = callback
                        val timerJob = scope.launch(start = CoroutineStart.LAZY) {
                            delay(12000L)
                            onScanTimeout(gen, auto)
                        }
                        scanTimerJob = timerJob

                        try {
                            val filters = listOf(
                                ScanFilter.Builder().setServiceUuid(ParcelUuid(BadgeProtocol.MSPX_UUID)).build(),
                                ScanFilter.Builder().setServiceUuid(ParcelUuid(BadgeProtocol.MUSE_UUID)).build()
                            )
                            val settings = ScanSettings.Builder()
                                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                                .build()
                            scanner.startScan(filters, settings, callback)
                            scanMessage = if (auto) "正在寻找已绑定的吧唧…" else "正在搜索附近的吧唧…"
                            timerJob.start()
                        } catch (_: Throwable) {
                            stopScanLocked(gen, cancelTimer = true)
                            failure = "扫描失败，请打开蓝牙并允许蓝牙权限"
                        }
                    }
                }
            }
            if (clearDevices) listener.onDevices(emptyList())
            val error = failure
            if (error != null) {
                listener.onState(false, error)
                if (auto) needRetry = true
            } else {
                val message = scanMessage
                if (message != null) listener.onState(false, message)
            }
        }
        if (needRetry) scheduleRetry()
    }

    private fun onScanTimeout(gen: Long, auto: Boolean) {
        val stopped = synchronized(scanLock) { stopScanLocked(gen, cancelTimer = false) }
        if (!stopped) return
        if (auto) {
            publishState(false, "已绑定的吧唧不在附近，稍后自动重试")
            scheduleRetry()
        } else {
            val hasAny = synchronized(scanLock) { foundDevices.isNotEmpty() }
            publishState(false, if (hasAny) "请选择要连接的吧唧" else "未发现吧唧，请开启设备蓝牙广播后重试")
        }
    }

    private fun handleScanResult(gen: Long, result: ScanResult) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !result.isConnectable) return
        val btDev = try { result.device } catch (_: Throwable) { null } ?: return
        val id = try { btDev.address } catch (_: Throwable) { null } ?: return
        var autoRef: BondRef? = null
        var snapshot: List<BadgeDevice>? = null
        synchronized(scanLock) {
            if (gen != scanGeneration || activeScanCallback == null) return
            if (autoScan) {
                val ref = trusted
                if (!foreground || manualStop || ref == null || !ref.id.equals(id, ignoreCase = true)) return
                autoRef = ref
            } else {
                foundBtDevices[id] = btDev
                val rawName = result.scanRecord?.deviceName ?: try { btDev.name } catch (_: Throwable) { null }
                val idx = foundDevices.indexOfFirst { it.id == id }
                val name = rawName?.takeIf { it.isNotBlank() } ?: if (idx >= 0) foundDevices[idx].name else "吧唧候选设备"
                val item = BadgeDevice(id = id, name = name, rssi = result.rssi)
                if (idx < 0) foundDevices.add(item) else foundDevices[idx] = item
                snapshot = foundDevices.toList()
            }
        }
        val ref = autoRef
        if (ref != null) {
            if (!foreground || manualStop || !isBonded(id)) return
            val known = BadgeDevice(id = ref.id, name = ref.name, rssi = result.rssi)
            if (stopScanInternal(gen)) open(btDev, known, automatic = true)
            return
        }
        val devices = snapshot ?: return
        publishDevices(devices)
    }

    private fun stopScanLocked(expectedGen: Long?, cancelTimer: Boolean): Boolean {
        if (expectedGen != null && expectedGen != scanGeneration) return false
        scanGeneration++
        if (cancelTimer) scanTimerJob?.cancel()
        scanTimerJob = null
        val cb = activeScanCallback
        activeScanCallback = null
        autoScan = false
        if (cb != null && hasBlePermissions()) {
            try { adapter?.bluetoothLeScanner?.stopScan(cb) } catch (_: Throwable) {}
        }
        return true
    }

    private fun stopScanInternal(expectedGen: Long): Boolean =
        synchronized(scanLock) { stopScanLocked(expectedGen, cancelTimer = true) }

    fun stopScan() {
        synchronized(scanLock) { stopScanLocked(null, cancelTimer = true) }
    }

    fun connect(id: String) {
        if (link != null) return
        val (chosen, btDev) = synchronized(scanLock) {
            foundDevices.firstOrNull { it.id == id } to foundBtDevices[id]
        }
        if (chosen == null || btDev == null) {
            publishState(false, "请先扫描并选择附近的吧唧")
            return
        }
        val ref = trusted
        if (ref != null && !ref.id.equals(id, ignoreCase = true)) {
            publishState(false, "请先忘记原来的吧唧，再绑定另一台")
            announceBinding()
            return
        }
        clearRetry()
        stopScan()
        open(btDev, chosen, automatic = false)
    }

    private fun open(btDevice: BluetoothDevice, device: BadgeDevice, automatic: Boolean) {
        if (link != null) return
        if (automatic && (!foreground || manualStop || !boundId().equals(device.id, ignoreCase = true) || !isBonded(device.id))) {
            if (foreground && !manualStop) scheduleRetry()
            return
        }
        if (!hasBlePermissions()) {
            publishState(false, "无法连接，请检查蓝牙权限和设备状态")
            return
        }

        val s = Session(btDevice, device, automatic)
        s.connectTimeoutJob = scope.launch(start = CoroutineStart.LAZY) {
            delay(if (automatic) 12000L else 90000L)
            drop(s, "连接或配对超时，请重新连接")
        }

        val bondReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                try {
                    if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                    val dev = bondDeviceExtra(intent) ?: return
                    if (!isActive(s) || !dev.address.equals(s.device.id, ignoreCase = true)) return
                    val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                    val prev = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
                    if (state == BluetoothDevice.BOND_NONE && prev == BluetoothDevice.BOND_BONDING) {
                        manualStop = true
                        drop(s, "系统未完成配对，请核对两端数字并分别确认")
                    }
                } catch (_: Throwable) {
                    // 权限可能在配对过程中被回收，忽略该广播
                }
            }
        }
        try {
            ContextCompat.registerReceiver(
                appContext,
                bondReceiver,
                IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
            s.bondReceiver = bondReceiver
        } catch (_: Throwable) {
            s.bondReceiver = null
        }

        val gattCallback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (!isActive(s)) return
                if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    drop(s, "蓝牙连接已断开")
                } else if (newState == BluetoothProfile.STATE_CONNECTED && s.discovering.compareAndSet(false, true)) {
                    synchronized(linkLock) {
                        if (s.terminated.get()) return
                        if (s.gatt == null) s.gatt = gatt
                    }
                    scope.launch { prepare(s, gatt) }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (!isActive(s)) return
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    s.pendingServices?.complete(gatt.services)
                } else {
                    s.pendingServices?.completeExceptionally(IllegalStateException("服务发现失败"))
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                if (!isActive(s)) return
                if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) s.mtu = mtu
                s.pendingMtu?.complete(s.mtu)
            }

            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                if (!isActive(s)) return
                s.pendingDescriptor?.complete(status)
            }

            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                if (!isActive(s)) return
                s.pendingWrite?.complete(status)
            }

            @Deprecated("Deprecated in API 33")
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && isActive(s)) {
                    val bytes = characteristic.value?.copyOf() ?: ByteArray(0)
                    handleRead(s, status, bytes)
                }
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                if (isActive(s)) handleRead(s, status, value.copyOf())
            }

            @Deprecated("Deprecated in API 33")
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && isActive(s)) {
                    val bytes = characteristic.value?.copyOf() ?: ByteArray(0)
                    handleNotification(s, characteristic, bytes)
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                if (isActive(s)) handleNotification(s, characteristic, value.copyOf())
            }
        }

        synchronized(linkLock) {
            if (link != null) {
                s.terminated.set(true)
                s.connectTimeoutJob?.cancel()
                s.bondReceiver?.let { try { appContext.unregisterReceiver(it) } catch (_: Throwable) {} }
                s.bondReceiver = null
                return
            }
            link = s
        }
        if (!sessionState(s, false, "正在连接吧唧…")) return
        if (s.terminated.get()) return
        try {
            s.connectTimeoutJob?.start()
            val gatt = btDevice.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                drop(s, "无法建立蓝牙连接")
                return
            }
            val closedEarly = synchronized(linkLock) {
                if (s.terminated.get()) {
                    true
                } else {
                    if (s.gatt == null) s.gatt = gatt
                    false
                }
            }
            if (closedEarly) closeGatt(s, gatt)
        } catch (_: Throwable) {
            drop(s, "无法连接，请检查蓝牙权限和设备状态")
        }
    }

    @Suppress("DEPRECATION")
    private fun bondDeviceExtra(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    private fun handleRead(s: Session, status: Int, value: ByteArray) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            s.pendingRead?.complete(value)
        } else {
            s.pendingRead?.completeExceptionally(IllegalStateException(READ_FAILED_MESSAGE))
        }
    }

    private fun handleNotification(s: Session, ch: BluetoothGattCharacteristic, bytes: ByteArray) {
        if (ch.uuid != BadgeProtocol.STA_UUID) return
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) == 0x54) {
            val ch = s.thumbChannel
            if (ch != null) {
                ch.trySend(bytes)
            } else {
                s.thumbDeferred?.complete(bytes)
            }
            return
        }
        val line = String(bytes, Charsets.UTF_8).trim()
        if (line.startsWith("P ") && s.uploading) {
            val counts = line.substring(2).split('/')
            val done = counts.getOrNull(0)?.toIntOrNull() ?: -1
            val tot = counts.getOrNull(1)?.toIntOrNull() ?: -1
            if (tot == s.total && done > s.received && done <= s.total) {
                s.received = done
                sessionProgress(s, done, s.total)
            }
            return
        }
        if (line.startsWith("OK ") || line.startsWith("ERR ")) {
            val pred = s.ackPredicate
            if (pred == null || pred(line)) {
                s.ackDeferred?.complete(line)
            }
        }
    }

    private suspend fun ensureBonded(s: Session) {
        when (queryBond(s.device.id)) {
            BondStatus.BONDED -> return
            BondStatus.UNKNOWN -> {
                drop(s, "蓝牙连接已断开")
                return
            }
            BondStatus.UNBONDED, BondStatus.BONDING -> Unit
        }
        if (s.automatic || !isActive(s)) throw IllegalStateException("系统未配对")
        if (!sessionState(s, false, "请核对两端数字，一致时在吧唧和手机分别确认")) {
            throw IllegalStateException("蓝牙连接已断开")
        }
        delay(900L)
        if (!isActive(s)) return
        when (queryBond(s.device.id)) {
            BondStatus.BONDED -> return
            BondStatus.UNKNOWN -> {
                drop(s, "蓝牙连接已断开")
                return
            }
            BondStatus.UNBONDED, BondStatus.BONDING -> Unit
        }
        val rawBond = try {
            s.btDevice.bondState
        } catch (_: Throwable) {
            null
        }
        when (rawBond) {
            BluetoothDevice.BOND_NONE -> {
                val started = try {
                    s.btDevice.createBond()
                } catch (_: Throwable) {
                    drop(s, "蓝牙连接已断开")
                    return
                }
                if (!started) {
                    when (queryBond(s.device.id)) {
                        BondStatus.BONDED -> return
                        BondStatus.UNBONDED -> throw IllegalStateException("配对未完成")
                        BondStatus.UNKNOWN -> {
                            drop(s, "蓝牙连接已断开")
                            return
                        }
                        BondStatus.BONDING -> Unit
                    }
                }
            }
            BluetoothDevice.BOND_BONDED -> return
            BluetoothDevice.BOND_BONDING -> Unit
            else -> {
                drop(s, "蓝牙连接已断开")
                return
            }
        }
        while (isActive(s)) {
            when (queryBond(s.device.id)) {
                BondStatus.BONDED -> return
                BondStatus.UNKNOWN -> {
                    drop(s, "蓝牙连接已断开")
                    return
                }
                BondStatus.UNBONDED, BondStatus.BONDING -> delay(300L)
            }
        }
    }

    private suspend fun prepare(s: Session, gatt: BluetoothGatt) {
        try {
            if (!sessionState(s, false, "正在识别传图服务…")) return
            if (!isActive(s)) return
            val svcDef = CompletableDeferred<List<android.bluetooth.BluetoothGattService>>()
            s.pendingServices = svcDef
            if (!gatt.discoverServices()) {
                drop(s, "发现蓝牙服务失败")
                return
            }
            val services = try {
                withTimeoutOrNull(10000L) { svcDef.await() }
            } finally {
                s.pendingServices = null
            }
            if (!isActive(s)) return
            if (services == null) {
                drop(s, "配对或服务初始化失败，请在吧唧上开启绑定后重试")
                return
            }

            val svc = services.firstOrNull { it.uuid == BadgeProtocol.MSPX_UUID }
            if (svc == null) {
                drop(s, "未发现 MSPX 服务，请确认吧唧固件版本")
                return
            }
            s.cmdChar = svc.getCharacteristic(BadgeProtocol.CMD_UUID)
            s.datChar = svc.getCharacteristic(BadgeProtocol.DAT_UUID)
            s.staChar = svc.getCharacteristic(BadgeProtocol.STA_UUID)
            if (s.cmdChar == null || s.datChar == null || s.staChar == null) {
                drop(s, "吧唧传图服务不完整")
                return
            }

            ensureBonded(s)
            if (!isActive(s)) return
            when (queryBond(s.device.id)) {
                BondStatus.BONDED -> Unit
                BondStatus.UNBONDED, BondStatus.BONDING -> {
                    drop(s, "请完成蓝牙配对")
                    return
                }
                BondStatus.UNKNOWN -> {
                    drop(s, "蓝牙连接已断开")
                    return
                }
            }

            if (!sessionState(s, false, "正在验证安全连接…")) return
            s.attMutex.withLock {
                try {
                    val mtuDef = CompletableDeferred<Int>()
                    s.pendingMtu = mtuDef
                    if (gatt.requestMtu(256)) {
                        withTimeoutOrNull(550L) { mtuDef.await() }
                    }
                } finally {
                    s.pendingMtu = null
                }
            }
            if (!isActive(s)) return

            var subscribed = false
            var verified = false
            var bondUnavailable = false
            for (attempt in 0 until 20) {
                if (!isActive(s)) break
                when (queryBond(s.device.id)) {
                    BondStatus.BONDED -> Unit
                    BondStatus.UNKNOWN -> {
                        bondUnavailable = true
                        break
                    }
                    BondStatus.UNBONDED, BondStatus.BONDING -> break
                }
                var parsed: BadgeStatus? = null
                var parseFailure: String? = null
                try {
                    if (!subscribed) {
                        enableStaNotification(s, gatt)
                        subscribed = true
                    }
                    if (!isActive(s)) return
                    val bytes = readStaBytes(s, 7000L)
                    if (!isActive(s)) return
                    val line = String(bytes, Charsets.UTF_8).trim()
                    if (line.startsWith("ST ") && BadgeProtocol.numberField(line, "auth") == 1) {
                        when (queryBond(s.device.id)) {
                            BondStatus.BONDED -> {
                                try {
                                    parsed = BadgeProtocol.parseStatus(line)
                                } catch (e: IllegalArgumentException) {
                                    parseFailure = e.message?.takeIf { it.isNotBlank() } ?: "设备状态格式不兼容"
                                }
                            }
                            BondStatus.UNKNOWN -> bondUnavailable = true
                            BondStatus.UNBONDED, BondStatus.BONDING -> Unit
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // 固件可能仍在完成加密协商
                }
                if (!isActive(s)) return
                if (parseFailure != null) {
                    drop(s, parseFailure)
                    return
                }
                if (bondUnavailable) break
                val status = parsed
                if (status != null) {
                    s.authenticated = true
                    if (!s.automatic) {
                        val ref = BondRef(id = s.device.id, name = s.device.name)
                        if (!bindTrustedForSession(s, ref)) return
                    }
                    if (!isActive(s)) return
                    val delivered = sessionEvent(s) {
                        s.metadata = status.metadata
                        announceBindingLocked()
                        listener.onStatus(status)
                    }
                    if (!delivered) return
                    verified = true
                    break
                }
                delay(400L)
            }
            if (!isActive(s)) return
            if (!verified) {
                if (bondUnavailable) {
                    drop(s, "蓝牙连接已断开")
                    return
                }
                manualStop = true
                drop(s, "安全认证失败，请核对固件、配对码及绑定状态")
                return
            }
            s.connectTimeoutJob?.cancel()
            synchronized(retryLock) { retryDelayMs = 1500L }
            markReady(s)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            drop(s, "配对或服务初始化失败，请在吧唧上开启绑定后重试")
        }
    }

    private fun markReady(s: Session) {
        synchronized(linkLock) {
            if (link !== s || s.terminated.get()) return
            manualStop = false
            s.ready = true
        }
        sessionState(s, true, "已连接")
    }

    @Suppress("DEPRECATION")
    private suspend fun enableStaNotification(s: Session, gatt: BluetoothGatt) {
        if (!isActive(s)) throw IllegalStateException("蓝牙连接已断开")
        val sta = s.staChar ?: throw IllegalStateException("设备未连接")
        if (!gatt.setCharacteristicNotification(sta, true)) {
            throw IllegalStateException("开启通知失败")
        }
        val cccd = sta.getDescriptor(BadgeProtocol.CCCD_UUID) ?: throw IllegalStateException("未找到通知描述符")
        s.attMutex.withLock {
            val def = CompletableDeferred<Int>()
            s.pendingDescriptor = def
            try {
                if (!isActive(s)) throw IllegalStateException("蓝牙连接已断开")
                val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
                } else {
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    gatt.writeDescriptor(cccd)
                }
                if (!ok) throw IllegalStateException("写入 CCCD 失败")
                val status = withTimeoutOrNull(5000L) { def.await() }
                if (status == null) {
                    drop(s, "设备响应超时，请重新连接")
                    throw IllegalStateException("等待吧唧响应超时，请重新连接")
                }
                if (status != BluetoothGatt.GATT_SUCCESS) throw IllegalStateException("CCCD 状态异常")
            } finally {
                s.pendingDescriptor = null
            }
        }
    }

    private fun drop(s: Session, reason: String, scheduleAutoRetry: Boolean = true) {
        var gatt: BluetoothGatt? = null
        var receiver: BroadcastReceiver? = null
        synchronized(eventLock) {
            synchronized(linkLock) {
                if (!s.terminated.compareAndSet(false, true)) return
                if (link === s) link = null
                s.ready = false
                s.authenticated = false
                gatt = s.gatt
                s.gatt = null
                receiver = s.bondReceiver
                s.bondReceiver = null
            }
            // Terminal event is emitted under eventLock immediately after termination:
            // sessionEvent() checks isActive() under this same lock, so no session event
            // can be published after this onState(false, reason).
            listener.onState(false, reason)
        }
        s.connectTimeoutJob?.cancel()
        s.failAllPending(reason)
        if (receiver != null) {
            try { appContext.unregisterReceiver(receiver) } catch (_: Throwable) {}
        }
        closeGatt(s, gatt)
        if (scheduleAutoRetry) scheduleRetry()
    }

    fun disconnect() {
        manualStop = true
        clearRetry()
        stopScan()
        val s = link
        if (s != null) drop(s, "已断开", scheduleAutoRetry = false)
        else publishState(false, "未连接")
    }

    fun close() {
        manualStop = true
        clearRetry()
        stopScan()
        if (btStateReceiverRegistered) {
            btStateReceiverRegistered = false
            try { appContext.unregisterReceiver(btStateReceiver) } catch (_: Throwable) {}
        }
        val s = link
        if (s != null) drop(s, "已断开", scheduleAutoRetry = false)
        scope.cancel()
    }

    private fun reserve(): Session {
        val s = link
        if (s == null || !s.ready || s.terminated.get()) throw IllegalStateException("请先连接吧唧")
        if (!s.authenticated || !s.device.id.equals(boundId(), ignoreCase = true)) {
            manualStop = true
            drop(s, "安全连接失效，请重新绑定")
            throw IllegalStateException("安全连接失效")
        }
        when (queryBond(s.device.id)) {
            BondStatus.BONDED -> Unit
            BondStatus.UNBONDED -> {
                manualStop = true
                drop(s, "安全连接失效，请重新绑定")
                throw IllegalStateException("安全连接失效")
            }
            BondStatus.UNKNOWN, BondStatus.BONDING -> {
                drop(s, "蓝牙连接已断开")
                throw IllegalStateException("蓝牙连接已断开")
            }
        }
        if (!s.busy.compareAndSet(false, true)) throw IllegalStateException("设备正忙，请稍后再试")
        if (!isActive(s)) {
            s.busy.set(false)
            throw IllegalStateException("请先连接吧唧")
        }
        return s
    }

    private suspend fun readStaBytes(s: Session, timeoutMs: Long): ByteArray {
        val sta = s.staChar ?: throw IllegalStateException("设备未连接")
        return s.attMutex.withLock {
            val def = CompletableDeferred<ByteArray>()
            s.pendingRead = def
            try {
                if (!isActive(s)) throw IllegalStateException("蓝牙连接已断开")
                val gatt = s.gatt ?: throw IllegalStateException("设备未连接")
                if (!gatt.readCharacteristic(sta)) throw IllegalStateException("读取特征失败")
                val bytes = withTimeoutOrNull(timeoutMs) { def.await() }
                if (bytes == null) {
                    drop(s, "设备响应超时，请重新连接")
                    throw IllegalStateException("等待吧唧响应超时，请重新连接")
                }
                bytes
            } finally {
                s.pendingRead = null
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun writeCharBytes(
        s: Session,
        ch: BluetoothGattCharacteristic,
        data: ByteArray,
        writeType: Int,
        timeoutMs: Long,
        dropOnFailure: Boolean = true
    ) {
        if (!isActive(s) || !s.authenticated || !s.ready) throw IllegalStateException("安全连接不可用")
        s.attMutex.withLock {
            val def = CompletableDeferred<Int>()
            s.pendingWrite = def
            try {
                if (!isActive(s) || !s.authenticated || !s.ready) throw IllegalStateException("安全连接不可用")
                val gatt = s.gatt ?: throw IllegalStateException("设备未连接")
                val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(ch, data, writeType) == BluetoothGatt.GATT_SUCCESS
                } else {
                    ch.writeType = writeType
                    ch.value = data
                    gatt.writeCharacteristic(ch)
                }
                if (!started) throw IllegalStateException("蓝牙写入启动失败")
                val status = withTimeoutOrNull(timeoutMs) { def.await() }
                if (status == null) {
                    drop(s, "设备响应超时，请重新连接")
                    throw IllegalStateException("等待吧唧响应超时，请重新连接")
                }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    if (dropOnFailure) drop(s, WRITE_FAILED_MESSAGE)
                    throw IllegalStateException(WRITE_FAILED_MESSAGE)
                }
            } finally {
                s.pendingWrite = null
            }
        }
    }

    private suspend fun readStatusLine(s: Session): StatusLine {
        val bytes = try {
            readStaBytes(s, 8000L)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (isActive(s) && e.message == READ_FAILED_MESSAGE) drop(s, READ_FAILED_MESSAGE)
            throw e
        }
        if (!isActive(s)) throw IllegalStateException("设备已断开")
        val line = String(bytes, Charsets.UTF_8).trim()
        if (!line.startsWith("ST ")) throw IllegalStateException("设备状态格式不兼容")
        if (BadgeProtocol.numberField(line, "auth") != 1) {
            manualStop = true
            drop(s, "设备未授权，已断开")
            throw IllegalStateException("设备未授权")
        }
        val status = BadgeProtocol.parseStatus(line)
        s.metadata = status.metadata
        if (!sessionStatus(s, status)) throw IllegalStateException("蓝牙已断开")
        return StatusLine(line, status)
    }

    suspend fun refresh(): BadgeStatus {
        val s = reserve()
        return try {
            readStatusLine(s).status
        } finally {
            s.busy.set(false)
        }
    }

    private suspend fun request(s: Session, cmd: String, expected: String, prefix: Boolean = false): String {
        val cmdChar = s.cmdChar ?: throw IllegalStateException("设备未连接")
        if (!isActive(s)) throw IllegalStateException("设备未连接")
        val timeoutMs = if (cmd == "C" || cmd.startsWith("D")) 35000L else 9000L
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        val reply = CompletableDeferred<String>()
        s.ackPredicate = { line ->
            (if (prefix) line.startsWith(expected) else line == expected) || line.startsWith("ERR ")
        }
        s.ackDeferred = reply
        return try {
            writeCharBytes(s, cmdChar, cmd.toByteArray(Charsets.UTF_8), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT, timeoutMs)
            val remainingNs = deadlineNs - System.nanoTime()
            if (remainingNs <= 0L) {
                drop(s, "设备响应超时，请重新连接")
                throw IllegalStateException("等待吧唧响应超时，请重新连接")
            }
            val line = withTimeoutOrNull((remainingNs + 999_999L) / 1_000_000L) { reply.await() }
            if (line == null) {
                drop(s, "设备响应超时，请重新连接")
                throw IllegalStateException("等待吧唧响应超时，请重新连接")
            }
            if (line == "ERR unknown") throw IllegalStateException("当前固件不支持该指令")
            if (line.startsWith("ERR ")) throw IllegalStateException("吧唧拒绝操作：${line.drop(4).take(44)}")
            line
        } finally {
            s.ackPredicate = null
            s.ackDeferred = null
        }
    }

    suspend fun command(cmd: String): String {
        val s = reserve()
        return try {
            if (cmd == "?") readStatusLine(s).line
            else {
                val reply = request(s, cmd, BadgeProtocol.expectedAck(cmd))
                val after = readStatusLine(s).status
                if (cmd.startsWith("S")) {
                    BadgeProtocol.verifySelectedSlot(after.slot, cmd.substring(1).toInt())
                }
                reply
            }
        } finally {
            s.busy.set(false)
        }
    }

    suspend fun extension(cmd: String, prefix: String): String {
        if (!EXT_CMD_PREFIX.containsMatchIn(cmd) || CTRL_CHARS.containsMatchIn(cmd) || !prefix.startsWith("OK ")) {
            throw IllegalArgumentException("扩展指令无效")
        }
        val s = reserve()
        return try {
            if (cmd.toByteArray(Charsets.UTF_8).size > minOf(s.mtu - 3, 191)) {
                throw IllegalArgumentException("指令过长，请缩短内容")
            }
            try {
                request(s, cmd, prefix, prefix = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                throw IllegalStateException("设备未确认扩展指令，请检查连接或设置")
            }
        } finally {
            s.busy.set(false)
        }
    }

    suspend fun info(slot: Int): PictureMeta {
        if (slot !in 1..24) throw IllegalArgumentException("图片位置无效")
        val s = reserve()
        return try {
            if (!s.metadata) throw IllegalStateException("当前固件不支持图片名称")
            val line = request(s, "I$slot", "OK info ", prefix = true)
            BadgeProtocol.parseInfo(line, slot)
        } finally {
            s.busy.set(false)
        }
    }

    suspend fun rename(meta: PictureMeta, name: String) {
        if (meta.slot !in 1..24 || !CRC_HEX.matches(meta.crc)) {
            throw IllegalArgumentException("请重新读取设备图片信息")
        }
        val cmd = "N${meta.slot},${meta.crc},${BadgeProtocol.nameToHex(name.trim())}"
        val s = reserve()
        try {
            if (!s.metadata) throw IllegalStateException("当前固件不支持图片名称")
            if (cmd.length > s.mtu - 3 || cmd.length > 512) {
                throw IllegalStateException("蓝牙包长不足，请缩短名称或重新连接")
            }
            request(s, cmd, "OK name ${meta.slot}")
        } finally {
            s.busy.set(false)
        }
    }

    private suspend fun thumbnailPacket(s: Session, slot: Int, offset: Int, direct: Boolean, mini: Boolean): ByteArray {
        val cmdChar = s.cmdChar ?: throw IllegalStateException("蓝牙已断开")
        if (!isActive(s)) throw IllegalStateException("蓝牙已断开")
        if (direct && s.staChar != null) {
            val query = "${if (mini) 'U' else 'Q'}$slot,$offset".toByteArray(Charsets.UTF_8)
            val supportsNoResp = (cmdChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            repeat(2) { attempt ->
                try {
                    val writeType = if (attempt == 0 && supportsNoResp) {
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    } else {
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    }
                    writeCharBytes(s, cmdChar, query, writeType, 5000L, dropOnFailure = false)
                    val data = readStaBytes(s, 5000L)
                    if (data.size > 6 && (data[0].toInt() and 0xFF) == 0x54) return data
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (!isActive(s)) throw IllegalStateException("读取超时，请重新开启传图并连接")
                }
            }
            throw IllegalStateException("读取图片 $slot 失败，已接收 $offset 字节")
        }

        val thumbDef = CompletableDeferred<ByteArray>()
        val errDef = CompletableDeferred<String>()
        s.thumbDeferred = thumbDef
        s.ackPredicate = { it.startsWith("ERR ") }
        s.ackDeferred = errDef
        return try {
            writeCharBytes(s, cmdChar, "T$slot,$offset".toByteArray(Charsets.UTF_8), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT, 5000L)
            val result = withTimeoutOrNull(5000L) {
                kotlinx.coroutines.selects.select<Any> {
                    thumbDef.onAwait { it }
                    errDef.onAwait { it }
                }
            }
            if (result == null) {
                drop(s, "设备响应超时，请重新连接")
                throw IllegalStateException("等待吧唧响应超时，请重新连接")
            }
            if (!isActive(s)) throw IllegalStateException("蓝牙已断开")
            if (result is String) {
                when (result) {
                    "ERR thumb" -> throw IllegalStateException("该图片暂无 JPEG 预览，原图未变更")
                    "ERR busy" -> throw IllegalStateException("设备正忙，请稍后重试")
                    else -> throw IllegalStateException("设备拒绝读取图片，请检查传图授权")
                }
            }
            result as ByteArray
        } finally {
            s.thumbDeferred = null
            s.ackPredicate = null
            s.ackDeferred = null
        }
    }

    private suspend fun readJpegBurst(
        s: Session,
        slot: Int,
        progress: ((Int) -> Unit)?,
        shouldContinue: (() -> Boolean)?
    ): ImageReadResult {
        val cmdChar = s.cmdChar ?: throw IllegalStateException("蓝牙已断开")
        if (!isActive(s)) throw IllegalStateException("蓝牙已断开")
        val supportsNoResp = (cmdChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val channel = Channel<ByteArray>(capacity = 64)
        val errDef = CompletableDeferred<String>()
        s.thumbChannel = channel
        s.ackPredicate = { it.startsWith("ERR ") }
        s.ackDeferred = errDef
        return try {
            var offset = 0
            var data = ByteArray(0)
            var packets = 0
            var maxPayload = 0
            var stalledWindows = 0
            var forceWriteWithResp = false
            while (offset == 0 || offset < data.size) {
                if (shouldContinue != null && !shouldContinue()) throw ThumbnailInterruptedException()
                if (!isActive(s)) throw IllegalStateException("蓝牙已断开")
                while (channel.tryReceive().isSuccess) {
                    // 清空上一窗口迟到的残留分包
                }
                val windowStart = offset
                val count = BadgeProtocol.THUMB_BURST_WINDOW
                val cmd = BadgeProtocol.buildThumbBurstCommand(slot, offset, count)
                    .toByteArray(Charsets.UTF_8)
                var wrote = false
                var usedNoResp = false
                for (writeAttempt in 0 until 3) {
                    if (!isActive(s)) throw IllegalStateException("蓝牙已断开")
                    val tryNoResp = writeAttempt == 0 && !forceWriteWithResp && supportsNoResp
                    val writeType = if (tryNoResp) {
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    } else {
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    }
                    try {
                        writeCharBytes(s, cmdChar, cmd, writeType, 5000L, dropOnFailure = false)
                        wrote = true
                        usedNoResp = tryNoResp
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        if (!isActive(s)) throw IllegalStateException("蓝牙已断开")
                        delay(30L)
                    }
                }
                if (!wrote) {
                    stalledWindows++
                    forceWriteWithResp = true
                    if (stalledWindows >= 3) {
                        drop(s, "设备响应超时，请重新连接")
                        throw IllegalStateException("读取图片 $slot 超时，已接收 $offset 字节")
                    }
                    continue
                }

                var receivedInWindow = 0
                var sawGap = false
                while (receivedInWindow < count && (offset == 0 || offset < data.size)) {
                    val timeoutMs = when {
                        sawGap -> 250L
                        receivedInWindow == 0 && usedNoResp -> 1000L
                        receivedInWindow == 0 -> 2500L
                        else -> 500L
                    }
                    val item = try {
                        withTimeoutOrNull(timeoutMs) {
                            kotlinx.coroutines.selects.select<Any> {
                                channel.onReceive { it }
                                errDef.onAwait { it }
                            }
                        }
                    } catch (_: ClosedReceiveChannelException) {
                        throw IllegalStateException("蓝牙已断开")
                    } ?: break

                    if (!isActive(s)) throw IllegalStateException("蓝牙已断开")
                    if (item is String) {
                        when (item) {
                            "ERR thumb syntax" -> throw ThumbnailBurstUnsupportedException()
                            "ERR thumb" -> throw IllegalStateException("该图片暂无 JPEG 预览，原图未变更")
                            "ERR busy" -> throw IllegalStateException("设备正忙，请稍后重试")
                            else -> throw IllegalStateException("设备拒绝读取图片，请检查传图授权")
                        }
                    }
                    val packet = item as ByteArray
                    if (packet.size <= 6 || (packet[0].toInt() and 0xFF) != 0x54) continue
                    val pktSlot = packet[1].toInt() and 0xFF
                    val pktOffset = (packet[2].toInt() and 0xFF) or ((packet[3].toInt() and 0xFF) shl 8)
                    if (pktSlot != slot || pktOffset < offset) continue
                    if (pktOffset > offset) {
                        sawGap = true
                        continue
                    }
                    val total = BadgeProtocol.parseThumbnailHeader(packet, slot, offset, data.size)
                    val payloadLen = packet.size - 6
                    if (offset == 0) data = ByteArray(total)
                    System.arraycopy(packet, 6, data, offset, payloadLen)
                    offset += payloadLen
                    packets++
                    receivedInWindow++
                    maxPayload = maxOf(maxPayload, payloadLen)
                    if (offset >= 2 && ((data[0].toInt() and 0xFF) != 0xFF || (data[1].toInt() and 0xFF) != 0xD8)) {
                        throw IllegalStateException("设备图片不是 JPEG 格式")
                    }
                    progress?.invoke(((offset * 100L) / total).toInt().coerceIn(0, 100))
                }

                if (offset > windowStart) {
                    stalledWindows = 0
                    forceWriteWithResp = sawGap
                } else {
                    stalledWindows++
                    forceWriteWithResp = true
                    if (stalledWindows >= 3) {
                        drop(s, "设备响应超时，请重新连接")
                        throw IllegalStateException("读取图片 $slot 超时，已接收 $offset 字节")
                    }
                }
            }
            ImageReadResult(
                data = data,
                packets = packets,
                maxPayloadBytes = maxPayload,
                burst = true
            )
        } finally {
            s.thumbChannel = null
            s.ackPredicate = null
            s.ackDeferred = null
            channel.close()
        }
    }

    private suspend fun readImageBytes(
        s: Session,
        status: BadgeStatus,
        slot: Int,
        mini: Boolean,
        progress: ((Int) -> Unit)?,
        shouldContinue: (() -> Boolean)?
    ): ImageReadResult {
        if (!mini && status.thumbBurst) {
            try {
                return readJpegBurst(s, slot, progress, shouldContinue)
            } catch (_: ThumbnailBurstUnsupportedException) {
                // 旧固件或未识别扩展参数时自动回退到单包读取
            }
        }
        var offset = 0
        var data = ByteArray(0)
        var packets = 0
        var maxPayload = 0
        do {
            if (shouldContinue != null && !shouldContinue()) throw ThumbnailInterruptedException()
            val packet = thumbnailPacket(s, slot, offset, direct = status.qr, mini = mini)
            val total = BadgeProtocol.parseThumbnailHeader(packet, slot, offset, data.size)
            val payloadLen = packet.size - 6
            if (offset == 0) data = ByteArray(total)
            System.arraycopy(packet, 6, data, offset, payloadLen)
            offset += payloadLen
            packets++
            maxPayload = maxOf(maxPayload, payloadLen)
            if (!mini && offset >= 2 && ((data[0].toInt() and 0xFF) != 0xFF || (data[1].toInt() and 0xFF) != 0xD8)) {
                throw IllegalStateException("设备图片不是 JPEG 格式")
            }
            progress?.invoke(((offset * 100L) / total).toInt().coerceIn(0, 100))
        } while (offset < data.size)
        return ImageReadResult(
            data = data,
            packets = packets,
            maxPayloadBytes = maxPayload,
            burst = false
        )
    }

    suspend fun thumbnail(
        slot: Int,
        full: Boolean = false,
        expectedCrc: String = "",
        progress: ((Int) -> Unit)? = null,
        shouldContinue: (() -> Boolean)? = null
    ): Bitmap = thumbnailResult(slot, full, expectedCrc, progress, shouldContinue).bitmap

    suspend fun thumbnailResult(
        slot: Int,
        full: Boolean = false,
        expectedCrc: String = "",
        progress: ((Int) -> Unit)? = null,
        shouldContinue: (() -> Boolean)? = null
    ): DeviceThumbnailResult {
        if (slot !in 1..24) throw IllegalArgumentException("图片位置无效")
        val s = reserve()
        var highPriority = false
        return try {
            val status = readStatusLine(s).status
            if (!status.thumbnail) throw IllegalStateException("当前固件不支持读取图片")
            if (status.kind != 0) throw IllegalStateException("设备正忙，请稍后重试")
            if (!status.occupied.split(',').contains(slot.toString())) throw IllegalStateException("图片已不存在，请刷新图库")
            var mini = !full && status.mini == 48
            if (full && !status.qr && !status.thumbBurst) throw IllegalStateException("当前设备不支持高清读取")
            if (mini) {
                if (shouldContinue != null && !shouldContinue()) throw ThumbnailInterruptedException()
                try {
                    request(s, "V$slot", "OK mini $slot")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    if (!isActive(s)) throw e
                    // 某些槽位无法构建 mini 缩略图（如非 JPEG 数据），回退尝试按 JPEG 预览读取
                    mini = false
                }
            }

            if (!mini) {
                highPriority = true
                try { s.gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Throwable) {}
            }

            val data = readImageBytes(s, status, slot, mini, progress, shouldContinue).data

            if (mini) {
                if (data.size != 48 * 48 * 2) throw IllegalStateException("缩略图长度错误")
                val bmp = withContext(Dispatchers.Default) { imageProcessor.rgb565LeToBitmap(data, 48) }
                DeviceThumbnailResult(bitmap = bmp)
            } else {
                if ((data[data.size - 2].toInt() and 0xFF) != 0xFF || (data[data.size - 1].toInt() and 0xFF) != 0xD9) {
                    throw IllegalStateException("图片不完整，请重新读取")
                }
                withContext(Dispatchers.Default) {
                    if (expectedCrc.isNotEmpty() && JpegValidator.jpegCrc32(data) != expectedCrc) {
                        throw IllegalStateException("图片已变更，请刷新预览")
                    }
                    val bmp = BitmapFactory.decodeByteArray(data, 0, data.size)
                        ?: throw IllegalStateException("无法读取图片")
                    val g1 = WofiGifCodec.extractWofiG1(data)
                    when {
                        g1 != null -> DeviceThumbnailResult(
                            bitmap = bmp,
                            mediaKind = DeviceSlotMediaKind.GIF_EMBEDDED,
                            gifBytes = g1.gifBytes
                        )
                        WofiGifCodec.parseWofiG2Ref(data) != null -> DeviceThumbnailResult(
                            bitmap = bmp,
                            mediaKind = DeviceSlotMediaKind.GIF_COVER_ONLY
                        )
                        else -> DeviceThumbnailResult(bitmap = bmp)
                    }
                }
            }
        } finally {
            if (highPriority) {
                try { s.gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED) } catch (_: Throwable) {}
            }
            s.busy.set(false)
        }
    }

    fun cancel() {
        val s = link
        if (s != null && s.uploading && !s.committing) s.cancelled = true
    }

    private fun checkActive(s: Session) {
        if (!isActive(s)) throw IllegalStateException("蓝牙已断开")
        if (s.cancelled) throw IllegalStateException("已取消传图")
    }

    private suspend fun transmit(
        s: Session,
        dat: BluetoothGattCharacteristic,
        data: ByteArray,
        fast: Boolean,
        kind: Int
    ) {
        val chunk = minOf(s.mtu - 3, 244).coerceAtLeast(20)
        var sent = 0
        var count = 0
        val total = data.size
        while (sent < total) {
            checkActive(s)
            val end = minOf(total, sent + chunk)
            count++
            val burst = fast && count % UPLOAD_BURST_WINDOW != 0 && end != total
            val type = if (burst) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            writeCharBytes(s, dat, data.copyOfRange(sent, end), type, 8000L, dropOnFailure = false)
            sent = end
            if (!burst && (sent - s.received >= 16384 || sent == total)) {
                val line = readStatusLine(s).line
                if (BadgeProtocol.numberField(line, "kind") != kind ||
                    BadgeProtocol.numberField(line, "len") != sent ||
                    BadgeProtocol.numberField(line, "cap") != total
                ) {
                    throw IllegalStateException("设备接收长度不匹配")
                }
                s.received = sent
                sessionProgress(s, sent, total)
            }
        }
    }

    suspend fun upload(slot: Int, rgb565: ByteArray, select: Boolean = true): String {
        if (slot !in 1..24 || rgb565.size != JpegValidator.FRAME_BYTES) {
            throw IllegalArgumentException("请检查图库位置和图片尺寸")
        }
        return withContext(Dispatchers.Default) {
            transfer(slot, rgb565, select).crc
        }
    }

    /** 原样发送预打包好的 Baseline JPEG（例如携带 WOFI-G1 APP15 动图段的复合 JPEG）。 */
    suspend fun uploadJpeg(slot: Int, jpeg: ByteArray, select: Boolean = true): String {
        if (slot !in 1..24 || jpeg.size !in 64..WofiGifCodec.JPEG_STORE_LIMIT || !JpegValidator.isBaselineSof0(jpeg)) {
            throw IllegalArgumentException("JPEG 动图包无效或超过 64 KB 上限")
        }
        return withContext(Dispatchers.Default) {
            transfer(slot, ByteArray(0), select, preEncodedJpeg = jpeg).crc
        }
    }

    suspend fun benchmark(rgb565: ByteArray): Int {
        if (rgb565.size != JpegValidator.FRAME_BYTES) {
            throw IllegalArgumentException("测速需要 466×466 RGB565 图片")
        }
        return withContext(Dispatchers.Default) { transfer(0, rgb565).bytes }
    }

    suspend fun benchmarkRead(progress: ((Int) -> Unit)? = null): ReadBenchmarkResult {
        val s = reserve()
        var highPriority = false
        return try {
            val status = readStatusLine(s).status
            if (!status.thumbnail) throw IllegalStateException("当前固件不支持读取图片")
            if (status.kind != 0) throw IllegalStateException("设备正忙，请稍后重试")
            val occupied = BadgeProtocol.deviceOrderedItems(status, emptyList())
            val slot = if (status.slot in occupied) {
                status.slot
            } else {
                occupied.firstOrNull()
                    ?: throw IllegalStateException("吧唧图库暂无图片，请先发送一张图片再测回读")
            }

            highPriority = true
            try { s.gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Throwable) {}

            val startNs = System.nanoTime()
            val result = readImageBytes(s, status, slot, mini = false, progress = progress, shouldContinue = null)
            val data = result.data
            if ((data[data.size - 2].toInt() and 0xFF) != 0xFF || (data[data.size - 1].toInt() and 0xFF) != 0xD9) {
                throw IllegalStateException("图片不完整，请重新读取")
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            ReadBenchmarkResult(
                slot = slot,
                bytes = data.size,
                elapsedMs = elapsedMs,
                packets = result.packets,
                maxPayloadBytes = result.maxPayloadBytes,
                direct = status.qr,
                burst = result.burst
            )
        } finally {
            if (highPriority) {
                try { s.gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED) } catch (_: Throwable) {}
            }
            s.busy.set(false)
        }
    }

    private data class TransferResult(val bytes: Int, val crc: String)

    private suspend fun transfer(
        slot: Int,
        data: ByteArray,
        select: Boolean = true,
        preEncodedJpeg: ByteArray? = null
    ): TransferResult {
        val isBenchmark = slot == 0
        val s = reserve()
        s.uploading = true
        s.total = 0
        s.received = 0
        s.cancelled = false
        s.committing = false
        val startMs = System.currentTimeMillis()
        var started = false
        var saved = false
        var stage = "读取设备状态"
        try {
            s.gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            val dat = s.datChar ?: throw IllegalStateException("传图服务不可用")
            val initial = readStatusLine(s).status
            checkActive(s)
            val expanded = initial.version == 2
            if (!isBenchmark && slot !in initial.available) {
                throw IllegalStateException("此位置当前不可写，请刷新")
            }
            if (initial.kind != 0) throw IllegalStateException("设备已有传输，请稍后重试")

            var jpeg: ByteArray? = null
            if (preEncodedJpeg != null) {
                if (!initial.jpg) {
                    throw IllegalStateException("当前固件不支持 JPEG / 动图写入")
                }
                if (preEncodedJpeg.size !in 64..if (expanded) WofiGifCodec.JPEG_STORE_LIMIT else 256 * 1024) {
                    throw IllegalStateException("动图包超出设备单槽大小限制")
                }
                jpeg = preEncodedJpeg
            } else if (initial.jpg) {
                stage = "正在压缩图片…"
                sessionState(s, true, stage)
                checkActive(s)
                jpeg = try {
                    imageProcessor.encodeBaselineJpeg(data, if (expanded) 65516 else 256 * 1024)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                checkActive(s)
            }
            if (isBenchmark && jpeg == null) {
                throw IllegalStateException("测速需要支持 JPEG 的吧唧和有效的基线 JPEG 图片")
            }
            if (expanded && jpeg == null) {
                throw IllegalStateException("图片无法压缩到设备要求的大小，未写入")
            }
            val payload = jpeg ?: data
            val kind = if (jpeg != null) 3 else 2
            val crc = JpegValidator.jpegCrc32(payload)
            val begin = if (jpeg != null) "J$slot,${payload.size},$crc" else "G$slot,${payload.size}"
            val ack = "${if (jpeg != null) "OK jpeg " else "OK gallery "}$slot ${payload.size}"
            s.total = payload.size
            Log.i(TAG, "MSPX begin bytes=${s.total} mtu=${s.mtu} prepareMs=${System.currentTimeMillis() - startMs}")

            val supportsNoResp = (dat.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            for (attempt in 0 until 2) {
                checkActive(s)
                stage = "申请接收图片"
                s.received = 0
                sessionProgress(s, 0, s.total)
                request(s, begin, ack)
                started = true
                val fast = !s.reliableOnly && supportsNoResp && s.mtu >= 100
                stage = if (fast) "快速传输" else "兼容传输"
                sessionState(s, true, stage)
                try {
                    transmit(s, dat, payload, fast, kind)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (err: Throwable) {
                    if (!fast || s.cancelled || !isActive(s) || attempt != 0) {
                        throw IllegalStateException(err.message ?: "传输中断", err)
                    }
                    s.reliableOnly = true
                    stage = "重置未完成传输"
                    delay(400L)
                    started = false
                    request(s, "X", "OK abort")
                    val reset = readStatusLine(s).line
                    if (BadgeProtocol.numberField(reset, "kind") != 0 || BadgeProtocol.numberField(reset, "len") != 0) {
                        throw IllegalStateException("设备未清空接收缓存")
                    }
                }
            }

            checkActive(s)
            s.committing = true
            stage = "写入槽位"
            sessionState(s, true, if (isBenchmark) "正在校验测速数据…" else "正在写入吧唧…")
            request(s, "C", "OK commit")
            if (isBenchmark) return TransferResult(s.total, "")

            saved = true
            if (select) {
                request(s, "S$slot", "OK select $slot")
                val after = readStatusLine(s).status
                BadgeProtocol.verifySelectedSlot(after.slot, slot)
            }
            return TransferResult(s.total, crc)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (saved) throw IllegalStateException("已保存到槽位 $slot，未确认展示，请刷新设备状态", e)
            if (started && !s.committing && isActive(s)) {
                try {
                    request(s, "X", "OK abort")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    drop(s, "请重新连接吧唧")
                }
            }
            if (s.committing && !isActive(s)) throw IllegalStateException("提交结果未确认，请重连核对槽位", e)
            val reason = e.message.orEmpty()
            if (reason.contains("蓝牙写入失败") && isActive(s) && !s.committing) {
                drop(s, WRITE_FAILED_MESSAGE)
            }
            val detail = if (reason.isEmpty() || reason.contains("蓝牙写入失败")) {
                WRITE_FAILED_MESSAGE
            } else {
                reason
            }
            throw IllegalStateException("$stage（槽位 $slot，已收 ${s.received} 字节）：$detail", e)
        } finally {
            try { s.gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED) } catch (_: Throwable) {}
            s.uploading = false
            s.total = 0
            s.committing = false
            s.busy.set(false)
            sessionState(s, true, "已连接")
        }
    }
}
