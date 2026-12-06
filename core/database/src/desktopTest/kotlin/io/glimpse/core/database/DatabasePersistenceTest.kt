package io.glimpse.core.database

import io.glimpse.core.model.LivePhotoExportMode
import io.glimpse.core.model.Platform
import io.glimpse.core.model.QualityMode
import io.glimpse.core.model.StoredMediaLocation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DatabasePersistenceTest {
    @Test
    fun `sqlite persists tasks history and recovers interrupted tasks across reopen`() = runBlocking {
        val tempDir = Files.createTempDirectory("glimpse_db_test_").toFile()
        try {
            val dbFile = tempDir.resolve("glimpse.db").absolutePath
            val db1 = GlimpseSqliteDatabase(dbFile)
            val taskRepo1 = SqliteDownloadTaskRepository(db1)
            val historyRepo1 = SqliteDownloadHistoryRepository(db1)

            val task = DownloadTaskRecord(
                taskId = "t1",
                dedupKey = "DOUYIN_7380_0_MOTION_PHOTO_JPG_best",
                platform = Platform.DOUYIN,
                postId = "7380",
                itemId = "0",
                title = "测试实况作品",
                qualityLabel = "4K · HEVC",
                exportMode = LivePhotoExportMode.MOTION_PHOTO_JPG,
                status = DownloadTaskStatus.DOWNLOADING,
                stageMessage = "下载中",
                downloadedBytes = 1024L,
                totalBytes = 2048L,
                createdAtEpochMs = 1000L,
                updatedAtEpochMs = 1500L
            )
            taskRepo1.upsert(task)

            val history = DownloadHistoryEntry(
                dedupKey = task.dedupKey,
                platform = Platform.DOUYIN,
                postId = "7380",
                itemId = "0",
                title = "测试实况作品",
                qualityLabel = "4K · HEVC",
                location = StoredMediaLocation.FilePath("C:/Pictures/Glimpse/MVIMG_7380_0.jpg"),
                savedAtEpochMs = 2000L
            )
            historyRepo1.upsert(history)
            db1.close()

            // 模拟应用重启重新打开数据库
            val db2 = GlimpseSqliteDatabase(dbFile)
            val taskRepo2 = SqliteDownloadTaskRepository(db2)
            val historyRepo2 = SqliteDownloadHistoryRepository(db2)
            taskRepo2.recoverInterruptedTasks()
            historyRepo2.initialize()

            val recovered = taskRepo2.findById("t1")
            assertNotNull(recovered)
            assertEquals(DownloadTaskStatus.PAUSED, recovered.status)
            assertEquals("测试实况作品", recovered.title)

            val foundHistory = historyRepo2.findByDedupKey(task.dedupKey)
            assertNotNull(foundHistory)
            assertEquals(
                StoredMediaLocation.FilePath("C:/Pictures/Glimpse/MVIMG_7380_0.jpg"),
                foundHistory.location
            )
            db2.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `datastore persists all settings across repository instances`() = runBlocking {
        val tempDir = Files.createTempDirectory("glimpse_ds_test_").toFile()
        try {
            val dsFile = tempDir.resolve("settings.preferences_pb").absolutePath
            val repo1 = DataStoreSettingsRepository(dsFile)
            repo1.update {
                it.copy(
                    qualityMode = QualityMode.HIGH_COMPAT,
                    livePhotoExportMode = LivePhotoExportMode.SEPARATE_FILES,
                    useMvimgPrefix = false,
                    maxConcurrency = 5,
                    customSaveDir = "D:/Media/Glimpse",
                    namingTemplate = "{platform}/{postId}",
                    ffmpegPath = "D:/Tools/ffmpeg.exe",
                    navigationRailExpanded = false,
                    themeMode = "MONET_DARK",
                    themePreset = "BAMBOO_GREEN",
                    themeCustomColorArgb = 0xFFE86446L,
                    themePaletteStyle = "VIBRANT"
                )
            }
            repo1.close()

            val repo2 = DataStoreSettingsRepository(dsFile)
            val loaded = repo2.settings.first()
            assertEquals(QualityMode.HIGH_COMPAT, loaded.qualityMode)
            assertEquals(LivePhotoExportMode.SEPARATE_FILES, loaded.livePhotoExportMode)
            assertFalse(loaded.useMvimgPrefix)
            assertEquals(5, loaded.maxConcurrency)
            assertEquals("D:/Media/Glimpse", loaded.customSaveDir)
            assertEquals("{platform}/{postId}", loaded.namingTemplate)
            assertEquals("D:/Tools/ffmpeg.exe", loaded.ffmpegPath)
            assertFalse(loaded.navigationRailExpanded)
            assertEquals("MONET_DARK", loaded.themeMode)
            assertEquals("BAMBOO_GREEN", loaded.themePreset)
            assertEquals(0xFFE86446L, loaded.themeCustomColorArgb)
            assertEquals("VIBRANT", loaded.themePaletteStyle)
            repo2.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `desktop credential store encrypts cookie on disk and decrypts accurately`() = runBlocking {
        val tempDir = Files.createTempDirectory("glimpse_cred_test_").toFile()
        try {
            val credFile = tempDir.resolve("creds.enc")
            val secretCookie = "ttwid=abc123; sessionid=super_secret_token_999"

            val store1 = DesktopSecureCredentialStore(credFile)
            store1.saveCookie(Platform.DOUYIN, secretCookie)

            // 磁盘密文中绝对不能出现明文 Cookie
            val diskBytes = credFile.readBytes()
            assertFalse(diskBytes.decodeToString().contains("super_secret_token_999"))

            val store2 = DesktopSecureCredentialStore(credFile)
            assertEquals(secretCookie, store2.getCookie(Platform.DOUYIN))

            store2.clearCookie(Platform.DOUYIN)
            assertNull(store2.getCookie(Platform.DOUYIN))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
