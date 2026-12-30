package com.pengtou.badgelite.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.pengtou.badgelite.data.image.ImageProcessor
import com.pengtou.badgelite.data.storage.AppThemeMode
import com.pengtou.badgelite.data.storage.GalleryCache
import com.pengtou.badgelite.data.storage.LocalWorksLogic
import com.pengtou.badgelite.data.storage.LocalWorksRepository
import com.pengtou.badgelite.data.storage.ThemeCategory
import com.pengtou.badgelite.protocol.BondRef
import com.pengtou.badgelite.protocol.PictureMeta
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageLogicTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun galleryCachePrefixSuffixAndPruneOnlyRemovesStaleEntries() {
        val dir = tmp.newFolder("cache")
        val cache = GalleryCache(dir)
        val dev = "AA:BB:CC:DD:EE:FF"
        val prefix = GalleryCache.prefixOf(dev)
        assertTrue(prefix.startsWith("badge_preview_v2_"))
        assertEquals("badge_preview_v2_4142_", GalleryCache.prefixOf("AB"))
        assertEquals("", GalleryCache.prefixOf(""))
        assertEquals("", GalleryCache.prefixOf("bad\ndevice"))
        assertEquals("", GalleryCache.prefixOf("bad\u007fdevice"))
        assertTrue(GalleryCache.prefixOf("a".repeat(80)).startsWith("badge_preview_v2_"))
        assertEquals("", GalleryCache.prefixOf("a".repeat(81)))
        assertTrue(GalleryCache.prefixOf("中".repeat(26) + "ab").startsWith("badge_preview_v2_")) // 80 UTF-8 bytes
        assertEquals("", GalleryCache.prefixOf("中".repeat(27))) // 81 UTF-8 bytes
        assertEquals("3_a1b2c3d4.png", GalleryCache.suffixOf(PictureMeta(3, "a1b2c3d4", "ok")))
        assertEquals("", GalleryCache.suffixOf(PictureMeta(0, "a1b2c3d4", "bad")))
        assertEquals("", GalleryCache.suffixOf(PictureMeta(25, "a1b2c3d4", "bad")))
        assertEquals("", GalleryCache.suffixOf(PictureMeta(1, "ZZZZZZZZ", "badcrc")))
        assertEquals("", GalleryCache.suffixOf(PictureMeta(1, "A1B2C3D4", "uppercase")))

        val keep = File(dir, "${prefix}1_11111111.png").apply { writeBytes(byteArrayOf(1)) }
        val stale = File(dir, "${prefix}2_22222222.png").apply { writeBytes(byteArrayOf(2)) }
        val legacySameDev = File(dir, "${GalleryCache.legacyPrefixOf(dev)}1_11111111.png").apply { writeBytes(byteArrayOf(7)) }
        val otherDevice = File(dir, "badge_preview_v2_00_2_22222222.png").apply { writeBytes(byteArrayOf(4)) }
        val userWork = File(dir, "art_1700000000.png").apply { writeBytes(byteArrayOf(3)) }
        val invalidSuffix = File(dir, "${prefix}25_22222222.png").apply { writeBytes(byteArrayOf(5)) }
        val tempFile = File(dir, "${prefix}2_22222222.png.1700_1.tmp").apply { writeBytes(byteArrayOf(6)) }

        cache.pruneSync(dev, listOf(PictureMeta(1, "11111111", "kept")))
        assertTrue(keep.exists())
        assertFalse(stale.exists())
        assertFalse(legacySameDev.exists())
        assertTrue(otherDevice.exists())
        assertTrue(userWork.exists())
        assertTrue(invalidSuffix.exists())
        assertTrue(tempFile.exists())
    }

    @Test
    fun galleryCachePruneAbortsIfAnyEntryInvalid() {
        val dir = tmp.newFolder("cache_abort")
        val cache = GalleryCache(dir)
        val dev = "AA:BB:CC:DD:EE:FF"
        val prefix = GalleryCache.prefixOf(dev)
        val existing = File(dir, "${prefix}1_11111111.png").apply { writeBytes(byteArrayOf(1)) }

        cache.pruneSync(dev, listOf(PictureMeta(0, "11111111", "invalid_slot")))
        assertTrue(existing.exists())
    }

    @Test
    fun galleryCacheSafeRootRejectsRelativeTraversalAndRootPaths() {
        val dir = tmp.newFolder("cache_safe")
        val dev = "AA:BB:CC:DD:EE:FF"
        val prefix = GalleryCache.prefixOf(dev)
        val existing = File(dir, "${prefix}1_11111111.png").apply { writeBytes(byteArrayOf(1)) }

        // Path containing ".." must be rejected by safeRoot
        val traversalDir = File(dir, "../${dir.name}")
        GalleryCache(traversalDir).pruneSync(dev, emptyList())
        assertTrue(existing.exists())

        // Relative path must be rejected by safeRoot
        GalleryCache(File("relative_cache_dir")).pruneSync(dev, emptyList())

        // Filesystem root must be rejected by safeRoot
        val rootPath = dir.toPath().root.toFile()
        GalleryCache(rootPath).pruneSync(dev, emptyList())
    }

    @Test
    fun galleryCachePruneHandlesEmptySnapshotAndMissingDir() {
        val dir = tmp.newFolder("cache_empty")
        val cache = GalleryCache(dir)
        val dev = "AA:BB:CC:DD:EE:FF"
        val prefix = GalleryCache.prefixOf(dev)
        val stale = File(dir, "${prefix}24_abcdef01.png").apply { writeBytes(byteArrayOf(1)) }
        val userWork = File(dir, "art_12345.png").apply { writeBytes(byteArrayOf(2)) }

        cache.pruneSync(dev, emptyList())
        assertFalse(stale.exists())
        assertTrue(userWork.exists())

        val missingCache = GalleryCache(File(dir, "does_not_exist"))
        missingCache.pruneSync(dev, emptyList())
    }

    @Test
    fun localWorksLogicPreservesIndexSlotsAndValidatesFilenames() {
        assertEquals(24, LocalWorksLogic.THEME_TITLES.size)
        assertTrue(LocalWorksLogic.isValidWorkFilename("art_1700000000123.png"))
        assertFalse(LocalWorksLogic.isValidWorkFilename("art_.png"))
        assertFalse(LocalWorksLogic.isValidWorkFilename("../art_1.png"))
        assertFalse(LocalWorksLogic.isValidWorkFilename("sub/art_1.png"))
        assertFalse(LocalWorksLogic.isValidWorkFilename("badge_preview_v1_1.png"))
        assertFalse(LocalWorksLogic.isValidWorkFilename(""))
        assertFalse(LocalWorksLogic.isValidWorkFilename(null))

        val photos = listOf("art_100.png", "art_200.png")
        val names = listOf("一", "二")
        val updatedPhotos = LocalWorksLogic.markDeletedSlot(photos, 24)
        val updatedNames = LocalWorksLogic.markDeletedSlot(names, 24)
        assertEquals(listOf("", "art_200.png"), updatedPhotos)
        assertEquals(listOf("", "二"), updatedNames)
        assertEquals(photos, LocalWorksLogic.markDeletedSlot(photos, 5))
        assertEquals(photos, LocalWorksLogic.markDeletedSlot(photos, 99))
        assertEquals("二", LocalWorksLogic.workTitle(25, updatedNames))
        assertEquals("我的作品 1", LocalWorksLogic.workTitle(24, updatedNames))
        assertEquals("我的作品 3", LocalWorksLogic.workTitle(26, updatedNames))
        assertEquals("术式反转 · 赫", LocalWorksLogic.workTitle(0, updatedNames))
        assertEquals("五条悟 · 剧场版特写", LocalWorksLogic.workTitle(11, updatedNames))
        assertEquals("极光夜幕", LocalWorksLogic.workTitle(12, updatedNames))
        assertEquals("流光线条", LocalWorksLogic.workTitle(23, updatedNames))
    }

    @Test
    fun localWorksLogicMigratesLegacyThemeReferences() {
        val migrated = LocalWorksLogic.migrateThemeReferences(
            chosen = 14,
            favorites = listOf(15, 12, 3, 11),
            oldThemeCount = 12,
            delta = 12
        )
        assertEquals(26, migrated.chosen)
        assertEquals(listOf(27, 24, 3, 11), migrated.favorites)

        val themeOnly = LocalWorksLogic.migrateThemeReferences(3, listOf(11, 0), 12, 12)
        assertEquals(3, themeOnly.chosen)
        assertEquals(listOf(11, 0), themeOnly.favorites)

        val noDelta = LocalWorksLogic.migrateThemeReferences(5, listOf(0, 11), 12, 0)
        assertEquals(5, noDelta.chosen)
        assertEquals(listOf(0, 11), noDelta.favorites)

        val empty = LocalWorksLogic.migrateThemeReferences(0, emptyList(), 12, 12)
        assertEquals(0, empty.chosen)
        assertEquals(emptyList<Int>(), empty.favorites)
    }

    @Test
    fun localWorksRepositoryMigratesLegacyUserWorkIdsOnce() = runTest {
        val prefsDir = tmp.newFolder("prefs_migrate")
        val filesDir = tmp.newFolder("files_migrate")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs_migrate.preferences_pb") }
        )
        // 模拟旧版 v0.1.0 数据：12 张预置图，两幅用户作品占用 id 12/13
        dataStore.edit { prefs ->
            prefs[intPreferencesKey("chosen")] = 13
            prefs[stringPreferencesKey("favorites")] = "[13,5,12,0]"
            prefs[stringPreferencesKey("photos")] = "[\"art_1.png\",\"art_2.png\"]"
            prefs[stringPreferencesKey("workNames")] = "[\"作品一\",\"作品二\"]"
        }
        val repo = LocalWorksRepository(dataStore, filesDir)
        repo.migrateThemeOffsets()
        val migrated = repo.stateFlow.first()
        assertEquals(25, migrated.chosen)
        assertEquals(listOf(25, 5, 24, 0), migrated.favorites)
        assertEquals(listOf("art_1.png", "art_2.png"), migrated.photos)
        assertEquals("作品一", LocalWorksLogic.workTitle(24, migrated.workNames))
        assertEquals("作品二", LocalWorksLogic.workTitle(25, migrated.workNames))

        // 幂等：再次迁移不会重复偏移
        repo.migrateThemeOffsets()
        val again = repo.stateFlow.first()
        assertEquals(25, again.chosen)
        assertEquals(listOf(25, 5, 24, 0), again.favorites)

        // 迁移后新建作品从新基准继续编号
        val newId = repo.addWorkPng(byteArrayOf(1, 2, 3))
        assertEquals(26, newId)
    }

    @Test
    fun localWorksLogicToggleFavoriteAddsRemovesAndRestoresOnDoubleToggle() {
        assertEquals(listOf(3), LocalWorksLogic.toggleFavorite(emptyList(), 3))
        assertEquals(listOf(3, 0), LocalWorksLogic.toggleFavorite(listOf(0), 3))
        assertEquals(listOf(3, 2, 0), LocalWorksLogic.toggleFavorite(listOf(2, 0), 3))
        assertEquals(listOf(2, 0), LocalWorksLogic.toggleFavorite(listOf(3, 2, 0), 3))
        assertEquals(listOf(0, 2), LocalWorksLogic.toggleFavorite(listOf(0, 2), 3).let {
            LocalWorksLogic.toggleFavorite(it, 3)
        })

        val original = listOf(11, 4, 0)
        val toggledOn = LocalWorksLogic.toggleFavorite(original, 7)
        assertEquals(listOf(7, 11, 4, 0), toggledOn)
        assertEquals(original, LocalWorksLogic.toggleFavorite(toggledOn, 7))
        assertEquals(
            toggledOn,
            LocalWorksLogic.toggleFavorite(LocalWorksLogic.toggleFavorite(toggledOn, 7), 7)
        )

        // Duplicate legacy entries collapse on toggle instead of multiplying.
        assertEquals(listOf(3, 2, 1), LocalWorksLogic.toggleFavorite(listOf(2, 1, 2), 3))
        assertEquals(listOf(1), LocalWorksLogic.toggleFavorite(listOf(2, 1, 2), 2))
    }

    @Test
    fun localWorksRepositoryToggleFavoriteIsSerializedAndMatchesDataStore() = runTest {
        val prefsDir = tmp.newFolder("prefs_toggle")
        val filesDir = tmp.newFolder("files_toggle")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs_toggle.preferences_pb") }
        )
        val repo = LocalWorksRepository(dataStore, filesDir)

        assertEquals(listOf(12), repo.toggleFavorite(12))
        assertEquals(listOf(12), repo.stateFlow.first().favorites)
        assertEquals(listOf(13, 12), repo.toggleFavorite(13))
        assertEquals(listOf(12), repo.toggleFavorite(13))
        assertEquals(listOf(12), repo.stateFlow.first().favorites)

        // Rapid double tap on the same theme ends where it started.
        repo.setFavorites(emptyList())
        val toggleOff = async { repo.toggleFavorite(12) }
        val toggleOnAgain = async { repo.toggleFavorite(12) }
        toggleOff.await()
        toggleOnAgain.await()
        assertEquals(emptyList<Int>(), repo.stateFlow.first().favorites)

        // Concurrent toggles of different themes must both be persisted.
        val a = async { repo.toggleFavorite(4) }
        val b = async { repo.toggleFavorite(7) }
        a.await()
        b.await()
        val both = repo.stateFlow.first().favorites
        assertEquals(2, both.size)
        assertEquals(setOf(4, 7), both.toSet())

        repo.setFavorites(listOf(9, 8))
        assertEquals(listOf(9, 8), repo.stateFlow.first().favorites)
        assertEquals(listOf(8), repo.toggleFavorite(9))
        assertEquals(listOf(8), repo.stateFlow.first().favorites)
    }

    @Test
    fun localWorksRepositoryAddRenameDeleteAndCollisionHandling() = runTest {
        val prefsDir = tmp.newFolder("prefs_works")
        val filesDir = tmp.newFolder("files_works")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs.preferences_pb") }
        )
        val repo = LocalWorksRepository(dataStore, filesDir)

        // Pre-seed filenames around current time to force collision resolution
        val baseTs = System.currentTimeMillis()
        val preSeeded = (0L..25L).map { offset ->
            File(filesDir, "art_${baseTs + offset}.png").apply { writeBytes(byteArrayOf(9)) }
        }

        val png1 = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1)
        val png2 = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 2)
        val id1 = repo.addWorkPng(png1)
        val id2 = repo.addWorkPng(png2)
        assertEquals(24, id1)
        assertEquals(25, id2)

        val afterAdd = repo.stateFlow.first()
        assertEquals(2, afterAdd.photos.size)
        assertEquals(listOf(25, 24), afterAdd.favorites)
        assertNotEquals(afterAdd.photos[0], afterAdd.photos[1])
        assertTrue(LocalWorksLogic.isValidWorkFilename(afterAdd.photos[0]))
        assertTrue(LocalWorksLogic.isValidWorkFilename(afterAdd.photos[1]))

        val file1 = repo.workFile(afterAdd.photos[0])
        val file2 = repo.workFile(afterAdd.photos[1])
        assertNotNull(file1)
        assertNotNull(file2)
        assertArrayEquals(png1, file1!!.readBytes())
        assertArrayEquals(png2, file2!!.readBytes())
        assertTrue(preSeeded.all { it.readBytes().contentEquals(byteArrayOf(9)) })
        assertNull(repo.workFile("../escape.png"))

        // Rename second work first (verifies padding workNames with "")
        repo.renameWork(25, "  第二幅作品  ")
        repo.renameWork(24, "第一幅作品")
        repo.renameWork(24, "   ") // blank ignored
        repo.renameWork(0, "不可改主题") // theme ID ignored
        assertEquals(listOf("第一幅作品", "第二幅作品"), repo.stateFlow.first().workNames)

        // Non-favorite work cannot be deleted
        repo.setFavorites(listOf(25))
        assertFalse(repo.deleteWork(24))
        assertTrue(file1.exists())

        // Restore favorite, set chosen to 24, then delete 24 -> resets chosen to 0 and preserves empty slot
        repo.setFavorites(listOf(25, 24))
        repo.setChosen(24)
        assertTrue(repo.deleteWork(24))
        assertFalse(file1.exists())
        assertTrue(file2.exists())

        val afterDelete = repo.stateFlow.first()
        assertEquals(0, afterDelete.chosen)
        assertEquals(listOf(25), afterDelete.favorites)
        assertEquals("", afterDelete.photos[0])
        assertEquals(afterAdd.photos[1], afterDelete.photos[1])
        assertEquals(listOf("", "第二幅作品"), afterDelete.workNames)
        assertFalse(repo.deleteWork(24)) // already deleted
        assertFalse(repo.deleteWork(0)) // theme ID
    }

    @Test
    fun localWorksRepositoryTrustedDeviceValidationAndStateClamping() = runTest {
        val prefsDir = tmp.newFolder("prefs_clamp")
        val filesDir = tmp.newFolder("files_clamp")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs_clamp.preferences_pb") }
        )
        val repo = LocalWorksRepository(dataStore, filesDir)

        // Default state
        val initial = repo.stateFlow.first()
        assertEquals(0, initial.chosen)
        assertEquals(6, initial.intervalSeconds)
        assertNull(initial.trustedDevice)

        // Trusted device MAC validation
        val validBond = BondRef("AA:BB:CC:DD:EE:FF", "我的吧唧")
        repo.saveTrustedDevice(validBond)
        assertEquals(validBond, repo.readTrustedDevice())

        repo.saveTrustedDevice(BondRef("invalid-mac", "坏设备"))
        assertNull(repo.readTrustedDevice())

        repo.saveTrustedDevice(validBond)
        repo.saveTrustedDevice(null)
        assertNull(repo.readTrustedDevice())

        // Setters clamp invalid values
        repo.setChosen(-7)
        repo.setIntervalSeconds(0)
        assertEquals(0, repo.stateFlow.first().chosen)
        assertEquals(1, repo.stateFlow.first().intervalSeconds)

        repo.setIntervalSeconds(99999)
        assertEquals(3600, repo.stateFlow.first().intervalSeconds)

        // Raw out-of-range persisted values are also clamped on read in stateFlow
        dataStore.edit { prefs ->
            prefs[intPreferencesKey("chosen")] = -42
            prefs[intPreferencesKey("badgeIntervalSeconds")] = -5
        }
        val clampedLow = repo.stateFlow.first()
        assertEquals(0, clampedLow.chosen)
        assertEquals(1, clampedLow.intervalSeconds)

        dataStore.edit { prefs ->
            prefs[intPreferencesKey("badgeIntervalSeconds")] = 10000
        }
        assertEquals(3600, repo.stateFlow.first().intervalSeconds)
    }

    @Test
    fun appThemeModeParsesAndPersistsAcrossModes() = runTest {
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStorage(null))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStorage(""))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStorage("unknown"))
        assertEquals(AppThemeMode.SYSTEM, AppThemeMode.fromStorage("system"))
        assertEquals(AppThemeMode.LIGHT, AppThemeMode.fromStorage("light"))
        assertEquals(AppThemeMode.DARK, AppThemeMode.fromStorage("dark"))

        val prefsDir = tmp.newFolder("prefs_theme")
        val filesDir = tmp.newFolder("files_theme")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs_theme.preferences_pb") }
        )
        val repo = LocalWorksRepository(dataStore, filesDir)

        assertEquals(AppThemeMode.SYSTEM, repo.stateFlow.first().themeMode)

        repo.setThemeMode(AppThemeMode.LIGHT)
        assertEquals(AppThemeMode.LIGHT, repo.stateFlow.first().themeMode)

        repo.setThemeMode(AppThemeMode.DARK)
        assertEquals(AppThemeMode.DARK, repo.stateFlow.first().themeMode)

        repo.setThemeMode(AppThemeMode.SYSTEM)
        assertEquals(AppThemeMode.SYSTEM, repo.stateFlow.first().themeMode)

        // 异常落盘值自动回退到跟随系统
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("themeMode")] = "corrupted"
        }
        assertEquals(AppThemeMode.SYSTEM, repo.stateFlow.first().themeMode)
    }

    @Test
    fun storageStatsAndClearCachePreserveUserWorksAndThemeFavorites() = runTest {
        val prefsDir = tmp.newFolder("prefs_privacy")
        val filesDir = tmp.newFolder("files_privacy")
        val updatesDir = File(filesDir, "updates").apply { mkdirs() }
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs_privacy.preferences_pb") }
        )
        val repo = LocalWorksRepository(dataStore, filesDir)
        val cache = GalleryCache(filesDir)

        // 准备：收藏 1 张预置图 + 2 幅自建作品 + 2 张设备预览缓存 + 1 个更新 APK + 1 个密钥文件
        repo.toggleFavorite(3)
        val id1 = repo.addWorkPng(ByteArray(100) { 1 })
        val id2 = repo.addWorkPng(ByteArray(250) { 2 })
        repo.setChosen(id2)

        val devPrefix = GalleryCache.prefixOf("AA:BB:CC:DD:EE:FF")
        val preview1 = File(filesDir, "${devPrefix}1_11111111.png").apply { writeBytes(ByteArray(64)) }
        val previewTmp = File(filesDir, "${devPrefix}2_22222222.png.123.tmp").apply { writeBytes(ByteArray(36)) }
        val vault = File(filesDir, "badge_ai_vault_v1.bin").apply { writeBytes(ByteArray(48)) }
        val apk = File(updatesDir, "badge-update.apk").apply { writeBytes(ByteArray(500)) }

        val stats = repo.computeStorageStats(cache, updatesDir)
        assertEquals(2, stats.workCount)
        assertEquals(350L, stats.worksBytes)
        assertEquals(2, stats.previewCacheCount)
        assertEquals(100L, stats.previewCacheBytes)
        assertEquals(500L, stats.updateCacheBytes)
        assertEquals(600L, stats.clearableCacheBytes)
        assertEquals(950L, stats.totalBytes)

        // 清理缓存只删设备预览缓存与更新安装包，绝不碰用户作品与密钥库
        assertEquals(2, cache.clearAll())
        assertEquals(1, repo.clearUpdateCache(updatesDir))
        assertFalse(preview1.exists())
        assertFalse(previewTmp.exists())
        assertFalse(apk.exists())
        assertTrue(vault.exists())

        val afterCacheClear = repo.computeStorageStats(cache, updatesDir)
        assertEquals(2, afterCacheClear.workCount)
        assertEquals(350L, afterCacheClear.worksBytes)
        assertEquals(0, afterCacheClear.previewCacheCount)
        assertEquals(0L, afterCacheClear.clearableCacheBytes)

        // 清空自建作品：删除全部 art_*.png，重置 chosen 到 0，保留预置图收藏 3 与密钥库
        val removedWorks = repo.clearAllUserWorks()
        assertEquals(2, removedWorks)
        val afterClearWorks = repo.stateFlow.first()
        assertEquals(0, afterClearWorks.chosen)
        assertEquals(listOf(3), afterClearWorks.favorites)
        assertTrue(afterClearWorks.photos.isEmpty())
        assertTrue(afterClearWorks.workNames.isEmpty())
        assertTrue(vault.exists())
        assertEquals(0, repo.computeStorageStats(cache, updatesDir).workCount)
        assertTrue(id1 >= LocalWorksLogic.THEME_TITLES.size)
    }

    @Test
    fun imageProcessorCropBoundsAndSampleSizeMatchHarmonyMath() {
        assertEquals(24, ImageProcessor.THEME_DRAWABLES.size)
        assertEquals(1, ImageProcessor.computeSampleSize(0, 100))
        assertEquals(1, ImageProcessor.computeSampleSize(100, 0))
        assertEquals(1, ImageProcessor.computeSampleSize(-50, -50))
        assertEquals(1, ImageProcessor.computeSampleSize(100, 100, 0))
        assertEquals(1, ImageProcessor.computeSampleSize(1024, 1024))
        assertEquals(1, ImageProcessor.computeSampleSize(2048, 1500))
        assertEquals(2, ImageProcessor.computeSampleSize(2049, 1500))
        assertEquals(2, ImageProcessor.computeSampleSize(4096, 2048))
        assertEquals(4, ImageProcessor.computeSampleSize(4097, 2048))
        assertEquals(4, ImageProcessor.computeSampleSize(5000, 3000))

        // 2:1 landscape image at zoom=1, max rightward shift dx = (1*2 - 1)/2 = 0.5 -> left edge flush at 0
        val bounds = ImageProcessor.computeCropBounds(466f, zoom = 1f, ratio = 2f, shiftX = 0.5f, shiftY = 0f)
        assertEquals(0f, bounds.left, 0.01f)
        assertEquals(932f, bounds.right, 0.01f)
        assertEquals(0f, bounds.top, 0.01f)
        assertEquals(466f, bounds.bottom, 0.01f)

        // 1:2 portrait image at zoom=2, centered -> drawW = 932, drawH = 1864
        val portrait = ImageProcessor.computeCropBounds(466f, zoom = 2f, ratio = 0.5f, shiftX = 0f, shiftY = 0f)
        assertEquals(-233f, portrait.left, 0.01f)
        assertEquals(699f, portrait.right, 0.01f)
        assertEquals(-699f, portrait.top, 0.01f)
        assertEquals(1165f, portrait.bottom, 0.01f)

        // NaN / non-positive inputs safely fall back to identity crop
        val fallback = ImageProcessor.computeCropBounds(
            466f,
            zoom = Float.NaN,
            ratio = Float.NaN,
            shiftX = Float.NaN,
            shiftY = Float.POSITIVE_INFINITY
        )
        assertEquals(0f, fallback.left, 0.01f)
        assertEquals(466f, fallback.right, 0.01f)
        assertEquals(0f, fallback.top, 0.01f)
        assertEquals(466f, fallback.bottom, 0.01f)
    }

    @Test
    fun clampShiftForRotationPreventsCornerGaps() {
        // 0 度时与原本的轴向平移上限完全一致
        val (x0, y0) = ImageProcessor.clampShiftForRotation(
            shiftX = 0.5f,
            shiftY = 0.2f,
            zoom = 1f,
            ratio = 1.5f,
            rotationDegrees = 0f
        )
        assertEquals(0.25f, x0, 0.001f)
        assertEquals(0f, y0, 0.001f)

        // 1.5:1 横图旋转 90 度后，水平方向余量为 0，垂直方向余量为 0.25
        val (x90, y90) = ImageProcessor.clampShiftForRotation(
            shiftX = 0.25f,
            shiftY = 0.5f,
            zoom = 1f,
            ratio = 1.5f,
            rotationDegrees = 90f
        )
        assertEquals(0f, x90, 0.001f)
        assertEquals(0.25f, y90, 0.001f)

        // 非法值安全回退
        val (xn, yn) = ImageProcessor.clampShiftForRotation(
            shiftX = Float.NaN,
            shiftY = Float.POSITIVE_INFINITY,
            zoom = Float.NaN,
            ratio = 0f,
            rotationDegrees = Float.NaN
        )
        assertEquals(0f, xn, 0.001f)
        assertEquals(0f, yn, 0.001f)
    }

    @Test
    fun themeCategoryFilteringAndPreviewableIdsCoverAllWorks() {
        assertEquals((0..23).toList(), LocalWorksLogic.filterThemeIds(ThemeCategory.ALL))
        assertEquals((0..11).toList(), LocalWorksLogic.filterThemeIds(ThemeCategory.ANIME))
        assertEquals((12..18).toList(), LocalWorksLogic.filterThemeIds(ThemeCategory.SCENERY))
        assertEquals((19..23).toList(), LocalWorksLogic.filterThemeIds(ThemeCategory.GRAPHIC))
        assertEquals(ThemeCategory.ANIME, LocalWorksLogic.themeCategoryOf(0))
        assertEquals(ThemeCategory.ANIME, LocalWorksLogic.themeCategoryOf(11))
        assertEquals(ThemeCategory.SCENERY, LocalWorksLogic.themeCategoryOf(12))
        assertEquals(ThemeCategory.SCENERY, LocalWorksLogic.themeCategoryOf(18))
        assertEquals(ThemeCategory.GRAPHIC, LocalWorksLogic.themeCategoryOf(19))
        assertEquals(ThemeCategory.GRAPHIC, LocalWorksLogic.themeCategoryOf(23))

        val previewIds = LocalWorksLogic.previewableIds(listOf("art_1.png", "", "art_3.png"))
        assertEquals((0..23).toList() + listOf(24, 26), previewIds)
    }

    @Test
    fun addWorkWithCustomNameAndBatchDeleteWorks() = runTest {
        val prefsDir = tmp.newFolder("prefs_batch_del")
        val filesDir = tmp.newFolder("files_batch_del")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs_batch_del.preferences_pb") }
        )
        val repo = LocalWorksRepository(dataStore, filesDir)

        repo.toggleFavorite(2)
        val id1 = repo.addWorkPng(byteArrayOf(1, 2, 3), "  夏日徽章  ")
        val id2 = repo.addWorkPng(byteArrayOf(4, 5, 6), "")
        val id3 = repo.addWorkPng(byteArrayOf(7, 8, 9), "保留的作品")
        repo.setChosen(id1)

        val before = repo.stateFlow.first()
        assertEquals("夏日徽章", LocalWorksLogic.workTitle(id1, before.workNames))
        assertEquals("我的作品 2", LocalWorksLogic.workTitle(id2, before.workNames))
        assertEquals("保留的作品", LocalWorksLogic.workTitle(id3, before.workNames))

        val file1 = repo.workFile(before.photos[0])!!
        val file2 = repo.workFile(before.photos[1])!!
        val file3 = repo.workFile(before.photos[2])!!

        // 批量删除包含预置图 2 + 自建 id1/id2（含重复项）-> 只删除 2 幅自建作品，保留预置图收藏 2 与自建 id3
        val removed = repo.deleteWorks(listOf(2, id1, id2, id1))
        assertEquals(2, removed)
        assertFalse(file1.exists())
        assertFalse(file2.exists())
        assertTrue(file3.exists())

        val after = repo.stateFlow.first()
        assertEquals(0, after.chosen)
        assertEquals(listOf(id3, 2), after.favorites)
        assertEquals("", after.photos[0])
        assertEquals("", after.photos[1])
        assertTrue(LocalWorksLogic.isValidWorkFilename(after.photos[2]))
        assertEquals("保留的作品", LocalWorksLogic.workTitle(id3, after.workNames))
    }

    @Test
    fun aiModelListHelpersNormalizeAddAndRemoveModelNames() {
        assertTrue(LocalWorksLogic.isValidModelName("ImageModel"))
        assertTrue(LocalWorksLogic.isValidModelName("a".repeat(160)))
        assertFalse(LocalWorksLogic.isValidModelName(""))
        assertFalse(LocalWorksLogic.isValidModelName("bad model"))
        assertFalse(LocalWorksLogic.isValidModelName("tab\tmodel"))
        assertFalse(LocalWorksLogic.isValidModelName("a".repeat(161)))

        assertEquals(
            listOf("ImageModel", "flux-pro"),
            LocalWorksLogic.normalizeModelNames(listOf(" ImageModel ", "flux-pro", "ImageModel", "", "bad name"))
        )

        val base = listOf("ImageModel", "flux-pro")
        assertEquals(base, LocalWorksLogic.addModelName(base, "ImageModel"))
        assertEquals(base, LocalWorksLogic.addModelName(base, "  ImageModel  "))
        assertEquals(base, LocalWorksLogic.addModelName(base, "bad name"))
        assertEquals(base, LocalWorksLogic.addModelName(base, ""))
        assertEquals(base + "sdxl", LocalWorksLogic.addModelName(base, " sdxl "))

        assertEquals(listOf("flux-pro"), LocalWorksLogic.removeModelName(base, "ImageModel"))
        assertEquals(base, LocalWorksLogic.removeModelName(base, "not-there"))
    }

    @Test
    fun aiModelListPersistsAndNormalizesAcrossReads() = runTest {
        val prefsDir = tmp.newFolder("prefs_ai_models")
        val filesDir = tmp.newFolder("files_ai_models")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs_ai_models.preferences_pb") }
        )
        val repo = LocalWorksRepository(dataStore, filesDir)

        assertTrue(repo.stateFlow.first().aiModels.isEmpty())
        assertEquals("", repo.stateFlow.first().activeAiModel)

        repo.setAiModels(listOf("ImageModel", " flux-pro ", "ImageModel", "bad name", ""))
        repo.setActiveAiModel("  flux-pro  ")
        val saved = repo.stateFlow.first()
        assertEquals(listOf("ImageModel", "flux-pro"), saved.aiModels)
        assertEquals("flux-pro", saved.activeAiModel)

        // 非法名称视为清空选择，而不是写入脏数据
        repo.setActiveAiModel("bad name")
        assertEquals("", repo.stateFlow.first().activeAiModel)
    }

    @Test
    fun imageProcessorSanitizeExportFilenameHandlesSpecialAndBlankInputs() {
        assertEquals("五条悟_剧场版", ImageProcessor.sanitizeExportFilename("五条悟 / 剧场版"))
        assertEquals("badge_work", ImageProcessor.sanitizeExportFilename("   /\\:*?   "))
        assertEquals("a".repeat(40), ImageProcessor.sanitizeExportFilename("a".repeat(60)))
    }

    @Test
    fun localWorksLogicValidatesGifFilenamesAndHelpers() {
        val base = LocalWorksLogic.THEME_TITLES.size
        assertTrue(LocalWorksLogic.isValidWorkFilename("art_1700000000123.gif"))
        assertTrue(LocalWorksLogic.isGifWorkFilename("art_1700000000123.gif"))
        assertFalse(LocalWorksLogic.isGifWorkFilename("art_1700000000123.png"))
        assertFalse(LocalWorksLogic.isValidWorkFilename("art_1.jpg"))
        assertFalse(LocalWorksLogic.isValidWorkFilename("art_.gif"))
        assertFalse(LocalWorksLogic.isValidWorkFilename("../art_1.gif"))
        assertFalse(LocalWorksLogic.isValidWorkFilename("sub/art_1.gif"))
        assertFalse(LocalWorksLogic.isGifWorkFilename(null))

        val photos = listOf("art_100.png", "art_200.gif", "", "art_300.jpg")
        assertEquals("art_100.png", LocalWorksLogic.workFilenameOf(base, photos))
        assertEquals("art_200.gif", LocalWorksLogic.workFilenameOf(base + 1, photos))
        assertNull(LocalWorksLogic.workFilenameOf(base + 2, photos))
        assertNull(LocalWorksLogic.workFilenameOf(base + 3, photos))
        assertNull(LocalWorksLogic.workFilenameOf(0, photos))
        assertFalse(LocalWorksLogic.isGifWork(base, photos))
        assertTrue(LocalWorksLogic.isGifWork(base + 1, photos))
        assertFalse(LocalWorksLogic.isGifWork(base + 2, photos))
        assertFalse(LocalWorksLogic.isGifWork(0, photos))

        val previewIds = LocalWorksLogic.previewableIds(photos)
        assertTrue(base in previewIds)
        assertTrue((base + 1) in previewIds)
        assertFalse((base + 2) in previewIds)
        assertFalse((base + 3) in previewIds)
    }

    @Test
    fun imageProcessorDetectsGifHeadersStrictly() {
        assertTrue(ImageProcessor.isGifHeader("GIF87a\u0000".toByteArray(Charsets.US_ASCII)))
        assertTrue(ImageProcessor.isGifHeader("GIF89a".toByteArray(Charsets.US_ASCII)))
        assertFalse(ImageProcessor.isGifHeader("GIF89".toByteArray(Charsets.US_ASCII)))
        assertFalse(ImageProcessor.isGifHeader("GIF88a".toByteArray(Charsets.US_ASCII)))
        assertFalse(ImageProcessor.isGifHeader("GIF89b".toByteArray(Charsets.US_ASCII)))
        assertFalse(ImageProcessor.isGifHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)))
        assertFalse(ImageProcessor.isGifHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0)))
        assertFalse(ImageProcessor.isGifHeader("GIF89a".toByteArray(Charsets.US_ASCII), length = 5))
    }

    @Test
    fun localWorksRepositoryPersistsCountsAndDeletesGifWorks() = runTest {
        val prefsDir = tmp.newFolder("prefs_gif")
        val filesDir = tmp.newFolder("files_gif")
        val cacheDir = tmp.newFolder("cache_gif")
        val updatesDir = tmp.newFolder("updates_gif")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(prefsDir, "badge_prefs_gif.preferences_pb") }
        )
        val repo = LocalWorksRepository(dataStore, filesDir)
        val gifBytes = "GIF89a".toByteArray(Charsets.US_ASCII) + ByteArray(10) { it.toByte() }
        val pngBytes = byteArrayOf(1, 2, 3, 4)

        val pngId = repo.addWorkPng(pngBytes, "静态图")
        val gifId = repo.addWorkGif(gifBytes, "测试动图")
        assertEquals(LocalWorksLogic.THEME_TITLES.size, pngId)
        assertEquals(pngId + 1, gifId)

        val saved = repo.stateFlow.first()
        assertEquals(listOf(gifId, pngId), saved.favorites)
        assertTrue(saved.photos[0].endsWith(".png"))
        assertTrue(saved.photos[1].endsWith(".gif"))
        assertTrue(LocalWorksLogic.isGifWork(gifId, saved.photos))
        assertEquals("测试动图", LocalWorksLogic.workTitle(gifId, saved.workNames))

        val gifFile = repo.workFile(saved.photos[1])
        assertNotNull(gifFile)
        assertTrue(gifFile!!.isFile)
        assertArrayEquals(gifBytes, gifFile.readBytes())

        val stats = repo.computeStorageStats(GalleryCache(cacheDir), updatesDir)
        assertEquals(2, stats.workCount)
        assertEquals((pngBytes.size + gifBytes.size).toLong(), stats.worksBytes)

        assertTrue(repo.deleteWork(gifId))
        val afterDelete = repo.stateFlow.first()
        assertEquals("", afterDelete.photos[1])
        assertEquals("", afterDelete.workNames[1])
        assertEquals(listOf(pngId), afterDelete.favorites)
        assertFalse(gifFile.exists())
        assertEquals(saved.photos[0], afterDelete.photos[0])
    }

    @Test
    fun galleryCacheSupportsGifAndG2VariantsInSaveLoadPruneStatsAndClear() = runTest {
        val dir = tmp.newFolder("cache_gif_variants")
        val cache = GalleryCache(dir)
        val dev = "AA:BB:CC:DD:EE:FF"
        val metaG1 = PictureMeta(1, "aaaaaaaa", "小动图")
        val metaG2 = PictureMeta(2, "bbbbbbbb", "大动图")
        val staleG1 = PictureMeta(3, "cccccccc", "过期动图")
        val gifBytes = "GIF89a".toByteArray(Charsets.US_ASCII) + ByteArray(20) { it.toByte() }

        assertEquals("1_aaaaaaaa.gif", GalleryCache.suffixOf(metaG1, "gif"))
        assertEquals("2_bbbbbbbb.g2", GalleryCache.suffixOf(metaG2, "g2"))

        val savedGif = cache.saveGif(dev, metaG1, gifBytes)
        assertNotNull(savedGif)
        assertEquals(savedGif!!.absolutePath, cache.loadGifFile(dev, metaG1)?.absolutePath)
        assertFalse(cache.hasG2Marker(dev, metaG1))

        // 切换到 G2 标记应清理旧 .gif
        cache.saveG2Marker(dev, metaG1)
        assertNull(cache.loadGifFile(dev, metaG1))
        assertTrue(cache.hasG2Marker(dev, metaG1))

        // 再存回 GIF 应清理 .g2
        cache.saveGif(dev, metaG1, gifBytes)
        assertNotNull(cache.loadGifFile(dev, metaG1))
        assertFalse(cache.hasG2Marker(dev, metaG1))

        cache.saveG2Marker(dev, metaG2)
        cache.saveGif(dev, staleG1, gifBytes)

        val (countBefore, bytesBefore) = cache.cacheStatsSync()
        assertEquals(3, countBefore)
        assertEquals((gifBytes.size * 2 + 1).toLong(), bytesBefore)

        cache.pruneSync(dev, listOf(metaG1, metaG2))
        assertNotNull(cache.loadGifFile(dev, metaG1))
        assertTrue(cache.hasG2Marker(dev, metaG2))
        assertNull(cache.loadGifFile(dev, staleG1))

        cache.clearMediaVariants(dev, metaG2)
        assertFalse(cache.hasG2Marker(dev, metaG2))

        val removed = cache.clearAll()
        assertEquals(1, removed)
        assertEquals(0 to 0L, cache.cacheStatsSync())
    }
}
