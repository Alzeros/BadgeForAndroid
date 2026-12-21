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

data class PersistedAppState(
    val chosen: Int = 0,
    val favorites: List<Int> = emptyList(),
    val photos: List<String> = emptyList(),
    val workNames: List<String> = emptyList(),
    val intervalSeconds: Int = 6,
    val trustedDevice: BondRef? = null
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
        "五条悟 · 剧场版特写"
    )

    private val WORK_FILENAME_REGEX = Regex("^art_[0-9]+\\.png$")

    fun isValidWorkFilename(name: String?): Boolean =
        name != null && WORK_FILENAME_REGEX.matches(name)

    fun workTitle(id: Int, workNames: List<String>): String {
        if (id in THEME_TITLES.indices) return THEME_TITLES[id]
        if (id < THEME_TITLES.size) return ""
        val custom = workNames.getOrNull(id - THEME_TITLES.size).orEmpty()
        return custom.ifEmpty { "我的作品 ${id - 11}" }
    }

    /**
     * User work IDs are `12 + index`. Deleting a work preserves an empty string slot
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
                trustedDevice = parseBondRef(prefs[KEY_TRUSTED_DEVICE])
            )
        }

    suspend fun readTrustedDevice(): BondRef? = stateFlow.first().trustedDevice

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

    fun workFile(filename: String): File? {
        if (!LocalWorksLogic.isValidWorkFilename(filename)) return null
        return File(filesDir, filename)
    }

    suspend fun addWorkPng(pngBytes: ByteArray): Int = workMutex.withLock {
        require(pngBytes.isNotEmpty()) { "PNG data must not be empty" }
        val filename = withContext(Dispatchers.IO) {
            if (!filesDir.exists() && !filesDir.mkdirs()) {
                throw IOException("Cannot create filesDir")
            }
            var ts = System.currentTimeMillis()
            var name = "art_$ts.png"
            var target = File(filesDir, name)
            while (target.exists()) {
                ts++
                name = "art_$ts.png"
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
                    val buffer = ByteBuffer.wrap(pngBytes)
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
                    createdId = LocalWorksLogic.THEME_TITLES.size + photos.size
                    photos.add(filename)
                    prefs[KEY_PHOTOS] = json.encodeToString(photos)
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
    }
}
