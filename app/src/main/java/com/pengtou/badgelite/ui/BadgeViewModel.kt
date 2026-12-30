package com.pengtou.badgelite.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pengtou.badgelite.BadgeApp
import com.pengtou.badgelite.BuildConfig
import com.pengtou.badgelite.data.ai.GenerateResult
import com.pengtou.badgelite.data.ai.ModelsResult
import com.pengtou.badgelite.data.ble.BadgeBleListener
import com.pengtou.badgelite.data.ble.BadgeBleManager
import com.pengtou.badgelite.data.ble.DeviceSlotMediaKind
import com.pengtou.badgelite.data.ble.DeviceThumbnailResult
import com.pengtou.badgelite.data.ble.ThumbnailInterruptedException
import com.pengtou.badgelite.data.cast.WifiCastServer
import com.pengtou.badgelite.data.image.BadgeFrameStyle
import com.pengtou.badgelite.data.image.ImageProcessor
import com.pengtou.badgelite.data.storage.AppThemeMode
import com.pengtou.badgelite.data.storage.LocalWorksLogic
import com.pengtou.badgelite.data.storage.ThemeCategory
import com.pengtou.badgelite.data.update.DownloadResult
import com.pengtou.badgelite.data.update.UpdateCheckResult
import com.pengtou.badgelite.protocol.AiImageQuality
import com.pengtou.badgelite.protocol.AiImageShape
import com.pengtou.badgelite.protocol.AiImageSize
import com.pengtou.badgelite.protocol.AiPreset
import com.pengtou.badgelite.protocol.AiProtocol
import com.pengtou.badgelite.protocol.AiServiceConfig
import com.pengtou.badgelite.protocol.AiWatermarkMode
import com.pengtou.badgelite.protocol.BadgeDevice
import com.pengtou.badgelite.protocol.BadgeProtocol
import com.pengtou.badgelite.protocol.BadgeStatus
import com.pengtou.badgelite.protocol.CastProtocol
import com.pengtou.badgelite.protocol.JpegValidator
import com.pengtou.badgelite.protocol.NearbyNetwork
import com.pengtou.badgelite.protocol.PictureMeta
import com.pengtou.badgelite.protocol.UpdateProtocol
import com.pengtou.badgelite.protocol.WofiGifCodec
import com.pengtou.badgelite.ui.theme.WorkBitmapCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

class BadgeViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as BadgeApp).container
    private val worksRepo = container.worksRepo
    private val imageProcessor = container.imageProcessor
    private val galleryCache = container.galleryCache
    private val aiVault = container.aiVault
    private val aiClient get() = container.aiClient
    private val updateClient get() = container.updateClient

    private val _ui = MutableStateFlow(BadgeUiState())
    val ui: StateFlow<BadgeUiState> = _ui.asStateFlow()

    private val _toasts = Channel<String>(Channel.BUFFERED)
    val toasts: Flow<String> = _toasts.receiveAsFlow()

    data class ShareRequest(val file: File, val title: String)

    private val _installRequests = Channel<File>(Channel.BUFFERED)
    val installRequests: Flow<File> = _installRequests.receiveAsFlow()
    private val _shareRequests = Channel<ShareRequest>(Channel.BUFFERED)
    val shareRequests: Flow<ShareRequest> = _shareRequests.receiveAsFlow()
    private var autoUpdateChecked = false
    private var cropOriginalBitmap: Bitmap? = null

    // Serializes binding/session state touched by off-main BLE callbacks with the main thread.
    private val stateLock = Any()

    private var savedUrl: String = ""
    private var savedModel: String = ""
    // 模型列表拉取使用代号 + Job 双重保护：关闭设置页或更换地址后，
    // 过期请求既会被取消，也不会再回写 availableModels / modelsHint。
    private val modelsToken = AtomicInteger(0)
    private var modelsJob: Job? = null
    @Volatile private var deviceId: String = ""
    @Volatile private var lastDevice: String = ""
    @Volatile private var loadedSlot: Int = -1
    private var homeThumbFailKey: String? = null
    private var homeThumbFailAtMs: Long = 0L
    private var homeHdFailKey: String? = null
    private var homeHdFailAtMs: Long = 0L
    private val syncGeneration = AtomicInteger(0)
    private val networkGeneration = AtomicInteger(0)
    private val cropGeneration = AtomicInteger(0)
    private var polling: Boolean = false
    private var pollJob: Job? = null
    private var stopBatch: Boolean = false
    private var preparedId: Int = -1
    private var preparedFrame: ByteArray? = null
    private var preparedGifJpeg: ByteArray? = null
    private var preparedGifBytes: ByteArray? = null
    private var preparedCoverBitmap: Bitmap? = null

    // Favorite toggle reconciliation state; only touched on the main thread.
    private var favoritesFromDisk: List<Int> = emptyList()
    private var favoritePending: Int = 0
    private var favoriteOpSeq: Long = 0L
    private var themeFromDisk: AppThemeMode = AppThemeMode.SYSTEM
    private var themePending: Int = 0
    private var themeOpSeq: Long = 0L
    private var networkOpOwner: Long = 0L
    private var networkOpSeq: Long = 0L

    private var activeCast: WifiCastServer? = null
    private val castGeneration = AtomicInteger(0)

    val ble: BadgeBleManager = BadgeBleManager(
        context = container.appContext,
        worksRepo = worksRepo,
        imageProcessor = imageProcessor,
        listener = object : BadgeBleListener {
            override fun onBinding(id: String, name: String) {
                synchronized(stateLock) {
                    if (id.isNotEmpty()) deviceId = id
                    _ui.update { st ->
                        val resetLast = id.isEmpty() || lastDevice != id
                        st.copy(
                            bound = id,
                            selectedName = if (id.isNotEmpty()) name else st.selectedName,
                            lastImage = if (resetLast) null else st.lastImage,
                            lastGifPath = if (resetLast) null else st.lastGifPath,
                            lastName = if (resetLast) "" else st.lastName
                        )
                    }
                }
            }

            override fun onDevices(devices: List<BadgeDevice>) {
                _ui.update { it.copy(devices = devices) }
            }

            override fun onState(ready: Boolean, message: String) {
                if (!ready) {
                    synchronized(stateLock) {
                        syncGeneration.incrementAndGet()
                        networkGeneration.incrementAndGet()
                        loadedSlot = -1
                        homeThumbFailKey = null
                        homeHdFailKey = null
                        _ui.update { st ->
                            st.copy(
                                connected = false,
                                bleInfo = message,
                                status = null,
                                previews = emptyMap(),
                                previewGifPaths = emptyMap(),
                                g2CoverSlots = emptySet(),
                                metadata = emptyMap(),
                                editSlot = 0,
                                syncMessage = "",
                                homeHdProgress = -1,
                                order = emptyList(),
                                passphrase = "",
                                networkPage = false
                            )
                        }
                    }
                } else {
                    synchronized(stateLock) {
                        _ui.update { st -> st.copy(connected = true, bleInfo = message) }
                    }
                }
            }

            override fun onStatus(status: BadgeStatus) {
                synchronized(stateLock) {
                    _ui.update { it.copy(status = status) }
                }
            }

            override fun onProgress(done: Int, total: Int) {
                _ui.update {
                    it.copy(
                        transferBytes = total,
                        sentPercent = if (total > 0) min(100, (done * 100L / total).toInt()) else 0
                    )
                }
            }
        }
    )

    init {
        viewModelScope.launch {
            try {
                worksRepo.migrateThemeOffsets()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
            worksRepo.stateFlow.collect { persisted ->
                favoritesFromDisk = persisted.favorites
                themeFromDisk = persisted.themeMode
                _ui.update {
                    it.copy(
                        current = persisted.chosen,
                        favorites = if (favoritePending > 0) it.favorites else persisted.favorites,
                        photos = persisted.photos,
                        workNames = persisted.workNames,
                        intervalSeconds = persisted.intervalSeconds,
                        themeMode = if (themePending > 0) it.themeMode else persisted.themeMode
                    )
                }
            }
        }
        viewModelScope.launch { ble.initTrusted() }
        loadAiConfig()
    }

    fun note(message: String) {
        _toasts.trySend(message)
    }

    fun setThemeMode(mode: AppThemeMode) {
        if (_ui.value.themeMode == mode) return
        val opSeq = ++themeOpSeq
        themePending++
        _ui.update { it.copy(themeMode = mode) }
        viewModelScope.launch {
            try {
                worksRepo.setThemeMode(mode)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (themeOpSeq == opSeq) {
                    _ui.update { it.copy(themeMode = themeFromDisk) }
                    note("主题保存失败，请重试")
                }
            } finally {
                themePending = (themePending - 1).coerceAtLeast(0)
                if (themePending == 0 && themeOpSeq == opSeq) {
                    _ui.update { it.copy(themeMode = themeFromDisk) }
                }
            }
        }
    }

    fun dismissDialog() {
        _ui.update { it.copy(dialog = null) }
    }

    fun onForeground() {
        ble.setForeground(true)
        if (!autoUpdateChecked) checkUpdate(manual = false)
        if (pollJob == null) {
            pollJob = viewModelScope.launch {
                while (isActive) {
                    delay(2500L)
                    pollHome()
                }
            }
        }
    }

    fun onBackground() {
        pollJob?.cancel()
        pollJob = null
        _ui.update { it.copy(passphrase = "") }
        closeCast()
        ble.setForeground(false)
    }

    override fun onCleared() {
        super.onCleared()
        pollJob?.cancel()
        castGeneration.incrementAndGet()
        val server = activeCast
        activeCast = null
        CoroutineScope(Dispatchers.IO).launch {
            try {
                server?.stopImmediate()
            } catch (_: Throwable) {
            }
            try {
                imageProcessor.clearCropGifDrafts()
            } catch (_: Throwable) {
            }
        }
        ble.close()
    }

    fun workName(id: Int): String = LocalWorksLogic.workTitle(id, _ui.value.workNames)
    fun titleForSlot(slot: Int): String = _ui.value.metadata[slot]?.name?.takeIf { it.isNotEmpty() } ?: "图片 $slot"
    fun deviceItems(): List<Int> = BadgeProtocol.deviceOrderedItems(_ui.value.status, _ui.value.order)

    fun filteredGalleryIds(): List<Int> {
        val st = _ui.value
        val base = if (st.filter == 0) {
            LocalWorksLogic.filterThemeIds(st.themeCategory)
        } else {
            st.favorites
        }
        val q = st.query.trim()
        if (q.isEmpty()) return base
        return base.filter { id ->
            val extraTag = if (id in 0 until LocalWorksLogic.LEGACY_THEME_COUNT) "五条悟" else ""
            (LocalWorksLogic.workTitle(id, st.workNames) + extraTag).contains(q, ignoreCase = true)
        }
    }

    fun setThemeCategory(category: ThemeCategory) {
        if (_ui.value.themeCategory != category) {
            _ui.update { it.copy(themeCategory = category) }
        }
    }

    // Keep aligned with the branches handled by onBackPress().
    fun hasPendingBack(): Boolean {
        val st = _ui.value
        return st.dialog != null || st.sending || st.castOpen || st.networkPage ||
            st.editSlot > 0 || st.galleryOpen || st.deviceOpen || st.selecting ||
            st.editingName || st.settingsOpen || st.privacyOpen || st.detail >= 0 || st.tab != 0
    }

    fun onBackPress(): Boolean {
        val st = _ui.value
        if (st.dialog != null) { dismissDialog(); return true }
        if (st.castOpen) { closeCast(); return true }
        if (st.sending) return true
        if (st.networkPage) { closeNetworkPage(); return true }
        if (st.editSlot > 0) { _ui.update { it.copy(editSlot = 0) }; return true }
        if (st.galleryOpen) {
            syncGeneration.incrementAndGet()
            _ui.update { it.copy(galleryOpen = false, replacing = false) }
            return true
        }
        if (st.deviceOpen) { closeDevice(); return true }
        if (st.selecting) { endSelection(); return true }
        if (st.editingName) { _ui.update { it.copy(editingName = false) }; return true }
        if (st.settingsOpen) { if (!st.configuring) closeAiConfig(); return true }
        if (st.privacyOpen) { if (!st.storageBusy) closePrivacyPage(); return true }
        if (st.detail >= 0) { _ui.update { it.copy(detail = -1) }; return true }
        if (st.tab != 0) { goTab(0); return true }
        return false
    }

    fun goTab(index: Int) {
        val st = _ui.value
        closeCast()
        if (st.sending) return
        if (st.settingsOpen && st.configuring) return
        if (st.privacyOpen && st.storageBusy) return
        endSelection()
        if (st.deviceOpen || st.galleryOpen || st.editSlot > 0 || st.networkPage) closeDevice()
        closeAiConfig()
        _ui.update {
            it.copy(
                privacyOpen = false,
                editingName = false,
                tab = index,
                detail = -1,
                query = ""
            )
        }
    }

    // ---------- 首页轮询与切换 ----------

    private suspend fun readOrderInternal() {
        val gen = syncGeneration.get()
        val response = ble.extension(BadgeProtocol.CMD_ORDER_GET, BadgeProtocol.ACK_ORDER_GET)
        val parsed = BadgeProtocol.parseOrder(response)
        synchronized(stateLock) {
            if (gen == syncGeneration.get() && _ui.value.connected) {
                _ui.update { it.copy(order = parsed) }
            }
        }
    }

    private fun commitStatus(status: BadgeStatus, gen: Int = syncGeneration.get()) {
        synchronized(stateLock) {
            if (gen == syncGeneration.get() && _ui.value.connected) {
                _ui.update { it.copy(status = status) }
            }
        }
    }

    private fun homePollValid(gen: Int, dev: String): Boolean {
        if (gen != syncGeneration.get() || dev != deviceId) return false
        val st = _ui.value
        return st.connected && st.tab == 0 && !st.deviceOpen && !st.galleryOpen && !st.sending && !st.operation
    }

    private suspend fun pollHome() {
        val st = _ui.value
        if (polling || st.tab != 0 || st.deviceOpen || st.galleryOpen || !st.connected || st.sending || st.operation || ble.isBusy()) return
        polling = true
        val gen = syncGeneration.get()
        val dev = deviceId
        try {
            val status = ble.refresh()
            if (!homePollValid(gen, dev)) return
            if (_ui.value.order.isEmpty() && status.occupied != "-") {
                readOrderInternal()
                if (!homePollValid(gen, dev)) return
            }
            val slot = status.slot
            if (slot < 1) return

            val meta = if (status.metadata) {
                try {
                    ble.info(slot)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
            if (!homePollValid(gen, dev) || _ui.value.status?.slot != slot) return

            val existingMeta = _ui.value.metadata[slot]
            val metaChanged = meta != null && existingMeta != null && existingMeta.crc != meta.crc
            val inMemory = if (metaChanged) null else _ui.value.previews[slot]
            val failKey = "$dev:$slot:${meta?.crc.orEmpty()}"
            val nowMs = System.currentTimeMillis()
            val supportsHd = status.qr || status.thumbBurst
            val hdInCooldown = homeHdFailKey == failKey &&
                nowMs - homeHdFailAtMs < HOME_THUMB_RETRY_COOLDOWN_MS
            if (inMemory != null && loadedSlot == slot &&
                (isHdPreviewWidth(inMemory.width) || !supportsHd || hdInCooldown)
            ) {
                if (meta != null) putMeta(meta)
                return
            }

            var preview = inMemory ?: if (meta != null) {
                try {
                    galleryCache.load(dev, meta)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
            var cachedGifPath: String? = null
            var cachedG2 = false
            var cachedMediaKnown = false
            if (inMemory == null && preview != null && meta != null) {
                cachedGifPath = galleryCache.loadGifFile(dev, meta)?.absolutePath
                cachedG2 = cachedGifPath == null && galleryCache.hasG2Marker(dev, meta)
                cachedMediaKnown = true
            }

            var fetchedFromDevice = false
            var fetchedResult: DeviceThumbnailResult? = null
            if (preview == null && status.thumbnail) {
                if (status.thumbBurst) {
                    if (!hdInCooldown) {
                        _ui.update { it.copy(homeHdProgress = 0) }
                        val fetched = try {
                            ble.thumbnailResult(
                                slot = slot,
                                full = true,
                                expectedCrc = meta?.crc.orEmpty(),
                                progress = { pct ->
                                    if (homePollValid(gen, dev) && _ui.value.status?.slot == slot) {
                                        _ui.update { it.copy(homeHdProgress = pct) }
                                    }
                                },
                                shouldContinue = { homePollValid(gen, dev) && _ui.value.status?.slot == slot }
                            )
                        } catch (_: ThumbnailInterruptedException) {
                            return
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        } finally {
                            _ui.update { it.copy(homeHdProgress = -1) }
                        }
                        if (fetched != null) {
                            fetchedResult = fetched
                            preview = fetched.bitmap
                            fetchedFromDevice = true
                            homeThumbFailKey = null
                            homeHdFailKey = null
                        } else {
                            homeHdFailKey = failKey
                            homeHdFailAtMs = System.currentTimeMillis()
                        }
                    }
                } else {
                    val inCooldown = homeThumbFailKey == failKey &&
                        nowMs - homeThumbFailAtMs < HOME_THUMB_RETRY_COOLDOWN_MS
                    if (!inCooldown) {
                        val fetched = try {
                            ble.thumbnailResult(
                                slot = slot,
                                shouldContinue = { homePollValid(gen, dev) && _ui.value.status?.slot == slot }
                            )
                        } catch (_: ThumbnailInterruptedException) {
                            return
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                        if (fetched != null) {
                            fetchedResult = fetched
                            preview = fetched.bitmap
                            fetchedFromDevice = true
                            homeThumbFailKey = null
                        } else {
                            homeThumbFailKey = failKey
                            homeThumbFailAtMs = nowMs
                        }
                    }
                }
            }

            val finalPreview = preview
            val finalMeta = meta
            val fetchedMedia = if (fetchedFromDevice && fetchedResult != null) {
                persistDeviceMedia(
                    dev = dev,
                    meta = finalMeta,
                    slot = slot,
                    result = fetchedResult,
                    isHd = isHdPreviewWidth(fetchedResult.bitmap.width)
                )
            } else null
            val markLoaded = (finalPreview != null &&
                (isHdPreviewWidth(finalPreview.width) || !supportsHd || hdInCooldown)) || !status.thumbnail
            var committed = false
            synchronized(stateLock) {
                if (homePollValid(gen, dev) && _ui.value.status?.slot == slot) {
                    _ui.update { curState ->
                        val previews = when {
                            finalPreview != null -> curState.previews + (slot to finalPreview)
                            metaChanged -> curState.previews - slot
                            else -> curState.previews
                        }
                        val nextGifPaths = when {
                            fetchedMedia != null && fetchedMedia.first != null ->
                                curState.previewGifPaths + (slot to fetchedMedia.first!!)
                            fetchedMedia != null && isHdPreviewWidth(finalPreview?.width ?: 0) ->
                                curState.previewGifPaths - slot
                            cachedMediaKnown && cachedGifPath != null ->
                                curState.previewGifPaths + (slot to cachedGifPath)
                            cachedMediaKnown && isHdPreviewWidth(finalPreview?.width ?: 0) ->
                                curState.previewGifPaths - slot
                            metaChanged -> curState.previewGifPaths - slot
                            else -> curState.previewGifPaths
                        }
                        val nextG2Slots = when {
                            fetchedMedia != null && fetchedMedia.second -> curState.g2CoverSlots + slot
                            fetchedMedia != null && isHdPreviewWidth(finalPreview?.width ?: 0) ->
                                curState.g2CoverSlots - slot
                            cachedMediaKnown && cachedG2 -> curState.g2CoverSlots + slot
                            cachedMediaKnown && isHdPreviewWidth(finalPreview?.width ?: 0) ->
                                curState.g2CoverSlots - slot
                            metaChanged -> curState.g2CoverSlots - slot
                            else -> curState.g2CoverSlots
                        }
                        val nextLastGif = when {
                            fetchedMedia != null && isHdPreviewWidth(finalPreview?.width ?: 0) ->
                                fetchedMedia.first
                            cachedMediaKnown && isHdPreviewWidth(finalPreview?.width ?: 0) ->
                                cachedGifPath
                            else -> curState.lastGifPath
                        }
                        val metadata = if (finalMeta != null) {
                            curState.metadata + (slot to finalMeta)
                        } else {
                            curState.metadata
                        }
                        val name = finalMeta?.name?.takeIf { it.isNotEmpty() }
                            ?: curState.metadata[slot]?.name?.takeIf { it.isNotEmpty() }
                            ?: "图片 $slot"
                        curState.copy(
                            metadata = metadata,
                            previews = previews,
                            previewGifPaths = nextGifPaths,
                            g2CoverSlots = nextG2Slots,
                            lastName = name,
                            lastImage = finalPreview ?: curState.lastImage,
                            lastGifPath = nextLastGif
                        )
                    }
                    if (markLoaded) {
                        loadedSlot = slot
                    }
                    lastDevice = dev
                    committed = true
                }
            }
            if (!committed) {
                if (fetchedFromDevice && finalPreview != null &&
                    !_ui.value.previews.values.contains(finalPreview) && !finalPreview.isRecycled
                ) {
                    finalPreview.recycle()
                }
                return
            }
            if (fetchedFromDevice && finalMeta != null && finalPreview != null) {
                try {
                    galleryCache.save(dev, finalMeta, finalPreview)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
            }

            if (finalPreview != null &&
                !isHdPreviewWidth(finalPreview.width) &&
                supportsHd &&
                !hdInCooldown &&
                homePollValid(gen, dev) &&
                _ui.value.status?.slot == slot
            ) {
                _ui.update { it.copy(homeHdProgress = 0) }
                val hdResult = try {
                    ble.thumbnailResult(
                        slot = slot,
                        full = true,
                        expectedCrc = finalMeta?.crc.orEmpty(),
                        progress = { pct ->
                            if (homePollValid(gen, dev) && _ui.value.status?.slot == slot) {
                                _ui.update { it.copy(homeHdProgress = pct) }
                            }
                        },
                        shouldContinue = { homePollValid(gen, dev) && _ui.value.status?.slot == slot }
                    )
                } catch (_: ThumbnailInterruptedException) {
                    return
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    homeHdFailKey = failKey
                    homeHdFailAtMs = System.currentTimeMillis()
                    return
                } finally {
                    _ui.update { it.copy(homeHdProgress = -1) }
                }
                val hdBmp = hdResult.bitmap
                val hdMedia = persistDeviceMedia(
                    dev = dev,
                    meta = finalMeta,
                    slot = slot,
                    result = hdResult,
                    isHd = true
                )
                homeHdFailKey = null
                var hdCommitted = false
                synchronized(stateLock) {
                    if (homePollValid(gen, dev) && _ui.value.status?.slot == slot) {
                        _ui.update { curState ->
                            curState.copy(
                                previews = curState.previews + (slot to hdBmp),
                                previewGifPaths = if (hdMedia.first != null) {
                                    curState.previewGifPaths + (slot to hdMedia.first!!)
                                } else {
                                    curState.previewGifPaths - slot
                                },
                                g2CoverSlots = if (hdMedia.second) {
                                    curState.g2CoverSlots + slot
                                } else {
                                    curState.g2CoverSlots - slot
                                },
                                lastImage = hdBmp,
                                lastGifPath = hdMedia.first
                            )
                        }
                        loadedSlot = slot
                        lastDevice = dev
                        hdCommitted = true
                    }
                }
                if (!hdCommitted) {
                    if (!_ui.value.previews.values.contains(hdBmp) && !hdBmp.isRecycled) {
                        hdBmp.recycle()
                    }
                    return
                }
                if (finalMeta != null) {
                    try {
                        galleryCache.save(dev, finalMeta, hdBmp)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // 仅在下个前台周期重试只读轮询
        } finally {
            polling = false
        }
    }

    fun stepPicture(direction: Int) {
        val slots = deviceItems()
        if (slots.size < 2) { note("至少需要两张图片"); return }
        val currentSlot = _ui.value.status?.slot ?: 0
        val idx = slots.indexOf(currentSlot).let { if (it < 0) 0 else it }
        val next = slots[(idx + direction + slots.size) % slots.size]
        control("S$next")
    }

    fun stepLocalPreview(direction: Int) {
        val st = _ui.value
        val list = LocalWorksLogic.previewableIds(st.photos)
        if (list.size < 2) return
        val idx = list.indexOf(st.current).let { if (it < 0) 0 else it }
        val nextId = list[(idx + direction + list.size) % list.size]
        _ui.update { it.copy(current = nextId) }
        viewModelScope.launch {
            saveChosenSafely(nextId)
        }
    }

    fun toggleHomeCarousel() {
        val st = _ui.value
        val cmd = if ((st.status?.carousel ?: 0) > 0) "R0" else "R${st.intervalSeconds}"
        control(cmd)
    }

    // ---------- 设备页与 BLE 控制 ----------

    fun openDevice() {
        _ui.update { it.copy(deviceOpen = true) }
        if (_ui.value.connected) control("")
    }

    fun closeDevice() {
        syncGeneration.incrementAndGet()
        networkGeneration.incrementAndGet()
        loadedSlot = -1
        ble.stopScan()
        _ui.update {
            it.copy(
                passphrase = "",
                networkPage = false,
                editSlot = 0,
                deviceOpen = false,
                galleryOpen = false,
                replacing = false
            )
        }
    }

    fun startBleScanAfterPermission() {
        if (_ui.value.deviceOpen || _ui.value.tab == 0) {
            _ui.update { it.copy(devices = emptyList()) }
            ble.scan()
        }
    }

    fun onBlePermissionDenied() {
        _ui.update { it.copy(bleInfo = "请在系统设置中允许蓝牙权限") }
    }

    fun connectDevice(device: BadgeDevice) {
        synchronized(stateLock) {
            deviceId = device.id
            _ui.update { it.copy(selectedName = device.name.ifEmpty { "吧唧" }) }
        }
        ble.connect(device.id)
    }

    fun requestForgetDevice() {
        _ui.update {
            it.copy(
                dialog = ConfirmDialogState(
                    title = "停止自动连接？",
                    message = "本机将忘记吧唧。换手机还需在吧唧上解除绑定，并在系统蓝牙设置中取消配对。",
                    confirmLabel = "忘记设备",
                    destructive = true,
                    onConfirm = { ble.forget() }
                )
            )
        }
    }

    fun toggleIntervalPicker() {
        _ui.update { it.copy(intervalOpen = !it.intervalOpen) }
    }

    fun selectCarouselInterval(seconds: Int) {
        if (seconds > 0 && deviceItems().size < 2) {
            note("轮播需要至少两张图片")
            return
        }
        if (seconds > 0) {
            viewModelScope.launch {
                try {
                    worksRepo.setIntervalSeconds(seconds)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    note("设置失败，请重试")
                }
            }
        }
        _ui.update { it.copy(intervalOpen = false) }
        control("R$seconds")
    }

    fun control(cmd: String) {
        val st = _ui.value
        if (!st.connected || st.operation || st.sending) return
        val startTab = st.tab
        val startDeviceOpen = st.deviceOpen
        _ui.update { it.copy(operation = true) }
        viewModelScope.launch {
            val gen = syncGeneration.get()
            val pageValid = {
                gen == syncGeneration.get() && _ui.value.connected &&
                    _ui.value.tab == startTab && _ui.value.deviceOpen == startDeviceOpen
            }
            try {
                var tries = 0
                while (polling && tries < 40) { delay(50L); tries++ }
                if (!pageValid()) return@launch
                if (ble.isBusy()) { note("正在同步，请稍后重试"); return@launch }
                if (cmd.isNotEmpty()) {
                    if (cmd.startsWith("D")) {
                        val slot = cmd.substring(1).toInt()
                        val known = _ui.value.metadata[slot]
                        val live = ble.info(slot)
                        if (known == null || known.crc != live.crc || _ui.value.editSlot != slot) {
                            note("图片已变化，请刷新后再操作")
                            return@launch
                        }
                        if (_ui.value.status?.slot == slot) {
                            val next = deviceItems().firstOrNull { it != slot }
                            if (next == null) { note("请至少保留一张展示图片"); return@launch }
                            ble.command("S$next")
                        }
                    }
                    ble.command(cmd)
                    if (cmd.startsWith("D")) {
                        val slot = cmd.substring(1).toInt()
                        invalidatePreview(slot)
                        _ui.update { it.copy(editSlot = 0, syncMessage = "图片已删除") }
                    }
                } else {
                    val refreshed = ble.refresh()
                    commitStatus(refreshed, gen)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (pageValid()) {
                    note(e.message ?: "设备没有确认，请重试")
                }
            } finally {
                _ui.update { it.copy(operation = false) }
            }
        }
    }

    fun testSpeed() {
        val st = _ui.value
        if (!st.connected || st.sending || st.operation || st.testing) return
        _ui.update { it.copy(sending = true, testing = true, testingRead = false, sentPercent = 0, speedResult = "") }
        viewModelScope.launch {
            try {
                var tries = 0
                while (polling && tries < 40) { delay(50L); tries++ }
                val start = System.currentTimeMillis()
                val frame = imageProcessor.prepareFrame(0, _ui.value.photos)
                val bytes = ble.benchmark(frame)
                _ui.update { it.copy(speedResult = formatUploadSpeedResult(bytes, System.currentTimeMillis() - start)) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _ui.update { it.copy(speedResult = e.message ?: "测速中断") }
            } finally {
                _ui.update { it.copy(testing = false, testingRead = false, sending = false) }
            }
        }
    }

    fun testReadSpeed() {
        val st = _ui.value
        if (!st.connected || st.sending || st.operation || st.testing) return
        _ui.update { it.copy(sending = true, testing = true, testingRead = true, sentPercent = 0, speedResult = "") }
        viewModelScope.launch {
            try {
                var tries = 0
                while (polling && tries < 40) { delay(50L); tries++ }
                val res = ble.benchmarkRead { pct ->
                    _ui.update { it.copy(sentPercent = pct) }
                }
                _ui.update {
                    it.copy(
                        speedResult = formatReadSpeedResult(
                            slot = res.slot,
                            bytes = res.bytes,
                            elapsedMs = res.elapsedMs,
                            packets = res.packets,
                            maxPayloadBytes = res.maxPayloadBytes,
                            modeLabel = when {
                                res.burst -> "流式"
                                res.direct -> "直读"
                                else -> "通知"
                            }
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _ui.update { it.copy(speedResult = e.message ?: "回读测速中断") }
            } finally {
                _ui.update { it.copy(testing = false, testingRead = false, sending = false) }
            }
        }
    }

    // ---------- 设备图库同步、改名、排序、删图 ----------

    fun openDeviceGallery() {
        _ui.update { it.copy(galleryOpen = true) }
        syncPictures()
    }

    fun openSlotEdit(slot: Int) {
        if (!_ui.value.metadata.containsKey(slot)) {
            note("请刷新预览后再管理")
            return
        }
        _ui.update {
            it.copy(
                slotDraft = it.metadata[slot]?.name?.takeIf { n -> n.isNotEmpty() } ?: "图片 $slot",
                editSlot = slot
            )
        }
    }

    fun updateSlotDraft(value: String) {
        _ui.update { it.copy(slotDraft = value.take(24)) }
    }

    fun closeSlotEditOrGallery() {
        val st = _ui.value
        if (st.editSlot > 0) {
            _ui.update { it.copy(editSlot = 0) }
            return
        }
        syncGeneration.incrementAndGet()
        if (st.replacing) closeDevice()
        else _ui.update { it.copy(galleryOpen = false) }
    }

    private fun invalidatePreview(slot: Int) {
        _ui.update {
            it.copy(
                previews = it.previews - slot,
                previewGifPaths = it.previewGifPaths - slot,
                g2CoverSlots = it.g2CoverSlots - slot,
                metadata = it.metadata - slot
            )
        }
    }

    private suspend fun persistDeviceMedia(
        dev: String,
        meta: PictureMeta?,
        slot: Int,
        result: DeviceThumbnailResult,
        isHd: Boolean
    ): Pair<String?, Boolean> = when (result.mediaKind) {
        DeviceSlotMediaKind.GIF_EMBEDDED -> {
            val bytes = result.gifBytes
            val path = if (bytes != null) {
                if (meta != null) {
                    galleryCache.saveGif(dev, meta, bytes)?.absolutePath
                } else {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = File(container.appContext.cacheDir, "slot_gif").apply { mkdirs() }
                            val f = File(dir, "slot_$slot.gif")
                            f.writeBytes(bytes)
                            f.absolutePath
                        }.getOrNull()
                    }
                }
            } else null
            path to false
        }
        DeviceSlotMediaKind.GIF_COVER_ONLY -> {
            if (meta != null) galleryCache.saveG2Marker(dev, meta)
            null to true
        }
        DeviceSlotMediaKind.STATIC -> {
            if (isHd && meta != null) galleryCache.clearMediaVariants(dev, meta)
            null to false
        }
    }

    private fun putMeta(meta: PictureMeta) {
        _ui.update { it.copy(metadata = it.metadata + (meta.slot to meta)) }
    }

    private fun putPreview(slot: Int, bmp: android.graphics.Bitmap) {
        _ui.update { it.copy(previews = it.previews + (slot to bmp)) }
    }

    private fun syncSessionValid(token: Int): Boolean {
        val cur = _ui.value
        return token == syncGeneration.get() && cur.connected && cur.galleryOpen
    }

    private fun updateSyncState(token: Int, update: (BadgeUiState) -> BadgeUiState): Boolean {
        synchronized(stateLock) {
            if (!syncSessionValid(token)) return false
            _ui.update(update)
            return true
        }
    }

    fun syncPictures(hd: Boolean = false) {
        val st = _ui.value
        if (st.operation || st.sending || !st.connected) return
        val token = syncGeneration.incrementAndGet()
        _ui.update { it.copy(operation = true) }
        viewModelScope.launch {
            try {
                var tries = 0
                while (polling && tries < 40) { delay(50L); tries++ }
                if (!syncSessionValid(token)) return@launch
                val refreshed = ble.refresh()
                commitStatus(refreshed, token)
                if (!syncSessionValid(token)) return@launch
                readOrderInternal()
                if (!syncSessionValid(token)) return@launch
                val ids = deviceItems()
                val dev = deviceId
                val entries = mutableListOf<PictureMeta>()
                var infoFailed = 0
                if (refreshed.metadata) {
                    for ((index, id) in ids.withIndex()) {
                        if (!syncSessionValid(token)) return@launch
                        updateSyncState(token) { it.copy(syncMessage = "核对图片 ${index + 1} / ${ids.size}") }
                        val m = try {
                            ble.info(id)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            infoFailed++
                            null
                        }
                        if (m == null) {
                            if (!syncSessionValid(token)) return@launch
                            continue
                        }
                        var needPreview = false
                        val metaCommitted = synchronized(stateLock) {
                            if (!syncSessionValid(token)) {
                                false
                            } else {
                                _ui.update { state ->
                                    val crcChanged = state.metadata[id]?.crc != m.crc
                                    state.copy(
                                        previews = if (crcChanged) state.previews - id else state.previews,
                                        previewGifPaths = if (crcChanged) state.previewGifPaths - id else state.previewGifPaths,
                                        g2CoverSlots = if (crcChanged) state.g2CoverSlots - id else state.g2CoverSlots,
                                        metadata = (if (crcChanged) state.metadata - id else state.metadata) + (m.slot to m)
                                    )
                                }
                                needPreview = !_ui.value.previews.containsKey(id)
                                true
                            }
                        }
                        if (!metaCommitted) return@launch
                        entries.add(m)
                        if (needPreview) {
                            val cached = try {
                                galleryCache.load(dev, m)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                null
                            }
                            if (cached != null) {
                                val cachedGifPath = galleryCache.loadGifFile(dev, m)?.absolutePath
                                val cachedG2 = cachedGifPath == null && galleryCache.hasG2Marker(dev, m)
                                val accepted = synchronized(stateLock) {
                                    if (!syncSessionValid(token)) {
                                        false
                                    } else {
                                        _ui.update {
                                            it.copy(
                                                previews = it.previews + (id to cached),
                                                previewGifPaths = if (cachedGifPath != null) {
                                                    it.previewGifPaths + (id to cachedGifPath)
                                                } else {
                                                    it.previewGifPaths - id
                                                },
                                                g2CoverSlots = if (cachedG2) {
                                                    it.g2CoverSlots + id
                                                } else {
                                                    it.g2CoverSlots - id
                                                }
                                            )
                                        }
                                        true
                                    }
                                }
                                if (!accepted) {
                                    if (!cached.isRecycled) cached.recycle()
                                    return@launch
                                }
                            } else if (!syncSessionValid(token)) {
                                return@launch
                            }
                        }
                    }
                    if (infoFailed == 0) {
                        try {
                            galleryCache.prune(dev, entries)
                        } catch (_: Throwable) {
                        }
                    }
                }

                val isSatisfied: (Int) -> Boolean = { id ->
                    val bmp = _ui.value.previews[id]
                    bmp != null && (!hd || isHdPreviewWidth(bmp.width))
                }
                val cachedCount = ids.count(isSatisfied)
                var fetchedCount = 0
                var failedCount = 0
                var lastError = ""

                if (!refreshed.thumbnail) {
                    failedCount = (ids.size - cachedCount).coerceAtLeast(0)
                    if (failedCount > 0) lastError = "当前固件不支持读取图片预览"
                } else if (hd && !refreshed.qr && !refreshed.thumbBurst) {
                    failedCount = (ids.size - cachedCount).coerceAtLeast(0)
                    if (failedCount > 0) lastError = "当前设备不支持高清读取"
                } else {
                    for ((index, id) in ids.withIndex()) {
                        if (!syncSessionValid(token)) return@launch
                        val already = synchronized(stateLock) {
                            syncSessionValid(token) && isSatisfied(id)
                        }
                        if (already) continue
                        updateSyncState(token) {
                            it.copy(
                                syncMessage = if (hd) {
                                    "读取高清（${index + 1} / ${ids.size}）"
                                } else {
                                    "读取中（已处理 $index / ${ids.size}）"
                                }
                            )
                        }
                        val metaForSlot = synchronized(stateLock) { _ui.value.metadata[id] }
                        val result = try {
                            ble.thumbnailResult(
                                slot = id,
                                full = hd,
                                expectedCrc = if (hd) metaForSlot?.crc.orEmpty() else "",
                                progress = if (hd) {
                                    { pct ->
                                        updateSyncState(token) {
                                            it.copy(syncMessage = "读取高清（${index + 1} / ${ids.size} · $pct%）")
                                        }
                                    }
                                } else null,
                                shouldContinue = { syncSessionValid(token) }
                            )
                        } catch (_: ThumbnailInterruptedException) {
                            return@launch
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Throwable) {
                            if (!syncSessionValid(token)) return@launch
                            failedCount++
                            lastError = (e.message?.takeIf { msg -> msg.isNotBlank() } ?: "读取失败")
                            null
                        }
                        if (result == null) continue
                        val bmp = result.bitmap
                        val isResultHd = isHdPreviewWidth(bmp.width)
                        val meta = synchronized(stateLock) { _ui.value.metadata[id] }
                        val media = persistDeviceMedia(dev, meta, id, result, isResultHd)
                        val accepted = synchronized(stateLock) {
                            if (!syncSessionValid(token)) {
                                false
                            } else {
                                _ui.update {
                                    it.copy(
                                        previews = it.previews + (id to bmp),
                                        previewGifPaths = when {
                                            media.first != null -> it.previewGifPaths + (id to media.first!!)
                                            isResultHd -> it.previewGifPaths - id
                                            else -> it.previewGifPaths
                                        },
                                        g2CoverSlots = when {
                                            media.second -> it.g2CoverSlots + id
                                            isResultHd -> it.g2CoverSlots - id
                                            else -> it.g2CoverSlots
                                        }
                                    )
                                }
                                true
                            }
                        }
                        if (!accepted) {
                            if (!bmp.isRecycled) bmp.recycle()
                            return@launch
                        }
                        fetchedCount++
                        if (meta != null) {
                            try {
                                galleryCache.save(dev, meta, bmp)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }

                val summary = formatGallerySyncSummary(
                    total = ids.size,
                    cached = cachedCount,
                    fetched = fetchedCount,
                    failed = failedCount,
                    lastError = lastError
                )
                updateSyncState(token) { it.copy(syncMessage = summary) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (syncSessionValid(token)) {
                    updateSyncState(token) { it.copy(syncMessage = e.message ?: "同步中断，可重试") }
                }
            } finally {
                _ui.update {
                    it.copy(
                        operation = false,
                        syncMessage = if (token != syncGeneration.get()) "" else it.syncMessage
                    )
                }
            }
        }
    }

    fun readOriginalHd(targetSlot: Int = _ui.value.editSlot) {
        val st = _ui.value
        val slot = targetSlot
        if (slot !in 1..24) return
        val meta = st.metadata[slot]
        if (st.operation || !st.connected) return
        val dev = deviceId
        val token = syncGeneration.get()
        val fromEditor = st.editSlot == slot && st.editSlot > 0
        _ui.update { it.copy(operation = true, hdProgress = 0) }
        viewModelScope.launch {
            val pageValid = {
                token == syncGeneration.get() && _ui.value.connected &&
                    _ui.value.galleryOpen && (!fromEditor || _ui.value.editSlot == slot)
            }
            try {
                val result = ble.thumbnailResult(
                    slot = slot,
                    full = true,
                    expectedCrc = meta?.crc.orEmpty(),
                    progress = { pct -> _ui.update { it.copy(hdProgress = pct) } },
                    shouldContinue = pageValid
                )
                val bmp = result.bitmap
                if (token != syncGeneration.get()) { bmp.recycle(); return@launch }
                val media = persistDeviceMedia(dev, meta, slot, result, isHd = true)
                synchronized(stateLock) {
                    if (token == syncGeneration.get()) {
                        _ui.update { st ->
                            val isCurrentHome = st.status?.slot == slot
                            st.copy(
                                previews = st.previews + (slot to bmp),
                                previewGifPaths = if (media.first != null) {
                                    st.previewGifPaths + (slot to media.first!!)
                                } else {
                                    st.previewGifPaths - slot
                                },
                                g2CoverSlots = if (media.second) {
                                    st.g2CoverSlots + slot
                                } else {
                                    st.g2CoverSlots - slot
                                },
                                lastImage = if (isCurrentHome) bmp else st.lastImage,
                                lastGifPath = if (isCurrentHome) media.first else st.lastGifPath
                            )
                        }
                    }
                }
                if (meta != null) galleryCache.save(dev, meta, bmp)
                if (pageValid()) note(
                    when (result.mediaKind) {
                        DeviceSlotMediaKind.GIF_EMBEDDED -> "已更新动图预览"
                        DeviceSlotMediaKind.GIF_COVER_ONLY -> "已更新大动图封面（蓝牙暂仅同步封面）"
                        DeviceSlotMediaKind.STATIC -> "已更新高清预览"
                    }
                )
            } catch (_: ThumbnailInterruptedException) {
                return@launch
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (pageValid()) note(e.message ?: "读取失败，已保留原预览")
            } finally {
                _ui.update { it.copy(hdProgress = -1, operation = false) }
            }
        }
    }

    fun renameDeviceItem() {
        val st = _ui.value
        val meta = st.metadata[st.editSlot] ?: return
        val name = st.slotDraft.trim()
        if (st.operation || !st.connected) return
        if (name.isEmpty() || name.toByteArray(Charsets.UTF_8).size > 72) {
            note("请输入有效名称，最多 72 字节")
            return
        }
        _ui.update { it.copy(operation = true) }
        viewModelScope.launch {
            try {
                ble.rename(meta, name)
                if (_ui.value.connected) {
                    putMeta(meta.copy(name = name))
                    _ui.update { it.copy(editSlot = 0) }
                    note("作品名称已更新")
                }
            } catch (_: Throwable) {
                note("改名未确认，请刷新后重试")
            } finally {
                _ui.update { it.copy(operation = false) }
            }
        }
    }

    fun moveDeviceItem(slot: Int, dir: Int) {
        val list = deviceItems().toMutableList()
        val i = list.indexOf(slot)
        val j = i + dir
        if (_ui.value.operation || i < 0 || j !in list.indices) return
        _ui.update { it.copy(operation = true) }
        viewModelScope.launch {
            try {
                list[i] = list[j]
                list[j] = slot
                ble.extension(BadgeProtocol.buildOrderCommand(list), BadgeProtocol.ACK_ORDER_SET)
                readOrderInternal()
                note("已更新轮播顺序")
            } catch (_: Throwable) {
                note("排序未确认，请刷新图库")
            } finally {
                _ui.update { it.copy(operation = false) }
            }
        }
    }

    fun requestDeleteDeviceItem(slot: Int) {
        if (_ui.value.operation || _ui.value.sending) return
        if (deviceItems().size <= 1) { note("请至少保留一张展示图片"); return }
        _ui.update {
            val slotTitle = it.metadata[slot]?.name?.takeIf { n -> n.isNotEmpty() } ?: "图片 $slot"
            it.copy(
                dialog = ConfirmDialogState(
                    title = "删除「$slotTitle」？",
                    message = "仅从吧唧删除，手机收藏不受影响。",
                    confirmLabel = "确认删除",
                    destructive = true,
                    onConfirm = { control("D$slot") }
                )
            )
        }
    }

    // ---------- 吧唧联网页 ----------

    private fun networkActive(gen: Int): Boolean =
        gen == networkGeneration.get() && _ui.value.networkPage && _ui.value.connected

    private fun beginNetworkOperation(
        extra: (BadgeUiState) -> BadgeUiState = { it }
    ): Long {
        val owner = ++networkOpSeq
        networkOpOwner = owner
        _ui.update { extra(it.copy(operation = true)) }
        return owner
    }

    private fun endNetworkOperation(owner: Long) {
        if (networkOpOwner != owner) return
        networkOpOwner = 0L
        _ui.update { it.copy(operation = false) }
    }

    fun openNetworkPage() {
        val gen = networkGeneration.incrementAndGet()
        _ui.update {
            it.copy(
                ssid = "",
                passphrase = "",
                networkInfo = "",
                nearby = emptyList(),
                scanHint = "",
                networkPage = true
            )
        }
        viewModelScope.launch {
            var tries = 0
            while (_ui.value.operation && networkActive(gen) && tries < 1200) {
                delay(50L)
                tries++
            }
            if (!networkActive(gen) || _ui.value.operation) return@launch
            beginNetworkRefresh(gen, requirePage = true)
        }
    }

    fun closeNetworkPage() {
        networkGeneration.incrementAndGet()
        _ui.update { it.copy(passphrase = "", networkPage = false) }
    }

    fun updateSsid(v: String) {
        _ui.update { it.copy(ssid = v.take(32), passphrase = "") }
    }

    fun updatePassphrase(v: String) {
        _ui.update { it.copy(passphrase = v.take(63)) }
    }

    fun selectNearbyNetwork(ap: NearbyNetwork) {
        if (!ap.secure) { note("暂不支持开放网络"); return }
        _ui.update { it.copy(ssid = ap.name, passphrase = "") }
    }

    private fun beginNetworkRefresh(gen: Int, requirePage: Boolean) {
        val st = _ui.value
        if (st.operation || !st.connected || gen != networkGeneration.get()) return
        if (requirePage && !st.networkPage) return
        val owner = beginNetworkOperation()
        viewModelScope.launch {
            val stillValid = {
                gen == networkGeneration.get() && _ui.value.connected &&
                    (!requirePage || _ui.value.networkPage)
            }
            try {
                val resp = ble.extension(BadgeProtocol.CMD_NET_STATUS, BadgeProtocol.ACK_NET_STATUS)
                if (stillValid()) {
                    _ui.update { it.copy(networkInfo = BadgeProtocol.parseWifiStatusLine(resp)) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (stillValid()) {
                    _ui.update { it.copy(networkInfo = "读取网络状态失败") }
                }
            } finally {
                endNetworkOperation(owner)
            }
        }
    }

    fun refreshNetworkStatus() {
        val st = _ui.value
        if (st.operation || !st.connected) return
        beginNetworkRefresh(networkGeneration.get(), requirePage = st.networkPage)
    }

    fun scanNetworks() {
        val st = _ui.value
        if (st.operation || !st.connected || st.bound.isEmpty() || !st.networkPage) return
        val gen = networkGeneration.get()
        val owner = beginNetworkOperation {
            it.copy(nearby = emptyList(), scanHint = "吧唧正在扫描附近网络…")
        }
        viewModelScope.launch {
            try {
                val old = ble.extension(BadgeProtocol.CMD_NET_SCAN, BadgeProtocol.ACK_NET_SCAN).split(' ').getOrNull(2).orEmpty()
                if (!networkActive(gen)) return@launch
                var current = ""
                var count = 1
                val rows = mutableListOf<NearbyNetwork>()
                var i = 0
                while (i < count) {
                    var line = "OK ap busy"
                    for (attempt in 0 until 15) {
                        if (line != "OK ap busy") break
                        if (attempt > 0) delay(500L)
                        if (!networkActive(gen)) return@launch
                        line = ble.extension("WL" + "%02d".format(Locale.ROOT, i), BadgeProtocol.ACK_NET_AP)
                    }
                    if (!networkActive(gen)) return@launch
                    val parsed = BadgeProtocol.parseWifiScanLine(line, old, current)
                    current = parsed.token
                    count = parsed.count
                    if (count == 0) break
                    val net = parsed.network
                    if (net != null && rows.none { it.name == net.name }) rows.add(net)
                    i++
                }
                if (networkActive(gen)) {
                    _ui.update {
                        it.copy(
                            nearby = rows,
                            scanHint = "发现 ${rows.size} 个网络 · 选择后需确认才会切换"
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (networkActive(gen)) {
                    _ui.update { it.copy(scanHint = "扫描未完成，请稍后重试") }
                }
            } finally {
                endNetworkOperation(owner)
            }
        }
    }

    fun requestJoinNetwork() {
        val st = _ui.value
        if (st.operation || st.ssid.isEmpty() || st.passphrase.isEmpty()) {
            note("请先选择网络并输入密码")
            return
        }
        _ui.update {
            it.copy(
                dialog = ConfirmDialogState(
                    title = "切换吧唧网络？",
                    message = "将连接 ${st.ssid}，语音服务可能暂时中断。",
                    confirmLabel = "确认切换",
                    onConfirm = { joinNetwork() }
                )
            )
        }
    }

    private fun joinNetwork() {
        val st = _ui.value
        if (!st.connected || st.operation || !st.networkPage || st.bound.isEmpty()) return
        val cmd = try {
            BadgeProtocol.buildWifiJoinCommand(st.ssid, st.passphrase)
        } catch (e: Throwable) {
            note(e.message ?: "网络名限 1–32 字节，密码限 8–63 字节")
            return
        }
        val gen = networkGeneration.get()
        val owner = beginNetworkOperation { it.copy(passphrase = "") }
        viewModelScope.launch {
            try {
                ble.extension(cmd, BadgeProtocol.ACK_NET_JOIN)
                if (networkActive(gen)) {
                    _ui.update { it.copy(networkInfo = "已提交，请稍后刷新确认联网结果") }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (networkActive(gen)) {
                    _ui.update { it.copy(networkInfo = "配网未确认，请检查蓝牙连接") }
                }
            } finally {
                endNetworkOperation(owner)
            }
        }
    }

    // ---------- 图库、多选、发送与本地作品管理 ----------

    fun setFilter(filter: Int) {
        _ui.update { it.copy(filter = filter, query = "") }
    }

    fun updateQuery(query: String) {
        _ui.update { it.copy(query = query) }
    }

    fun toggleSelecting() {
        if (_ui.value.selecting) endSelection()
        else _ui.update { it.copy(selecting = true) }
    }

    fun endSelection() {
        _ui.update { it.copy(selected = emptyList(), selecting = false, batchResult = "", batchIndex = 0) }
    }

    fun selectGalleryItem(id: Int) {
        val st = _ui.value
        if (st.operation || st.sending) return
        if (!st.selecting) {
            _ui.update { it.copy(detail = id) }
            return
        }
        val maxSlots = st.status?.available?.size ?: 24
        if (id in st.selected) {
            _ui.update { it.copy(selected = it.selected.filter { n -> n != id }, batchResult = "") }
        } else if (st.selected.size >= maxSlots) {
            note("超过设备当前容量")
        } else {
            _ui.update { it.copy(selected = it.selected + id, batchResult = "") }
        }
    }

    fun closeDetail() {
        if (!_ui.value.sending) _ui.update { it.copy(detail = -1) }
    }

    fun openRenameWork() {
        val id = _ui.value.detail
        if (id >= LocalWorksLogic.THEME_TITLES.size && !_ui.value.sending) {
            _ui.update { it.copy(draftName = LocalWorksLogic.workTitle(id, it.workNames), editingName = true) }
        }
    }

    fun updateDraftName(v: String) {
        _ui.update { it.copy(draftName = v.take(24)) }
    }

    fun cancelRenameWork() {
        _ui.update { it.copy(editingName = false) }
    }

    fun saveWorkName() {
        val st = _ui.value
        val id = st.detail
        if (!st.editingName || id < LocalWorksLogic.THEME_TITLES.size || id !in st.favorites) return
        val trimmed = st.draftName.trim()
        if (trimmed.isEmpty()) { note("作品名称不能为空"); return }
        viewModelScope.launch {
            try {
                worksRepo.renameWork(id, trimmed)
                _ui.update { cur ->
                    if (cur.detail == id && cur.editingName) cur.copy(editingName = false, query = "") else cur
                }
                note("名称已更新")
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("重命名失败，请重试")
            }
        }
    }

    fun setHomePreview(id: Int) {
        viewModelScope.launch {
            try {
                worksRepo.setChosen(id)
                _ui.update { it.copy(current = id) }
                if (_ui.value.detail == id) goTab(0)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("设置失败，请重试")
            }
        }
    }

    fun toggleFavoriteTheme(id: Int) {
        if (id !in LocalWorksLogic.THEME_TITLES.indices) return
        val op = ++favoriteOpSeq
        favoritePending++
        _ui.update { it.copy(favorites = LocalWorksLogic.toggleFavorite(it.favorites, id)) }
        viewModelScope.launch {
            try {
                val updated = worksRepo.toggleFavorite(id)
                favoritesFromDisk = updated
                if (op == favoriteOpSeq) {
                    _ui.update { it.copy(favorites = updated) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (op == favoriteOpSeq) {
                    _ui.update { it.copy(favorites = favoritesFromDisk) }
                }
                note("收藏失败，请重试")
            } finally {
                favoritePending = (favoritePending - 1).coerceAtLeast(0)
            }
        }
    }

    fun requestBatchDeleteSelected() {
        val st = _ui.value
        if (st.operation || st.sending || st.storageBusy) return
        val themeCount = LocalWorksLogic.THEME_TITLES.size
        val deletable = st.selected.filter { it >= themeCount && it in st.favorites }
        if (deletable.isEmpty()) {
            note("所选图片中没有可删除的自建作品")
            return
        }
        val fallback = if (st.current in deletable) "吧唧页预览将恢复默认主题图。" else ""
        _ui.update {
            it.copy(
                dialog = ConfirmDialogState(
                    title = "删除 ${deletable.size} 幅自建作品？",
                    message = "仅删除收藏中的自建裁剪作品，不影响预置主题图和相册原图。$fallback",
                    confirmLabel = "确认删除",
                    destructive = true,
                    onConfirm = { batchDeleteWorks(deletable) }
                )
            )
        }
    }

    private fun batchDeleteWorks(ids: List<Int>) {
        if (_ui.value.storageBusy) return
        _ui.update { it.copy(storageBusy = true) }
        viewModelScope.launch {
            try {
                val removed = worksRepo.deleteWorks(ids)
                if (removed > 0) {
                    WorkBitmapCache.clear()
                    endSelection()
                    note("已删除 $removed 幅自建作品")
                } else {
                    note("未删除任何作品")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("批量删除失败，请重试")
            } finally {
                _ui.update { it.copy(storageBusy = false) }
            }
        }
    }

    fun exportWorkToGallery(id: Int) {
        val st = _ui.value
        if (st.exporting || st.sending) return
        _ui.update { it.copy(exporting = true) }
        viewModelScope.launch {
            try {
                val title = LocalWorksLogic.workTitle(id, _ui.value.workNames)
                val isGif = LocalWorksLogic.isGifWork(id, _ui.value.photos)
                val png = imageProcessor.renderWorkExportPng(id, _ui.value.photos)
                val ok = imageProcessor.saveToSystemGallery(png, title, isGif = isGif)
                note(if (ok) "已保存到系统相册" else "保存失败，请检查存储空间")
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("导出图片失败，请重试")
            } finally {
                _ui.update { it.copy(exporting = false) }
            }
        }
    }

    fun shareWorkImage(id: Int) {
        val st = _ui.value
        if (st.exporting || st.sending) return
        _ui.update { it.copy(exporting = true) }
        viewModelScope.launch {
            try {
                val title = LocalWorksLogic.workTitle(id, _ui.value.workNames)
                val isGif = LocalWorksLogic.isGifWork(id, _ui.value.photos)
                val png = imageProcessor.renderWorkExportPng(id, _ui.value.photos)
                val file = imageProcessor.writeSharePng(png, title, isGif = isGif)
                _shareRequests.trySend(ShareRequest(file = file, title = title))
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("准备分享图片失败，请重试")
            } finally {
                _ui.update { it.copy(exporting = false) }
            }
        }
    }

    fun requestDeleteWork(id: Int) {
        if (id < LocalWorksLogic.THEME_TITLES.size || id !in _ui.value.favorites) return
        val fallback = if (_ui.value.current == id) "吧唧页预览将恢复默认主题图。" else ""
        _ui.update {
            it.copy(
                dialog = ConfirmDialogState(
                    title = "删除「${LocalWorksLogic.workTitle(id, it.workNames)}」？",
                    message = "仅删除收藏中的裁剪作品，不影响相册原图。$fallback",
                    confirmLabel = "确认删除",
                    destructive = true,
                    onConfirm = {
                        viewModelScope.launch {
                            try {
                                val ok = worksRepo.deleteWork(id)
                                if (ok) {
                                    if (_ui.value.detail == id) _ui.update { cur -> cur.copy(detail = -1) }
                                    note("作品已删除")
                                } else {
                                    note("删除失败，作品仍在收藏中")
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                note("删除失败，作品仍在收藏中")
                            }
                        }
                    }
                )
            )
        }
    }

    fun chooseSlotAndSend(id: Int) {
        val st = _ui.value
        if (st.sending || st.operation) return
        val isGif = LocalWorksLogic.isGifWork(id, st.photos)
        _ui.update { it.copy(operation = true) }
        viewModelScope.launch {
            try {
                preparedFrame = null
                preparedGifJpeg = null
                preparedGifBytes = null
                preparedCoverBitmap = null
                preparedId = -1
                if (isGif) {
                    val prep = try {
                        imageProcessor.prepareWofiG1Jpeg(id, _ui.value.photos)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Throwable) {
                        note(e.message ?: "读取动图失败")
                        return@launch
                    }
                    if (_ui.value.detail != id || _ui.value.deviceOpen) {
                        if (!prep.coverBitmap.isRecycled) prep.coverBitmap.recycle()
                        return@launch
                    }
                    preparedGifJpeg = prep.jpegBytes
                    preparedGifBytes = prep.gifBytes
                    preparedCoverBitmap = prep.coverBitmap
                    preparedId = id
                } else {
                    val frame = try {
                        imageProcessor.prepareFrame(id, _ui.value.photos)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Throwable) {
                        note(e.message ?: "读取图片失败")
                        return@launch
                    }
                    if (_ui.value.detail != id || _ui.value.deviceOpen) return@launch
                    preparedFrame = frame
                    preparedId = id
                }
                if (!_ui.value.connected) { openDevice(); return@launch }
                val gen = syncGeneration.get()
                val refreshed = ble.refresh()
                commitStatus(refreshed, gen)
                if (_ui.value.detail != id || _ui.value.deviceOpen) return@launch
                val free = refreshed.available.firstOrNull { BadgeProtocol.slotStateLabel(refreshed, it) == "空闲" }
                if (free != null) {
                    confirmSendToSlot(id, free)
                    return@launch
                }
                _ui.update { it.copy(replacing = true, galleryOpen = true, deviceOpen = true) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("读取槽位失败，请重新连接吧唧")
            } finally {
                _ui.update { it.copy(operation = false) }
            }
        }
    }

    fun confirmSendToSlot(id: Int, slot: Int) {
        val isFree = BadgeProtocol.slotStateLabel(_ui.value.status, slot) == "空闲"
        val tip = if (isFree) "使用空闲位置，不覆盖原图。" else "将覆盖该位置原有图片。"
        _ui.update {
            it.copy(
                dialog = ConfirmDialogState(
                    title = "发送「${LocalWorksLogic.workTitle(id, it.workNames)}」？",
                    message = "${it.selectedName} · 位置 $slot\n$tip",
                    confirmLabel = "确认发送",
                    onConfirm = {
                        if (_ui.value.deviceOpen) closeDevice()
                        sendImage(id, slot)
                    }
                )
            )
        }
    }

    private suspend fun saveChosenSafely(id: Int): Boolean = try {
        worksRepo.setChosen(id)
        true
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        false
    }

    private fun sendImage(id: Int, slot: Int) {
        val st = _ui.value
        if (!st.connected || st.sending || st.operation || st.detail != id) return
        stopBatch = false
        val isGif = LocalWorksLogic.isGifWork(id, st.photos)
        _ui.update { it.copy(sentPercent = 0, sending = true, transferBytes = 0) }
        viewModelScope.launch {
            val start = System.currentTimeMillis()
            try {
                if (isGif) {
                    val jpeg: ByteArray
                    val gifBytes: ByteArray
                    val coverBmp: Bitmap
                    if (preparedId == id && preparedGifJpeg != null && preparedGifBytes != null && preparedCoverBitmap != null) {
                        jpeg = preparedGifJpeg!!
                        gifBytes = preparedGifBytes!!
                        coverBmp = preparedCoverBitmap!!
                    } else {
                        val prep = imageProcessor.prepareWofiG1Jpeg(id, _ui.value.photos)
                        jpeg = prep.jpegBytes
                        gifBytes = prep.gifBytes
                        coverBmp = prep.coverBitmap
                    }
                    preparedGifJpeg = null
                    preparedGifBytes = null
                    preparedCoverBitmap = null
                    preparedId = -1
                    if (stopBatch) throw IllegalStateException("已停止")
                    invalidatePreview(slot)
                    val crc = ble.uploadJpeg(slot, jpeg)
                    rememberUploadGif(slot, id, crc, coverBmp, gifBytes)
                } else {
                    val frame = if (preparedId == id && preparedFrame != null) preparedFrame!!
                    else imageProcessor.prepareFrame(id, _ui.value.photos)
                    preparedFrame = null
                    preparedId = -1
                    if (stopBatch) throw IllegalStateException("已停止")
                    invalidatePreview(slot)
                    val crc = ble.upload(slot, frame)
                    rememberUpload(slot, id, crc, frame)
                }
                val chosenSaved = saveChosenSafely(id)
                _ui.update { it.copy(sending = false) }
                goTab(0)
                val sec = "%.1f".format(Locale.ROOT, (System.currentTimeMillis() - start) / 1000.0)
                note("已保存并选中 · $sec 秒")
                if (!chosenSaved) note("本地展示记录保存失败，请重试")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                note(e.message ?: "传输未完成")
            } finally {
                stopBatch = false
                _ui.update { it.copy(sending = false) }
            }
        }
    }

    fun planBatch() {
        val st = _ui.value
        if (st.operation || st.sending || st.selected.isEmpty()) return
        if (!st.connected) { openDevice(); return }
        _ui.update { it.copy(operation = true) }
        viewModelScope.launch {
            try {
                val gen = syncGeneration.get()
                val status = ble.refresh()
                commitStatus(status, gen)
                val cur = _ui.value
                if (!cur.selecting || cur.selected.isEmpty() || cur.deviceOpen) return@launch
                val ids = cur.selected.toList()
                for (id in ids) {
                    if (!LocalWorksLogic.isGifWork(id, cur.photos)) continue
                    val filename = LocalWorksLogic.workFilenameOf(id, cur.photos) ?: continue
                    val err = withContext(Dispatchers.IO) {
                        val file = worksRepo.workFile(filename)
                        if (file == null || !file.isFile) return@withContext "动图文件不存在"
                        if (file.length() > WofiGifCodec.G1_MAX_GIF_BYTES.toLong()) {
                            return@withContext "超过小动图蓝牙上限（64 KB），请移出后改用吧唧 Web 页面上传"
                        }
                        try {
                            WofiGifCodec.inspectForBadge(file.readBytes(), maxBytes = WofiGifCodec.G1_MAX_GIF_BYTES)
                            null
                        } catch (e: Throwable) {
                            e.message ?: "格式不受吧唧支持"
                        }
                    }
                    if (err != null) {
                        note("「${LocalWorksLogic.workTitle(id, cur.workNames)}」$err")
                        return@launch
                    }
                }
                val plan = BadgeProtocol.planBatchSlots(status, ids)
                val lines = plan.joinToString("\n") { p ->
                    "${LocalWorksLogic.workTitle(p.workId, cur.workNames)} → 槽位 ${p.slot}${if (p.isFree) "（空闲）" else "（覆盖）"}"
                }
                _ui.update {
                    it.copy(
                        dialog = ConfirmDialogState(
                            title = "发送 ${ids.size} 张到吧唧？",
                            message = "$lines\n\n按选择顺序发送，最后一张设为展示。",
                            confirmLabel = "确认发送",
                            onConfirm = { runBatch(ids, plan.map { p -> p.slot }) }
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                note(e.message ?: "读取槽位失败，请重新连接")
            } finally {
                _ui.update { it.copy(operation = false) }
            }
        }
    }

    private fun runBatch(ids: List<Int>, slots: List<Int>) {
        val st = _ui.value
        if (!st.connected || st.sending || !st.selecting || ids != st.selected) return
        stopBatch = false
        _ui.update { it.copy(sending = true, sentPercent = 0, batchIndex = 0, batchResult = "") }
        viewModelScope.launch {
            val start = System.currentTimeMillis()
            var completed = 0
            try {
                for (i in ids.indices) {
                    _ui.update { it.copy(batchIndex = i, sentPercent = 0, transferBytes = 0) }
                    if (stopBatch) throw IllegalStateException("已停止")
                    if (LocalWorksLogic.isGifWork(ids[i], _ui.value.photos)) {
                        val prep = imageProcessor.prepareWofiG1Jpeg(ids[i], _ui.value.photos)
                        if (stopBatch) {
                            if (!prep.coverBitmap.isRecycled) prep.coverBitmap.recycle()
                            throw IllegalStateException("已停止")
                        }
                        invalidatePreview(slots[i])
                        val crc = ble.uploadJpeg(slots[i], prep.jpegBytes, select = false)
                        rememberUploadGif(slots[i], ids[i], crc, prep.coverBitmap, prep.gifBytes)
                    } else {
                        val frame = imageProcessor.prepareFrame(ids[i], _ui.value.photos)
                        if (stopBatch) throw IllegalStateException("已停止")
                        invalidatePreview(slots[i])
                        if (stopBatch) throw IllegalStateException("已停止")
                        val crc = ble.upload(slots[i], frame, select = false)
                        rememberUpload(slots[i], ids[i], crc, frame)
                    }
                    completed++
                }
                try {
                    ble.command("S${slots.last()}")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    val failMsg = "已保存 $completed 张，切换未确认，请刷新设备图库"
                    _ui.update { it.copy(batchResult = failMsg) }
                    note(failMsg)
                    return@launch
                }
                val chosenSaved = saveChosenSafely(ids.last())
                val sec = ceil((System.currentTimeMillis() - start) / 1000.0).toInt()
                val msg = "已发送 $completed 张，用时 $sec 秒"
                _ui.update { it.copy(batchResult = msg) }
                note(msg)
                if (!chosenSaved) note("本地展示记录保存失败，请重试")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _ui.update { it.copy(batchResult = "已完成 $completed/${ids.size} 张。${e.message ?: "传输中断"}") }
            } finally {
                stopBatch = false
                _ui.update {
                    it.copy(
                        sending = false,
                        selected = ids.drop(completed),
                        batchIndex = 0,
                        sentPercent = 0
                    )
                }
            }
        }
    }

    fun cancelUpload() {
        stopBatch = true
        ble.cancel()
    }

    private suspend fun rememberUpload(slot: Int, id: Int, crc: String, frame: ByteArray) {
        if (_ui.value.status?.metadata != true || crc.isEmpty()) return
        val token = syncGeneration.get()
        val dev = deviceId
        val meta = PictureMeta(slot = slot, crc = crc, name = workName(id))
        try {
            ble.rename(meta, meta.name)
            if (token == syncGeneration.get()) putMeta(meta)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            note("图片已发送，名称未同步，可在设备图库改名")
        }
        try {
            val bmp = withContext(Dispatchers.Default) {
                imageProcessor.rgb565LeToBitmap(frame, JpegValidator.EDGE)
            }
            if (token == syncGeneration.get()) {
                _ui.update {
                    it.copy(
                        previews = it.previews + (slot to bmp),
                        previewGifPaths = it.previewGifPaths - slot,
                        g2CoverSlots = it.g2CoverSlots - slot,
                        lastImage = bmp,
                        lastGifPath = null
                    )
                }
            }
            galleryCache.save(dev, meta, bmp)
            galleryCache.clearMediaVariants(dev, meta)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            note("图片已发送，预览可稍后重新同步")
        }
    }

    private suspend fun rememberUploadGif(
        slot: Int,
        id: Int,
        crc: String,
        coverBmp: Bitmap,
        gifBytes: ByteArray
    ) {
        if (_ui.value.status?.metadata != true || crc.isEmpty()) return
        val token = syncGeneration.get()
        val dev = deviceId
        val meta = PictureMeta(slot = slot, crc = crc, name = workName(id))
        try {
            ble.rename(meta, meta.name)
            if (token == syncGeneration.get()) putMeta(meta)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            note("动图已发送，名称未同步，可在设备图库改名")
        }
        try {
            val gifPath = galleryCache.saveGif(dev, meta, gifBytes)?.absolutePath
            galleryCache.save(dev, meta, coverBmp)
            if (token == syncGeneration.get()) {
                _ui.update {
                    it.copy(
                        previews = it.previews + (slot to coverBmp),
                        previewGifPaths = if (gifPath != null) {
                            it.previewGifPaths + (slot to gifPath)
                        } else {
                            it.previewGifPaths - slot
                        },
                        g2CoverSlots = it.g2CoverSlots - slot,
                        lastImage = coverBmp,
                        lastGifPath = gifPath
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            note("动图已发送，预览可稍后重新同步")
        }
    }

    // ---------- 万人同频 ----------

    /** 打开「万人同频」面板，先让用户确认是否开启统一揭晓，再手动开始 30 秒会话。 */
    fun openCast(id: Int) {
        val st = _ui.value
        if (LocalWorksLogic.isGifWork(id, st.photos)) {
            note("万人同频暂不支持 GIF 动图")
            return
        }
        if (st.sending || st.operation || st.cropBusy) return
        closeCast()
        _ui.update {
            it.copy(
                castOpen = true,
                castPhase = "idle",
                castCode = "",
                castSeconds = 0,
                castCount = 0,
                castReady = 0,
                castDisplayOnly = false,
                castErrors = 0,
                castImageId = id
            )
        }
    }

    fun setCastTimedReveal(enabled: Boolean) {
        val st = _ui.value
        if (st.castPhase == "opening" || st.castPhase == "casting" || st.castPhase == "draining") return
        if (st.castTimedReveal != enabled) {
            _ui.update { it.copy(castTimedReveal = enabled) }
        }
    }

    fun startCast() {
        val st = _ui.value
        val id = st.castImageId
        if (!st.castOpen || id < 0 || st.sending || st.operation || st.cropBusy) return
        if (st.castPhase == "opening" || st.castPhase == "casting" || st.castPhase == "draining") return
        val revealMode = st.castTimedReveal
        val gen = castGeneration.incrementAndGet()
        val previous = activeCast
        activeCast = null
        _ui.update {
            it.copy(
                castPhase = "opening",
                castCode = "",
                castSeconds = 0,
                castCount = 0,
                castReady = 0,
                castDisplayOnly = false,
                castErrors = 0
            )
        }
        viewModelScope.launch {
            if (previous != null) {
                try {
                    previous.stopImmediate()
                } catch (_: Throwable) {
                }
            }
            var server: WifiCastServer? = null
            try {
                val frame = imageProcessor.prepareFrame(id, _ui.value.photos)
                if (gen != castGeneration.get()) return@launch
                // 优先压到图库单张上限 65,516 字节内（支持设备长按收藏），压不下再走最大 256 KiB 临时展示
                val compact = imageProcessor.encodeBaselineJpeg(frame, CastProtocol.GALLERY_JPEG_LIMIT_BYTES)
                val jpeg = compact ?: imageProcessor.encodeBaselineJpeg(frame, CastProtocol.MAX_JPEG_BYTES)
                    ?: throw IllegalStateException("encode")
                if (gen != castGeneration.get()) return@launch
                _ui.update { it.copy(castDisplayOnly = jpeg.size > CastProtocol.GALLERY_JPEG_LIMIT_BYTES) }
                val crc = JpegValidator.jpegCrc32UInt(jpeg)
                val instance = WifiCastServer(
                    onState = { s ->
                        if (gen == castGeneration.get()) {
                            _ui.update {
                                it.copy(
                                    castPhase = s.phase,
                                    castCode = s.code,
                                    castSeconds = s.seconds,
                                    castReady = s.ready,
                                    castCount = s.count,
                                    castErrors = s.errors
                                )
                            }
                        }
                    },
                    networkResolver = container.castNetworkResolver
                )
                server = instance
                activeCast = instance
                instance.start(jpeg, crc, reveal = revealMode)
                if (gen != castGeneration.get()) {
                    instance.stopImmediate()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (gen == castGeneration.get()) {
                    activeCast = null
                    try {
                        server?.stopImmediate()
                    } catch (_: Throwable) {
                    }
                    _ui.update { it.copy(castPhase = "failed") }
                }
            }
        }
    }

    /** 统一揭晓按钮：通知服务器只向已 READY 的设备发送 SHOW。 */
    fun showCast() {
        activeCast?.show()
    }

    /** 停止同频按钮：停止通告并排空在途连接，完成后由服务端状态回调推进到 done。 */
    fun stopCast() {
        val server = activeCast ?: return
        viewModelScope.launch { server.stop() }
    }

    fun closeCast() {
        if (!_ui.value.castOpen && activeCast == null) return
        castGeneration.incrementAndGet()
        val server = activeCast
        activeCast = null
        if (server != null) viewModelScope.launch(Dispatchers.IO) { server.stopImmediate() }
        _ui.update {
            it.copy(
                castOpen = false,
                castPhase = "idle",
                castCode = "",
                castSeconds = 0,
                castCount = 0,
                castReady = 0,
                castDisplayOnly = false,
                castErrors = 0,
                castImageId = -1
            )
        }
    }

    // ---------- 相册裁剪 ----------

    fun setCreationMode(mode: Int) {
        _ui.update { it.copy(creationMode = mode) }
    }

    fun loadCropFromUri(uri: Uri) {
        if (_ui.value.cropBusy) return
        val gen = cropGeneration.incrementAndGet()
        viewModelScope.launch {
            var loaded: Bitmap? = null
            try {
                val stagedGif = imageProcessor.stageGifDraftFromUri(uri)
                if (stagedGif != null) {
                    if (gen != cropGeneration.get()) {
                        runCatching { stagedGif.file.delete() }
                        return@launch
                    }
                    cropOriginalBitmap = null
                    _ui.update {
                        it.copy(
                            cropBitmap = null,
                            cropGifPath = stagedGif.file.absolutePath,
                            cropGifSizeBytes = stagedGif.sizeBytes,
                            cropRatio = 1f,
                            cropZoom = 1f,
                            cropShiftX = 0f,
                            cropShiftY = 0f,
                            cropRotation = 0f,
                            frameStyle = BadgeFrameStyle.NONE,
                            cropName = "",
                            cropTransformed = false
                        )
                    }
                    return@launch
                }
                val bmp = imageProcessor.decodeUriWithExif(uri)
                loaded = bmp
                if (gen != cropGeneration.get()) return@launch
                val ratio = bmp.width.toFloat() / bmp.height.toFloat()
                cropOriginalBitmap = bmp
                _ui.update {
                    it.copy(
                        cropBitmap = bmp,
                        cropGifPath = null,
                        cropGifSizeBytes = 0L,
                        cropRatio = ratio,
                        cropZoom = 1f,
                        cropShiftX = 0f,
                        cropShiftY = 0f,
                        cropRotation = 0f,
                        frameStyle = BadgeFrameStyle.NONE,
                        cropName = "",
                        cropTransformed = false
                    )
                }
                loaded = null
                runCatching { imageProcessor.clearCropGifDrafts() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: IllegalArgumentException) {
                if (gen == cropGeneration.get()) note(e.message ?: "图片加载失败，请重新选图")
            } catch (_: Throwable) {
                if (gen == cropGeneration.get()) note("图片加载失败，请重新选图")
            } finally {
                loaded?.let { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    fun loadSampleToCrop() {
        if (_ui.value.cropBusy) return
        val gen = cropGeneration.incrementAndGet()
        viewModelScope.launch {
            var loaded: Bitmap? = null
            try {
                val bmp = imageProcessor.decodeThemeBitmap(0)
                loaded = bmp
                if (gen != cropGeneration.get()) return@launch
                val ratio = bmp.width.toFloat() / bmp.height.toFloat()
                cropOriginalBitmap = bmp
                _ui.update {
                    it.copy(
                        cropBitmap = bmp,
                        cropGifPath = null,
                        cropGifSizeBytes = 0L,
                        cropRatio = ratio,
                        cropZoom = 1f,
                        cropShiftX = 0f,
                        cropShiftY = 0f,
                        cropRotation = 0f,
                        frameStyle = BadgeFrameStyle.NONE,
                        cropName = "",
                        cropTransformed = false
                    )
                }
                loaded = null
                runCatching { imageProcessor.clearCropGifDrafts() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (gen == cropGeneration.get()) note("图片加载失败")
            } finally {
                loaded?.let { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    fun useGeneratedForCrop() {
        if (_ui.value.cropBusy) return
        val bmp = _ui.value.generatedBitmap ?: return
        cropGeneration.incrementAndGet()
        val ratio = bmp.width.toFloat() / bmp.height.toFloat()
        cropOriginalBitmap = bmp
        _ui.update {
            it.copy(
                cropBitmap = bmp,
                cropGifPath = null,
                cropGifSizeBytes = 0L,
                cropRatio = ratio,
                cropZoom = 1f,
                cropShiftX = 0f,
                cropShiftY = 0f,
                cropRotation = 0f,
                frameStyle = BadgeFrameStyle.NONE,
                cropName = "",
                cropTransformed = false,
                creationMode = 0
            )
        }
        viewModelScope.launch { runCatching { imageProcessor.clearCropGifDrafts() } }
    }

    fun resetCrop() {
        if (_ui.value.cropBusy) return
        val orig = cropOriginalBitmap?.takeIf { !it.isRecycled }
        _ui.update { st ->
            if (orig != null) {
                st.copy(
                    cropBitmap = orig,
                    cropRatio = orig.width.toFloat() / orig.height.toFloat(),
                    cropZoom = 1f,
                    cropShiftX = 0f,
                    cropShiftY = 0f,
                    cropRotation = 0f,
                    cropTransformed = false
                )
            } else {
                st.copy(cropZoom = 1f, cropShiftX = 0f, cropShiftY = 0f, cropRotation = 0f)
            }
        }
    }

    fun commitCropTransform(zoom: Float, newX: Float, newY: Float) {
        _ui.update { st ->
            val clampedZoom = zoom.coerceIn(1f, 3f)
            val (sx, sy) = ImageProcessor.clampShiftForRotation(
                shiftX = newX,
                shiftY = newY,
                zoom = clampedZoom,
                ratio = st.cropRatio,
                rotationDegrees = st.cropRotation
            )
            st.copy(
                cropZoom = clampedZoom,
                cropShiftX = sx,
                cropShiftY = sy
            )
        }
    }

    fun moveCrop(newX: Float, newY: Float) {
        commitCropTransform(_ui.value.cropZoom, newX, newY)
    }

    fun resizeCrop(zoom: Float) {
        _ui.update { st ->
            val clamped = zoom.coerceIn(1f, 3f)
            val factor = clamped / st.cropZoom
            val (sx, sy) = ImageProcessor.clampShiftForRotation(
                shiftX = st.cropShiftX * factor,
                shiftY = st.cropShiftY * factor,
                zoom = clamped,
                ratio = st.cropRatio,
                rotationDegrees = st.cropRotation
            )
            st.copy(
                cropZoom = clamped,
                cropShiftX = sx,
                cropShiftY = sy
            )
        }
    }

    fun setCropRotation(degrees: Float) {
        if (_ui.value.cropBusy) return
        _ui.update { st ->
            val clamped = if (degrees.isFinite()) degrees.coerceIn(-180f, 180f) else 0f
            val normalized = if (clamped == -0f) 0f else clamped
            val (sx, sy) = ImageProcessor.clampShiftForRotation(
                shiftX = st.cropShiftX,
                shiftY = st.cropShiftY,
                zoom = st.cropZoom,
                ratio = st.cropRatio,
                rotationDegrees = normalized
            )
            st.copy(
                cropRotation = normalized,
                cropShiftX = sx,
                cropShiftY = sy
            )
        }
    }

    fun flipCropHorizontal() {
        val st = _ui.value
        val src = st.cropBitmap ?: return
        if (st.cropBusy || src.isRecycled) return
        val gen = cropGeneration.get()
        _ui.update { it.copy(cropBusy = true) }
        viewModelScope.launch {
            var transformed: Bitmap? = null
            try {
                val out = imageProcessor.transformBitmap(
                    source = src,
                    rotateDegrees = 0f,
                    flipHorizontal = true
                )
                transformed = out
                if (gen != cropGeneration.get()) return@launch
                val newRatio = out.width.toFloat() / out.height.toFloat()
                _ui.update { cur ->
                    // 水平翻转等价于镜像位移并取反旋转角，确保旋转后仍按屏幕左右翻转。
                    val flippedRot = when (val neg = -cur.cropRotation) {
                        -0f -> 0f
                        -180f -> 180f
                        else -> neg.coerceIn(-180f, 180f)
                    }
                    val (sx, sy) = ImageProcessor.clampShiftForRotation(
                        shiftX = -cur.cropShiftX,
                        shiftY = cur.cropShiftY,
                        zoom = cur.cropZoom,
                        ratio = newRatio,
                        rotationDegrees = flippedRot
                    )
                    cur.copy(
                        cropBitmap = out,
                        cropRatio = newRatio,
                        cropRotation = flippedRot,
                        cropShiftX = sx,
                        cropShiftY = sy,
                        cropTransformed = true
                    )
                }
                transformed = null
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (gen == cropGeneration.get()) note("图片变换失败，请重试")
            } finally {
                transformed?.let { if (!it.isRecycled) it.recycle() }
                _ui.update { it.copy(cropBusy = false) }
            }
        }
    }

    fun setFrameStyle(style: BadgeFrameStyle) {
        if (!_ui.value.cropBusy) _ui.update { it.copy(frameStyle = style) }
    }

    fun updateCropName(value: String) {
        if (!_ui.value.cropBusy) _ui.update { it.copy(cropName = value.take(24)) }
    }

    fun saveCroppedWork(sendImmediately: Boolean = false) {
        val st = _ui.value
        val gifPath = st.cropGifPath
        if (gifPath != null) {
            if (st.cropBusy) return
            _ui.update { it.copy(cropBusy = true) }
            viewModelScope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        val file = File(gifPath)
                        if (!file.isFile) throw IllegalStateException("GIF 草稿不存在")
                        val len = file.length()
                        if (len !in 6L..ImageProcessor.MAX_LOCAL_GIF_BYTES.toLong()) {
                            throw IllegalStateException("GIF 文件大小异常")
                        }
                        val data = file.readBytes()
                        if (!ImageProcessor.isGifHeader(data)) {
                            throw IllegalStateException("不是有效的 GIF 文件")
                        }
                        data
                    }
                    worksRepo.addWorkGif(bytes, st.cropName)
                    val persisted = worksRepo.stateFlow.first()
                    _ui.update { cur ->
                        cur.copy(
                            photos = persisted.photos,
                            workNames = persisted.workNames,
                            favorites = if (favoritePending > 0) cur.favorites else persisted.favorites,
                            cropName = "",
                            cropGifPath = null,
                            cropGifSizeBytes = 0L,
                            filter = 1
                        )
                    }
                    runCatching { imageProcessor.clearCropGifDrafts() }
                    goTab(1)
                    note("GIF 已保存到我的收藏")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    note("保存失败，请重试")
                } finally {
                    _ui.update { it.copy(cropBusy = false) }
                }
            }
            return
        }
        val src = st.cropBitmap ?: return
        if (st.cropBusy) return
        _ui.update { it.copy(cropBusy = true) }
        viewModelScope.launch {
            try {
                val png = imageProcessor.renderCroppedBadgePng(
                    source = src,
                    zoom = st.cropZoom,
                    ratio = st.cropRatio,
                    shiftX = st.cropShiftX,
                    shiftY = st.cropShiftY,
                    frameStyle = st.frameStyle,
                    rotationDegrees = st.cropRotation
                )
                val createdId = worksRepo.addWorkPng(png, st.cropName)
                val persisted = worksRepo.stateFlow.first()
                _ui.update { cur ->
                    cur.copy(
                        photos = persisted.photos,
                        workNames = persisted.workNames,
                        favorites = if (favoritePending > 0) cur.favorites else persisted.favorites,
                        cropName = "",
                        filter = 1
                    )
                }
                if (sendImmediately) {
                    _ui.update {
                        it.copy(
                            tab = 1,
                            detail = createdId,
                            query = "",
                            selecting = false,
                            selected = emptyList()
                        )
                    }
                    note("已保存，正在准备发送到吧唧")
                    chooseSlotAndSend(createdId)
                } else {
                    goTab(1)
                    note("已保存到我的收藏")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("保存失败，请重试")
            } finally {
                _ui.update { it.copy(cropBusy = false) }
            }
        }
    }

    // ---------- AI 配置与生图 ----------

    private fun loadAiConfig() {
        _ui.update { it.copy(configuring = true) }
        viewModelScope.launch {
            try {
                // 自定义配置与随包内置服务彻底分离：
                // savedUrl / savedModel / configured / aiModels 仅反映用户自己的配置；
                // 内置服务仅通过 presetAvailable 暴露给创作页直接调用，不在设置页展示任何信息。
                val persisted = worksRepo.stateFlow.first()
                val saved = aiVault.readService()
                val presetAvailable = AiPreset.isAvailable
                if (saved != null) {
                    savedUrl = saved.url
                    savedModel = saved.model
                    val models = LocalWorksLogic.addModelName(
                        LocalWorksLogic.normalizeModelNames(persisted.aiModels),
                        savedModel
                    )
                    val activeModel = persisted.activeAiModel
                        .takeIf { it in models }
                        ?: savedModel
                    if (models != persisted.aiModels) runCatching { worksRepo.setAiModels(models) }
                    if (activeModel != persisted.activeAiModel) {
                        runCatching { worksRepo.setActiveAiModel(activeModel) }
                    }
                    _ui.update {
                        it.copy(
                            configured = true,
                            presetAvailable = presetAvailable,
                            usePresetModel = false,
                            savedUrl = savedUrl,
                            model = savedModel,
                            aiModels = models,
                            activeModel = activeModel
                        )
                    }
                } else {
                    savedUrl = ""
                    savedModel = ""
                    _ui.update {
                        it.copy(
                            configured = false,
                            presetAvailable = presetAvailable,
                            usePresetModel = presetAvailable,
                            savedUrl = "",
                            model = "",
                            aiModels = emptyList(),
                            activeModel = ""
                        )
                    }
                }
            } catch (_: Throwable) {
                note("请解锁手机后重新打开应用")
            } finally {
                _ui.update { it.copy(configuring = false) }
            }
        }
    }

    fun showAiConfig() {
        val st = _ui.value
        if (st.configuring || st.generating) return
        cancelModelsFetch()
        _ui.update {
            it.copy(
                // 未配置自定义服务时保持空白，绝不带出内置服务的地址或模型名。
                address = savedUrl,
                model = "",
                draftAiModels = if (savedUrl.isNotEmpty()) st.aiModels else emptyList(),
                draftKey = "",
                fetchingModels = false,
                availableModels = emptyList(),
                modelsHint = "",
                settingsOpen = true
            )
        }
    }

    fun closeAiConfig() {
        cancelModelsFetch()
        _ui.update {
            it.copy(
                draftKey = "",
                draftAiModels = emptyList(),
                fetchingModels = false,
                availableModels = emptyList(),
                modelsHint = "",
                // 放弃未保存的草稿，模型名回到已保存值，保证创作页显示与实际请求一致。
                model = savedModel,
                settingsOpen = false
            )
        }
    }

    private fun cancelModelsFetch() {
        modelsToken.incrementAndGet()
        modelsJob?.cancel()
        modelsJob = null
    }

    fun updateAiAddress(v: String) {
        val prev = _ui.value.address
        if (prev != v) cancelModelsFetch()
        val prevEndpoint = AiProtocol.endpoint(prev)
        val nextEndpoint = AiProtocol.endpoint(v)
        val switchedServer = prevEndpoint.isNotEmpty() && nextEndpoint.isNotEmpty() && prevEndpoint != nextEndpoint
        _ui.update {
            val changed = it.address != v
            it.copy(
                address = v,
                draftAiModels = if (switchedServer) emptyList() else it.draftAiModels,
                fetchingModels = if (changed) false else it.fetchingModels,
                availableModels = if (changed) emptyList() else it.availableModels,
                modelsHint = if (changed) "" else it.modelsHint
            )
        }
    }

    fun updateAiModel(v: String) { _ui.update { it.copy(model = v.take(160)) } }
    fun updateAiDraftKey(v: String) { _ui.update { it.copy(draftKey = v) } }

    /** 将输入框里的模型名加入设置页草稿列表（保存后才会出现在创作页下拉框）。 */
    fun addDraftAiModel() {
        val normalized = _ui.value.model.trim()
        if (!LocalWorksLogic.isValidModelName(normalized)) {
            note("模型名称不能为空或包含空格，且不超过 ${LocalWorksLogic.MODEL_NAME_MAX_LENGTH} 个字符")
            return
        }
        _ui.update {
            it.copy(
                draftAiModels = LocalWorksLogic.addModelName(it.draftAiModels, normalized),
                model = ""
            )
        }
    }

    /** 勾选或取消勾选获取到的模型，决定是否添加到创作页下拉框。 */
    fun toggleDraftAiModel(modelId: String) {
        val normalized = modelId.trim()
        if (!LocalWorksLogic.isValidModelName(normalized)) return
        _ui.update { st ->
            val next = if (normalized in st.draftAiModels) {
                LocalWorksLogic.removeModelName(st.draftAiModels, normalized)
            } else {
                LocalWorksLogic.addModelName(st.draftAiModels, normalized)
            }
            st.copy(draftAiModels = next)
        }
    }

    /** 从设置页已添加模型草稿列表中移除指定模型。 */
    fun removeDraftAiModel(modelId: String) {
        val normalized = modelId.trim()
        _ui.update { st ->
            st.copy(draftAiModels = LocalWorksLogic.removeModelName(st.draftAiModels, normalized))
        }
    }

    // ---------- 创作页模型选择 ----------

    /** 切换创作页到随包内置的预置生图模型。 */
    fun selectPresetModel() {
        if (!_ui.value.presetAvailable) return
        _ui.update { it.copy(usePresetModel = true) }
    }

    /** 切换创作页当前使用的自定义生图模型（不改动已保存的服务配置）。 */
    fun selectActiveModel(model: String) {
        val normalized = model.trim()
        if (!LocalWorksLogic.isValidModelName(normalized)) return
        if (_ui.value.activeModel == normalized && !_ui.value.usePresetModel) return
        _ui.update { it.copy(activeModel = normalized, usePresetModel = false) }
        viewModelScope.launch {
            try {
                worksRepo.setActiveAiModel(normalized)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("模型切换保存失败，请重试")
            }
        }
    }

    fun setAiImageSize(size: AiImageSize) {
        _ui.update { it.copy(aiOptions = it.aiOptions.copy(size = size)) }
    }

    fun setAiImageShape(shape: AiImageShape) {
        _ui.update { it.copy(aiOptions = it.aiOptions.copy(shape = shape)) }
    }

    fun setAiWatermarkMode(mode: AiWatermarkMode) {
        _ui.update { it.copy(aiOptions = it.aiOptions.copy(watermark = mode)) }
    }

    fun setAiImageQuality(quality: AiImageQuality) {
        _ui.update { it.copy(aiOptions = it.aiOptions.copy(quality = quality)) }
    }

    fun fetchAiModels() {
        val st = _ui.value
        if (st.fetchingModels || st.configuring || st.generating) return
        val normalizedEndpoint = AiProtocol.endpoint(st.address)
        val modelsUrl = AiProtocol.modelsEndpoint(st.address)
        if (normalizedEndpoint.isEmpty() || modelsUrl.isEmpty()) {
            _ui.update { it.copy(modelsHint = "请先填写有效的 HTTPS 服务地址") }
            return
        }
        cancelModelsFetch()
        val token = modelsToken.get()
        _ui.update { it.copy(fetchingModels = true, modelsHint = "正在拉取模型列表…") }
        modelsJob = viewModelScope.launch {
            try {
                var key = st.draftKey.trim()
                if (key.isEmpty()) {
                    // 留空时仅沿用用户自己在同一地址下保存的密钥，绝不复用内置密钥。
                    val prev = aiVault.readService()
                    val reuse = if (prev != null && prev.url == normalizedEndpoint) prev.key else null
                    if (reuse == null) {
                        if (token == modelsToken.get()) {
                            _ui.update { it.copy(modelsHint = "请先填写 API Key（更换服务地址后需重新填写）") }
                        }
                        return@launch
                    }
                    key = reuse
                }
                if (!AiProtocol.isValidKey(key)) {
                    if (token == modelsToken.get()) {
                        _ui.update { it.copy(modelsHint = "请检查 API Key 长度与空格") }
                    }
                    return@launch
                }
                when (val res = aiClient.fetchModels(modelsUrl, key)) {
                    is ModelsResult.Success -> {
                        if (token != modelsToken.get()) return@launch
                        if (res.models.isEmpty()) {
                            _ui.update {
                                it.copy(
                                    availableModels = emptyList(),
                                    modelsHint = "服务端未返回可选模型，请直接手动填写"
                                )
                            }
                        } else {
                            val imageCount = res.models.count { AiProtocol.isLikelyImageModel(it) }
                            val summary = if (imageCount > 0) {
                                "已获取 ${res.models.size} 个模型（置顶 $imageCount 个生图），勾选添加到创作页"
                            } else {
                                "已获取 ${res.models.size} 个模型，勾选添加到创作页"
                            }
                            _ui.update {
                                it.copy(
                                    availableModels = res.models,
                                    modelsHint = summary
                                )
                            }
                        }
                    }
                    is ModelsResult.Failure -> {
                        if (token == modelsToken.get()) {
                            _ui.update { it.copy(modelsHint = res.message) }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (token == modelsToken.get()) {
                    _ui.update { it.copy(modelsHint = "获取模型列表失败，请检查网络或地址") }
                }
            } finally {
                if (token == modelsToken.get()) {
                    _ui.update { it.copy(fetchingModels = false) }
                }
            }
        }
    }

    fun updateIdea(v: String) { _ui.update { it.copy(idea = v.take(600)) } }
    fun toggleStyle(index: Int) {
        _ui.update { it.copy(styleIndex = if (it.styleIndex == index) -1 else index) }
    }

    fun applyAiConfig() {
        val st = _ui.value
        if (st.configuring) return
        val url = AiProtocol.endpoint(st.address)
        val typedModel = st.model.trim()
        if (url.isEmpty()) { note("请填写有效的 HTTPS 地址，不含参数"); return }
        if (typedModel.isNotEmpty() && !LocalWorksLogic.isValidModelName(typedModel)) {
            note("请填写正确的模型名称")
            return
        }
        val normalizedDrafts = LocalWorksLogic.normalizeModelNames(st.draftAiModels)
        val nextModels = if (typedModel.isNotEmpty()) {
            LocalWorksLogic.addModelName(normalizedDrafts, typedModel)
        } else {
            normalizedDrafts
        }
        if (nextModels.isEmpty()) {
            note("请至少添加或填写一个生图模型")
            return
        }
        val primaryModel = when {
            typedModel.isNotEmpty() -> typedModel
            st.activeModel in nextModels -> st.activeModel
            else -> nextModels.first()
        }
        _ui.update { it.copy(configuring = true) }
        viewModelScope.launch {
            try {
                var key = st.draftKey.trim()
                if (key.isEmpty()) {
                    // 留空时仅沿用用户自己在同一地址下保存的密钥，绝不复用内置密钥。
                    val prev = aiVault.readService()
                    val reuse = if (prev != null && prev.url == url) prev.key else null
                    if (reuse == null) {
                        note("首次配置或更换服务地址时请填写密钥")
                        return@launch
                    }
                    key = reuse
                }
                if (!AiProtocol.isValidKey(key)) { note("请检查密钥长度和空格"); return@launch }
                aiVault.storeService(AiServiceConfig(url = url, model = primaryModel, key = key))
                savedUrl = url
                savedModel = primaryModel
                _ui.update {
                    it.copy(
                        configured = true,
                        usePresetModel = false,
                        savedUrl = url,
                        feedback = "",
                        aiModels = nextModels,
                        draftAiModels = emptyList(),
                        activeModel = primaryModel
                    )
                }
                runCatching {
                    worksRepo.setAiModels(nextModels)
                    worksRepo.setActiveAiModel(primaryModel)
                }
                closeAiConfig()
                note("已安全保存，生成时才会验证密钥")
            } catch (_: Throwable) {
                note("安全存储写入失败，请解锁后重试")
            } finally {
                _ui.update { it.copy(configuring = false) }
            }
        }
    }

    fun requestClearAiService() {
        _ui.update {
            it.copy(
                dialog = ConfirmDialogState(
                    title = "清除 AI 服务设置？",
                    message = "将移除本机保存的密钥、地址和模型，不影响已有作品。",
                    confirmLabel = "确认清除",
                    destructive = true,
                    onConfirm = { clearAiService() }
                )
            )
        }
    }

    private fun clearAiService() {
        if (_ui.value.configuring) return
        _ui.update { it.copy(configuring = true) }
        viewModelScope.launch {
            try {
                aiVault.forgetService()
                val presetAvailable = AiPreset.isAvailable
                savedUrl = ""
                savedModel = ""
                _ui.update {
                    it.copy(
                        configured = false,
                        presetAvailable = presetAvailable,
                        usePresetModel = presetAvailable,
                        savedUrl = "",
                        aiModels = emptyList(),
                        draftAiModels = emptyList(),
                        activeModel = ""
                    )
                }
                runCatching {
                    worksRepo.setAiModels(emptyList())
                    worksRepo.setActiveAiModel("")
                }
                closeAiConfig()
                note("已清除本机 AI 配置")
            } catch (_: Throwable) {
                note("未能清除配置")
            } finally {
                _ui.update { it.copy(configuring = false) }
            }
        }
    }

    fun generateAiImage() {
        val st = _ui.value
        if (st.generating || st.cropBusy || st.configuring) return
        val usePreset = st.presetAvailable && (st.usePresetModel || !st.configured)
        if (!usePreset && !st.configured) { showAiConfig(); return }
        if (st.idea.trim().isEmpty()) { _ui.update { it.copy(feedback = "请先描述你想要的画面") }; return }
        val options = st.aiOptions
        val prompt = AiProtocol.buildPrompt(
            idea = st.idea,
            styleIndex = st.styleIndex,
            shape = options.shape,
            watermark = options.watermark
        )
        _ui.update { it.copy(generating = true, feedback = "正在生成（${options.size.shortLabel}），请稍候…") }
        viewModelScope.launch {
            try {
                val svc = if (usePreset) AiPreset.toServiceConfig() else aiVault.readService()
                if (svc == null || AiProtocol.endpoint(svc.url) != svc.url || (!usePreset && svc.url != savedUrl)) {
                    _ui.update {
                        it.copy(
                            feedback = if (usePreset) "内置生图服务暂不可用，请在设置中配置自定义服务" else "请重新配置 AI 服务"
                        )
                    }
                    return@launch
                }
                val effective = if (usePreset) {
                    svc
                } else {
                    // 创作页选中的模型优先；没有选中项时回退到配置里保存的模型
                    val chosenModel = st.activeModel.trim()
                        .takeIf { LocalWorksLogic.isValidModelName(it) }
                        ?: svc.model
                    svc.copy(model = chosenModel)
                }
                when (val res = aiClient.generate(effective, prompt, options) {
                    _ui.update { it.copy(feedback = "正在读取图片…") }
                }) {
                    is GenerateResult.Success -> _ui.update {
                        it.copy(generatedBitmap = res.bitmap, feedback = "已生成，点击下方按钮调整构图。")
                    }
                    is GenerateResult.Failure -> _ui.update { it.copy(feedback = res.message) }
                }
            } catch (_: Throwable) {
                _ui.update { it.copy(feedback = "网络异常或请求超时，请先核对用量再重试") }
            } finally {
                _ui.update { it.copy(generating = false) }
            }
        }
    }

    fun openPrivacyPage() {
        _ui.update { it.copy(privacyOpen = true) }
        refreshStorageStats()
    }

    fun closePrivacyPage() {
        if (_ui.value.storageBusy) return
        _ui.update { it.copy(privacyOpen = false) }
    }

    fun refreshStorageStats() {
        viewModelScope.launch {
            try {
                val stats = worksRepo.computeStorageStats(galleryCache, updatesDir())
                _ui.update { it.copy(storageStats = stats) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Ignore read failure; keep previous stats snapshot.
            }
        }
    }

    fun requestClearCache() {
        val st = _ui.value
        if (st.storageBusy || st.operation || st.sending) return
        if (st.updateDownloading) {
            note("正在下载更新，请稍后再清理")
            return
        }
        if (st.storageStats.clearableCacheBytes <= 0L) {
            note("暂无可清理缓存")
            return
        }
        _ui.update {
            it.copy(
                dialog = ConfirmDialogState(
                    title = "清理本机缓存？",
                    message = "将清理设备预览图缓存与已下载的安装包，不影响自建作品和设备配对。",
                    confirmLabel = "确认清理",
                    destructive = false,
                    onConfirm = { clearLocalCache() }
                )
            )
        }
    }

    private fun clearLocalCache() {
        val st = _ui.value
        if (st.storageBusy || st.updateDownloading) return
        _ui.update { it.copy(storageBusy = true) }
        viewModelScope.launch {
            try {
                galleryCache.clearAll()
                worksRepo.clearUpdateCache(updatesDir())
                loadedSlot = 0
                val stats = worksRepo.computeStorageStats(galleryCache, updatesDir())
                _ui.update { it.copy(previews = emptyMap(), storageStats = stats) }
                note("缓存已清理")
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("清理缓存失败，请重试")
            } finally {
                _ui.update { it.copy(storageBusy = false) }
            }
        }
    }

    fun requestClearAllWorks() {
        val st = _ui.value
        if (st.storageBusy || st.operation || st.sending || st.cropBusy) return
        val hasWorks = st.storageStats.workCount > 0 || st.photos.any { it.isNotEmpty() }
        if (!hasWorks) {
            note("暂无自建作品")
            return
        }
        _ui.update {
            it.copy(
                dialog = ConfirmDialogState(
                    title = "清空全部自建作品？",
                    message = "将删除从相册裁剪和 AI 保存的全部本机作品且无法恢复，不影响预置主题图库与已收藏的主题图。",
                    confirmLabel = "确认清空",
                    destructive = true,
                    onConfirm = { clearAllWorks() }
                )
            )
        }
    }

    private fun clearAllWorks() {
        if (_ui.value.storageBusy) return
        _ui.update { it.copy(storageBusy = true) }
        viewModelScope.launch {
            try {
                worksRepo.clearAllUserWorks()
                WorkBitmapCache.clear()
                val stats = worksRepo.computeStorageStats(galleryCache, updatesDir())
                _ui.update { it.copy(storageStats = stats) }
                note("已清空自建作品")
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                note("清空失败，请重试")
            } finally {
                _ui.update { it.copy(storageBusy = false) }
            }
        }
    }

    private fun updatesDir(): File = File(container.appContext.filesDir, "updates")

    fun checkUpdate(manual: Boolean = true) {
        val st = _ui.value
        if (st.updateChecking || st.updateDownloading) return
        _ui.update { it.copy(updateChecking = true) }
        viewModelScope.launch {
            try {
                when (val res = updateClient.fetchLatest(BuildConfig.VERSION_NAME)) {
                    is UpdateCheckResult.Success -> {
                        autoUpdateChecked = true
                        val release = res.release
                        val newer = UpdateProtocol.isNewerVersion(
                            release.version,
                            BuildConfig.VERSION_NAME
                        )
                        if (newer && !release.apkUrl.isNullOrEmpty()) {
                            _ui.update {
                                it.copy(
                                    updateChecking = false,
                                    updateChecked = true,
                                    updateRelease = release,
                                    updateDialogVisible = true
                                )
                            }
                        } else {
                            _ui.update {
                                it.copy(
                                    updateChecking = false,
                                    updateChecked = true,
                                    updateRelease = null,
                                    updateDialogVisible = false
                                )
                            }
                            if (manual) {
                                note(if (newer) "新版本暂未提供安装包" else "当前已是最新版本")
                            }
                        }
                    }
                    is UpdateCheckResult.Failure -> {
                        autoUpdateChecked = true
                        _ui.update { it.copy(updateChecking = false) }
                        if (manual) note(res.message)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                autoUpdateChecked = true
                _ui.update { it.copy(updateChecking = false) }
                if (manual) note("检查更新失败，请稍后重试")
            }
        }
    }

    fun dismissUpdateDialog() {
        if (_ui.value.updateDownloading) return
        _ui.update { it.copy(updateDialogVisible = false) }
    }

    fun downloadUpdate() {
        val st = _ui.value
        val release = st.updateRelease ?: return
        val url = release.apkUrl ?: return
        if (st.updateDownloading) return
        _ui.update { it.copy(updateDownloading = true, updateProgress = 0) }
        viewModelScope.launch {
            try {
                val dir = updatesDir()
                val dest = File(dir, "badge-update.apk")
                when (val res = updateClient.download(url, dest) { percent ->
                    _ui.update { cur ->
                        if (cur.updateDownloading) cur.copy(updateProgress = percent) else cur
                    }
                }) {
                    is DownloadResult.Success -> {
                        _ui.update {
                            it.copy(
                                updateDownloading = false,
                                updateProgress = 100,
                                updateDialogVisible = false,
                                updateRelease = null
                            )
                        }
                        _installRequests.trySend(res.file)
                    }
                    is DownloadResult.Failure -> {
                        _ui.update { it.copy(updateDownloading = false) }
                        note(res.message)
                    }
                }
            } catch (ce: CancellationException) {
                _ui.update { it.copy(updateDownloading = false) }
                throw ce
            } catch (_: Throwable) {
                _ui.update { it.copy(updateDownloading = false) }
                note("下载失败，请检查网络后重试")
            }
        }
    }

    private companion object {
        const val HOME_THUMB_RETRY_COOLDOWN_MS: Long = 15_000L
    }
}
