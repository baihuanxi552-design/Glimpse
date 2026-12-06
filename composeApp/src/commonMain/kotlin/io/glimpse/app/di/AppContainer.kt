package io.glimpse.app.di

import io.glimpse.app.platform.PlatformBridge
import io.glimpse.core.database.DataStoreSettingsRepository
import io.glimpse.core.database.DownloadHistoryRepository
import io.glimpse.core.database.DownloadTaskRepository
import io.glimpse.core.database.GlimpseSqliteDatabase
import io.glimpse.core.database.SecureCredentialStore
import io.glimpse.core.database.SettingsRepository
import io.glimpse.core.database.SqliteDownloadHistoryRepository
import io.glimpse.core.database.SqliteDownloadTaskRepository
import io.glimpse.core.media.DownloadManager
import io.glimpse.core.media.ImageTranscoder
import io.glimpse.core.media.MediaStorage
import io.glimpse.core.media.MediaStreamMuxer
import io.glimpse.core.media.ResilientMediaDownloader
import io.glimpse.core.network.GlimpseHttpClient
import io.glimpse.extractor.api.ExtractorRegistry
import io.glimpse.extractor.douyin.DouyinExtractor
import io.glimpse.extractor.douyin.sign.ABogusSigner
import io.glimpse.extractor.x.XExtractor
import io.ktor.client.HttpClient
import io.ktor.client.request.head
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * 全局共享依赖容器。
 * Android 端挂在 GlimpseApplication 单例上供 MainActivity 与 ShareIntentActivity 共享，
 * 且内部 appScope 与应用同生命周期，保证分享窗关闭后后台下载与实况封装继续完成。
 */
class AppContainer(
    val platformName: String,
    val appDataDir: File,
    val credentialStore: SecureCredentialStore,
    val imageTranscoder: ImageTranscoder,
    val streamMuxer: MediaStreamMuxer,
    val mediaStorage: MediaStorage,
    val platformBridge: PlatformBridge
) {
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val sqliteDatabase: GlimpseSqliteDatabase by lazy {
        GlimpseSqliteDatabase(File(appDataDir, "glimpse.db").absolutePath)
    }

    val settingsRepository: SettingsRepository by lazy {
        DataStoreSettingsRepository(File(appDataDir, "settings.preferences_pb").absolutePath)
    }

    private val sqliteTaskRepository: SqliteDownloadTaskRepository by lazy {
        SqliteDownloadTaskRepository(sqliteDatabase)
    }

    private val sqliteHistoryRepository: SqliteDownloadHistoryRepository by lazy {
        SqliteDownloadHistoryRepository(sqliteDatabase)
    }

    val taskRepository: DownloadTaskRepository get() = sqliteTaskRepository
    val historyRepository: DownloadHistoryRepository get() = sqliteHistoryRepository

    private val cachedHttpClient: HttpClient = GlimpseHttpClient.create()

    fun getHttpClient(): HttpClient = cachedHttpClient

    suspend fun testConnectivity(url: String = "https://www.douyin.com/"): Result<Int> = runCatching {
        val resp = cachedHttpClient.head(url)
        resp.status.value
    }

    val downloader: ResilientMediaDownloader by lazy {
        ResilientMediaDownloader(httpClientProvider = { getHttpClient() })
    }

    val downloadManager: DownloadManager by lazy {
        DownloadManager(
            appScope = appScope,
            downloader = downloader,
            imageTranscoder = imageTranscoder,
            streamMuxer = streamMuxer,
            mediaStorage = mediaStorage,
            taskRepository = taskRepository,
            historyRepository = historyRepository,
            settingsRepository = settingsRepository,
            workTempDir = File(appDataDir, "tmp")
        )
    }

    val extractorRegistry: ExtractorRegistry by lazy {
        ExtractorRegistry(
            extractors = listOf(
                DouyinExtractor(
                    httpClientProvider = { getHttpClient() },
                    signatureProvider = ABogusSigner(),
                    browserDetailFetcher = platformBridge.createDouyinBrowserFetcher(appDataDir.absolutePath)
                ),
                XExtractor(
                    httpClientProvider = { getHttpClient() }
                )
            )
        )
    }

    init {
        appScope.launch {
            downloadManager.initialize()
        }
    }
}
