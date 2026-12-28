package com.pengtou.badgelite.data.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pengtou.badgelite.protocol.BadgeProtocol
import com.pengtou.badgelite.protocol.BondRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicLong

private val Context.badgePrefs: DataStore<Preferences> by preferencesDataStore(name = "badge_prefs")

enum class AppThemeMode(val storageKey: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    companion object {
        fun fromStorage(raw: String?): AppThemeMode =
            entries.firstOrNull { it.storageKey == raw } ?: SYSTEM
    }
}

data class LocalStorageStats(
    val workCount: Int = 0,
    val worksBytes: Long = 0L,
    val previewCacheCount: Int = 0,
    val previewCacheBytes: Long = 0L,
    val updateCacheBytes: Long = 0L
) {
    val clearableCacheBytes: Long get() = previewCacheBytes + updateCacheBytes
    val totalBytes: Long get() = worksBytes + previewCacheBytes + updateCacheBytes
}

enum class ThemeCategory(val label: String) {
    ALL("全部"),
    ANIME("角色"),
    SCENERY("光影氛围"),
    GRAPHIC("创意图案")
}

data class PersistedAppState(
    val chosen: Int = 0,
    val favorites: List<Int> = emptyList(),
    val photos: List<String> = emptyList(),
    val workNames: List<String> = emptyList(),
    val intervalSeconds: Int = 6,
    val trustedDevice: BondRef? = null,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    /** 用户保存过的生图模型列表（不含密钥，非敏感信息）。 */
    val aiModels: List<String> = emptyList(),
    /** 创作页当前选中的生图模型。 */
    val activeAiModel: String = ""
)

object LocalWorksLogic {
    val THEME_TITLES: List<String> = listOf(
        "术式反转 · 赫",
        "无下限 · 凝视",
        "领域前夜",
        "指尖的红",
        "银发与夜色",
        "最强，登场",
        "五条悟 · 成年立绘",
        "五条悟 · 眼罩特写",
        "五条悟 · 高专立绘",
        "五条悟 · 高专墨镜",
        "五条悟 · 剧场版立绘",
        "五条悟 · 剧场版特写",
        "极光夜幕",
        "霓虹日落",
        "深海微光",
        "樱花微风",
        "薄荷晨雾",
        "紫暮星云",
        "琥珀余晖",
        "青柠气泡",
        "霜蓝冰晶",
        "朱砂墨韵",
        "像素星河",
        "流光线条"
    )

    /** 新增预置图之前的历史主题数量；旧版本用户作品 ID 从该值开始编号。 */
    const val LEGACY_THEME_COUNT = 12

    fun themeCategoryOf(id: Int): ThemeCategory = when (id) {
        in 0 until LEGACY_THEME_COUNT -> ThemeCategory.ANIME
        in LEGACY_THEME_COUNT..18 -> ThemeCategory.SCENERY
        in 19 until THEME_TITLES.size -> ThemeCategory.GRAPHIC
        else -> ThemeCategory.ALL
    }

    fun filterThemeIds(category: ThemeCategory): List<Int> = when (category) {
        ThemeCategory.ALL -> THEME_TITLES.indices.toList()
        else -> THEME_TITLES.indices.filter { themeCategoryOf(it) == category }
    }

    /** 首页本地预览可滑动切换的作品列表：全部预置图 + 有效自建作品。 */
    fun previewableIds(photos: List<String>): List<Int> {
        val result = ArrayList<Int>(THEME_TITLES.size + photos.size)
        for (i in THEME_TITLES.indices) result.add(i)
        photos.forEachIndexed { idx, filename ->
            if (isValidWorkFilename(filename)) {
                result.add(THEME_TITLES.size + idx)
            }
        }
        return result
    }

    data class MigratedThemeRefs(
        val chosen: Int,
        val favorites: List<Int>
    )

    /**
     * 预置图数量增加后，把旧版本用户作品的 ID（>= [oldThemeCount]）整体后移 [delta]，
     * 避免与新插入的预置图 ID 冲突；主题 ID 不受影响。
     */
    fun migrateThemeReferences(
        chosen: Int,
        favorites: List<Int>,
        oldThemeCount: Int,
        delta: Int
    ): MigratedThemeRefs {
        if (delta <= 0 || oldThemeCount <= 0) return MigratedThemeRefs(chosen, favorites)
        fun shift(id: Int) = if (id >= oldThemeCount) id + delta else id
        return MigratedThemeRefs(shift(chosen), favorites.map(::shift))
    }

    private val WORK_FILENAME_REGEX = Regex("^art_[0-9]+\\.(png|gif)$")

    fun isValidWorkFilename(name: String?): Boolean =
        name != null && WORK_FILENAME_REGEX.matches(name)

    fun isGifWorkFilename(name: String?): Boolean =
        isValidWorkFilename(name) && name!!.endsWith(".gif")

    fun workFilenameOf(id: Int, photos: List<String>): String? {
        if (id < THEME_TITLES.size) return null
        return photos.getOrNull(id - THEME_TITLES.size)?.takeIf { isValidWorkFilename(it) }
    }

    fun isGifWork(id: Int, photos: List<String>): Boolean =
        isGifWorkFilename(workFilenameOf(id, photos))

    fun workTitle(id: Int, workNames: List<String>): String {
        if (id in THEME_TITLES.indices) return THEME_TITLES[id]
        if (id < THEME_TITLES.size) return ""
        val custom = workNames.getOrNull(id - THEME_TITLES.size).orEmpty()
        return custom.ifEmpty { "我的作品 ${id - THEME_TITLES.size + 1}" }
    }

    /**
     * User work IDs are `THEME_TITLES.size + index`. Deleting a work preserves an empty string slot
     * in `photos` and `workNames` so existing IDs of other works never drift.
     */
    fun markDeletedSlot(list: List<String>, id: Int): List<String> {
        val index = id - THEME_TITLES.size
        if (index !in list.indices) return list
        return list.toMutableList().apply { this[index] = "" }
    }

    /** Adds [id] to the front when absent, or removes every occurrence when present. */
    fun toggleFavorite(list: List<Int>, id: Int): List<Int> {
        val distinct = list.distinct()
        return if (id in distinct) distinct.filter { it != id } else listOf(id) + distinct
    }

    /** 模型名上限，与 AI 设置页的输入限制保持一致。 */
    const val MODEL_NAME_MAX_LENGTH = 160

    /** 模型名不能为空、不能含空白字符（OpenAI 兼容接口的 model 字段不允空格）。 */
    fun isValidModelName(name: String): Boolean =
        name.isNotEmpty() &&
            name.length <= MODEL_NAME_MAX_LENGTH &&
            !name.any { it.isWhitespace() }

    /** 去空白、去重、丢弃非法项，保持原有顺序。 */
    fun normalizeModelNames(models: List<String>): List<String> =
        models.asSequence()
            .map { it.trim() }
            .filter { isValidModelName(it) }
            .distinct()
            .toList()

    /** 追加一个模型：已存在则原样返回，否则加到末尾。 */
    fun addModelName(existing: List<String>, name: String): List<String> {
        val normalized = name.trim()
        if (!isValidModelName(normalized)) return existing
        return if (normalized in existing) existing else existing + normalized
    }

    fun removeModelName(existing: List<String>, name: String): List<String> {
        val normalized = name.trim()
        return if (normalized in existing) existing.filterNot { it == normalized } else existing
    }
}

class LocalWorksRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val filesDir: File
) {
    constructor(context: Context) : this(
        dataStore = context.applicationContext.badgePrefs,
        filesDir = context.applicationContext.filesDir
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val workMutex = Mutex()

    val stateFlow: Flow<PersistedAppState> = dataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map { prefs ->
            PersistedAppState(
                chosen = (prefs[KEY_CHOSEN] ?: 0).coerceAtLeast(0),
                favorites = parseIntList(prefs[KEY_FAVORITES]),
                photos = parseStringList(prefs[KEY_PHOTOS]),
                workNames = parseStringList(prefs[KEY_WORK_NAMES]),
                intervalSeconds = (prefs[KEY_INTERVAL] ?: DEFAULT_INTERVAL_SECONDS)
                    .coerceIn(1, MAX_INTERVAL_SECONDS),
                trustedDevice = parseBondRef(prefs[KEY_TRUSTED_DEVICE]),
                themeMode = AppThemeMode.fromStorage(prefs[KEY_THEME_MODE]),
                aiModels = LocalWorksLogic.normalizeModelNames(parseStringList(prefs[KEY_AI_MODELS])),
                activeAiModel = prefs[KEY_AI_ACTIVE_MODEL]?.trim().orEmpty()
            )
        }

    suspend fun readTrustedDevice(): BondRef? = stateFlow.first().trustedDevice

    /**
     * 预置图数量变化后迁移本机持久化的 ID 引用（幂等）。
     * 旧版本没有 themeCount 键，按 [LocalWorksLogic.LEGACY_THEME_COUNT] 处理。
     */
    suspend fun migrateThemeOffsets() {
        workMutex.withLock {
            dataStore.edit { prefs ->
                val current = LocalWorksLogic.THEME_TITLES.size
                val stored = prefs[KEY_THEME_COUNT] ?: LocalWorksLogic.LEGACY_THEME_COUNT
                if (stored == current) return@edit
                if (stored !in 1..current) {
                    prefs[KEY_THEME_COUNT] = current
                    return@edit
                }
                val oldChosen = prefs[KEY_CHOSEN] ?: 0
                val oldFavorites = parseIntList(prefs[KEY_FAVORITES])
                val migrated = LocalWorksLogic.migrateThemeReferences(
                    oldChosen,
                    oldFavorites,
                    stored,
                    current - stored
                )
                prefs[KEY_FAVORITES] = json.encodeToString(migrated.favorites)
                if (oldChosen >= stored) prefs[KEY_CHOSEN] = migrated.chosen
                prefs[KEY_THEME_COUNT] = current
            }
        }
    }

    suspend fun saveTrustedDevice(ref: BondRef?) {
        dataStore.edit { prefs ->
            if (ref == null || !BadgeProtocol.isValidMac(ref.id)) {
                prefs.remove(KEY_TRUSTED_DEVICE)
            } else {
                prefs[KEY_TRUSTED_DEVICE] = json.encodeToString(BondRef.serializer(), ref)
            }
        }
    }

    suspend fun setChosen(id: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_CHOSEN] = id.coerceAtLeast(0)
        }
    }

    suspend fun setFavorites(ids: List<Int>) {
        workMutex.withLock {
            dataStore.edit { prefs ->
                prefs[KEY_FAVORITES] = json.encodeToString(ids.distinct())
            }
        }
    }

    suspend fun toggleFavorite(id: Int): List<Int> = workMutex.withLock {
        var updated: List<Int> = emptyList()
        dataStore.edit { prefs ->
            updated = LocalWorksLogic.toggleFavorite(parseIntList(prefs[KEY_FAVORITES]), id)
            prefs[KEY_FAVORITES] = json.encodeToString(updated)
        }
        updated
    }

    suspend fun setIntervalSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(1, MAX_INTERVAL_SECONDS)
        dataStore.edit { prefs ->
            prefs[KEY_INTERVAL] = clamped
        }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = mode.storageKey
        }
    }

    /** 覆盖保存用户自己的生图模型列表（自动去重、丢弃非法项）。 */
    suspend fun setAiModels(models: List<String>) {
        dataStore.edit { prefs ->
            prefs[KEY_AI_MODELS] = json.encodeToString(LocalWorksLogic.normalizeModelNames(models))
        }
    }

    /** 保存创作页当前选中的生图模型；非法名称视为清空选择。 */
    suspend fun setActiveAiModel(model: String) {
        dataStore.edit { prefs ->
            val trimmed = model.trim()
            if (LocalWorksLogic.isValidModelName(trimmed)) {
                prefs[KEY_AI_ACTIVE_MODEL] = trimmed
            } else {
                prefs.remove(KEY_AI_ACTIVE_MODEL)
            }
        }
    }

    fun workFile(filename: String): File? {
        if (!LocalWorksLogic.isValidWorkFilename(filename)) return null
        return File(filesDir, filename)
    }

    suspend fun addWorkPng(pngBytes: ByteArray, customName: String = ""): Int =
        addWorkBytes(pngBytes, "png", customName)

    suspend fun addWorkGif(gifBytes: ByteArray, customName: String = ""): Int =
        addWorkBytes(gifBytes, "gif", customName)

    private suspend fun addWorkBytes(bytes: ByteArray, ext: String, customName: String = ""): Int = workMutex.withLock {
        require(ext == "png" || ext == "gif") { "Unsupported work format: $ext" }
        require(bytes.isNotEmpty()) { "${ext.uppercase()} data must not be empty" }
        val trimmedName = customName.trim().take(24)
        val filename = withContext(Dispatchers.IO) {
            if (!filesDir.exists() && !filesDir.mkdirs()) {
                throw IOException("Cannot create filesDir")
            }
            var ts = System.currentTimeMillis()
            var name = "art_$ts.$ext"
            var target = File(filesDir, name)
            while (target.exists()) {
                ts++
                name = "art_$ts.$ext"
                target = File(filesDir, name)
            }
            val tmpFile = File(filesDir, "$name.${System.nanoTime()}_${tempSeq.incrementAndGet()}.tmp")
            var temp: File? = null
            try {
                FileChannel.open(
                    tmpFile.toPath(),
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
                ).use { channel ->
                    temp = tmpFile
                    val buffer = ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) {
                        channel.write(buffer)
                    }
                    channel.force(true)
                }
                currentCoroutineContext().ensureActive()
                if (!tmpFile.renameTo(target)) {
                    Files.move(tmpFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                temp = null
                name
            } finally {
                temp?.let { runCatching { it.delete() } }
            }
        }

        var createdId = -1
        try {
            withContext(NonCancellable) {
                dataStore.edit { prefs ->
                    val photos = parseStringList(prefs[KEY_PHOTOS]).toMutableList()
                    val slotIndex = photos.size
                    createdId = LocalWorksLogic.THEME_TITLES.size + slotIndex
                    photos.add(filename)
                    prefs[KEY_PHOTOS] = json.encodeToString(photos)
                    if (trimmedName.isNotEmpty()) {
                        val names = parseStringList(prefs[KEY_WORK_NAMES]).toMutableList()
                        while (names.size <= slotIndex) names.add("")
                        names[slotIndex] = trimmedName
                        prefs[KEY_WORK_NAMES] = json.encodeToString(names)
                    }
                    val favs = parseIntList(prefs[KEY_FAVORITES]).filter { it != createdId }
                    prefs[KEY_FAVORITES] = json.encodeToString(listOf(createdId) + favs)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { File(filesDir, filename).delete() }
            }
            throw e
        }
        createdId
    }

    suspend fun renameWork(id: Int, newName: String) {
        val trimmed = newName.trim()
        if (id < LocalWorksLogic.THEME_TITLES.size || trimmed.isEmpty()) return
        workMutex.withLock {
            dataStore.edit { prefs ->
                val photos = parseStringList(prefs[KEY_PHOTOS])
                val index = id - LocalWorksLogic.THEME_TITLES.size
                if (index !in photos.indices || !LocalWorksLogic.isValidWorkFilename(photos[index])) {
                    return@edit
                }
                val names = parseStringList(prefs[KEY_WORK_NAMES]).toMutableList()
                while (names.size <= index) names.add("")
                names[index] = trimmed
                prefs[KEY_WORK_NAMES] = json.encodeToString(names)
            }
        }
    }

    suspend fun deleteWork(id: Int): Boolean = workMutex.withLock {
        if (id < LocalWorksLogic.THEME_TITLES.size) return@withLock false
        val snapshot = stateFlow.first()
        if (id !in snapshot.favorites) return@withLock false
        val filename = snapshot.photos.getOrNull(id - LocalWorksLogic.THEME_TITLES.size)
        if (!LocalWorksLogic.isValidWorkFilename(filename)) return@withLock false
        val file = workFile(filename!!) ?: return@withLock false

        val deleted = withContext(Dispatchers.IO) {
            try {
                if (file.exists()) file.delete() else true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        if (!deleted) return@withLock false

        withContext(NonCancellable) {
            dataStore.edit { prefs ->
                val currentPhotos = parseStringList(prefs[KEY_PHOTOS])
                val updatedPhotos = LocalWorksLogic.markDeletedSlot(currentPhotos, id)
                prefs[KEY_PHOTOS] = json.encodeToString(updatedPhotos)

                val currentNames = parseStringList(prefs[KEY_WORK_NAMES])
                val updatedNames = LocalWorksLogic.markDeletedSlot(currentNames, id)
                if (updatedNames != currentNames) {
                    prefs[KEY_WORK_NAMES] = json.encodeToString(updatedNames)
                }

                val currentFavs = parseIntList(prefs[KEY_FAVORITES])
                prefs[KEY_FAVORITES] = json.encodeToString(currentFavs.filter { it != id })

                if ((prefs[KEY_CHOSEN] ?: 0) == id) {
                    prefs[KEY_CHOSEN] = 0
                }
            }
        }
        true
    }

    /** 批量删除用户自建作品（忽略预置图与无效编号），返回实际删除数量。 */
    suspend fun deleteWorks(ids: List<Int>): Int = workMutex.withLock {
        val themeCount = LocalWorksLogic.THEME_TITLES.size
        val targets = ids.distinct().filter { it >= themeCount }
        if (targets.isEmpty()) return@withLock 0
        val snapshot = stateFlow.first()
        val deletedIds = mutableSetOf<Int>()

        for (id in targets) {
            if (id !in snapshot.favorites) continue
            val filename = snapshot.photos.getOrNull(id - themeCount)
            if (!LocalWorksLogic.isValidWorkFilename(filename)) continue
            val file = workFile(filename!!) ?: continue
            val ok = withContext(Dispatchers.IO) {
                try {
                    if (file.exists()) file.delete() else true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            if (ok) deletedIds.add(id)
        }
        if (deletedIds.isEmpty()) return@withLock 0

        withContext(NonCancellable) {
            dataStore.edit { prefs ->
                var updatedPhotos = parseStringList(prefs[KEY_PHOTOS])
                var updatedNames = parseStringList(prefs[KEY_WORK_NAMES])
                for (id in deletedIds) {
                    updatedPhotos = LocalWorksLogic.markDeletedSlot(updatedPhotos, id)
                    updatedNames = LocalWorksLogic.markDeletedSlot(updatedNames, id)
                }
                prefs[KEY_PHOTOS] = json.encodeToString(updatedPhotos)
                prefs[KEY_WORK_NAMES] = json.encodeToString(updatedNames)
                val currentFavs = parseIntList(prefs[KEY_FAVORITES])
                prefs[KEY_FAVORITES] = json.encodeToString(currentFavs.filter { it !in deletedIds })
                if ((prefs[KEY_CHOSEN] ?: 0) in deletedIds) {
                    prefs[KEY_CHOSEN] = 0
                }
            }
        }
        deletedIds.size
    }

    suspend fun computeStorageStats(
        galleryCache: GalleryCache,
        updatesDir: File
    ): LocalStorageStats = withContext(Dispatchers.IO) {
        val snapshot = stateFlow.first()
        var workCount = 0
        var worksBytes = 0L
        for (filename in snapshot.photos) {
            val file = workFile(filename) ?: continue
            if (file.isFile) {
                workCount++
                worksBytes += file.length().coerceAtLeast(0L)
            }
        }
        val (previewCount, previewBytes) = galleryCache.cacheStatsSync()
        var updateBytes = 0L
        if (updatesDir.isDirectory) {
            updatesDir.listFiles()?.forEach { file ->
                if (file.isFile && (file.name.endsWith(".apk") || file.name.endsWith(".tmp"))) {
                    updateBytes += file.length().coerceAtLeast(0L)
                }
            }
        }
        LocalStorageStats(
            workCount = workCount,
            worksBytes = worksBytes,
            previewCacheCount = previewCount,
            previewCacheBytes = previewBytes,
            updateCacheBytes = updateBytes
        )
    }

    suspend fun clearUpdateCache(updatesDir: File): Int = withContext(Dispatchers.IO) {
        if (!updatesDir.isDirectory) return@withContext 0
        var removed = 0
        updatesDir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".apk") || file.name.endsWith(".tmp"))) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    removed++
                }
            }
        }
        removed
    }

    /**
     * 清空所有用户自建作品（相册裁剪 / AI 保存），保留预置主题图库与已收藏的主题图。
     */
    suspend fun clearAllUserWorks(): Int = workMutex.withLock {
        val snapshot = stateFlow.first()
        val themeCount = LocalWorksLogic.THEME_TITLES.size
        var removed = 0
        withContext(Dispatchers.IO) {
            for (filename in snapshot.photos) {
                val file = workFile(filename) ?: continue
                if (file.isFile && runCatching { file.delete() }.getOrDefault(false)) {
                    removed++
                }
            }
        }
        withContext(NonCancellable) {
            dataStore.edit { prefs ->
                prefs[KEY_PHOTOS] = json.encodeToString(emptyList<String>())
                prefs[KEY_WORK_NAMES] = json.encodeToString(emptyList<String>())
                val keptFavs = parseIntList(prefs[KEY_FAVORITES]).filter { it in 0 until themeCount }
                prefs[KEY_FAVORITES] = json.encodeToString(keptFavs)
                if ((prefs[KEY_CHOSEN] ?: 0) >= themeCount) {
                    prefs[KEY_CHOSEN] = 0
                }
            }
        }
        removed
    }

    private fun parseIntList(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<Int>>(raw) }.getOrDefault(emptyList())
    }

    private fun parseStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
    }

    private fun parseBondRef(raw: String?): BondRef? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val ref = json.decodeFromString(BondRef.serializer(), raw)
            if (BadgeProtocol.isValidMac(ref.id)) ref else null
        }.getOrNull()
    }

    companion object {
        private const val DEFAULT_INTERVAL_SECONDS = 6
        private const val MAX_INTERVAL_SECONDS = 3600
        private val tempSeq = AtomicLong(0L)

        private val KEY_CHOSEN = intPreferencesKey("chosen")
        private val KEY_FAVORITES = stringPreferencesKey("favorites")
        private val KEY_PHOTOS = stringPreferencesKey("photos")
        private val KEY_WORK_NAMES = stringPreferencesKey("workNames")
        private val KEY_INTERVAL = intPreferencesKey("badgeIntervalSeconds")
        private val KEY_TRUSTED_DEVICE = stringPreferencesKey("badgeTrustedDeviceV1")
        private val KEY_THEME_COUNT = intPreferencesKey("themeCount")
        private val KEY_THEME_MODE = stringPreferencesKey("themeMode")
        private val KEY_AI_MODELS = stringPreferencesKey("aiModels")
        private val KEY_AI_ACTIVE_MODEL = stringPreferencesKey("aiActiveModel")
    }
}
