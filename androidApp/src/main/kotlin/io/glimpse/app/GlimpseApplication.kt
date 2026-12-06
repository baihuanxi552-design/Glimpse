package io.glimpse.app

import android.app.Application
import io.glimpse.app.di.AppContainer
import io.glimpse.core.database.AndroidSecureCredentialStore
import io.glimpse.core.media.AndroidImageTranscoder
import io.glimpse.core.media.AndroidMediaStorage
import io.glimpse.core.media.AndroidMediaStreamMuxer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * 全局应用实例，确保 MainActivity 与 ShareIntentActivity 共享同一个单例 AppContainer，
 * 避免双入口并发访问数据库或重复创建下载调度器。
 */
class GlimpseApplication : Application() {
    val appContainer: AppContainer by lazy {
        lateinit var containerRef: AppContainer
        val rootSubDirProvider: () -> String = {
            runCatching {
                runBlocking { containerRef.settingsRepository.settings.first().customSaveDir }
            }.getOrDefault("Glimpse")
        }
        containerRef = AppContainer(
            platformName = "Android",
            appDataDir = filesDir,
            credentialStore = AndroidSecureCredentialStore(this),
            imageTranscoder = AndroidImageTranscoder(),
            streamMuxer = AndroidMediaStreamMuxer(),
            mediaStorage = AndroidMediaStorage(this, rootSubDirProvider),
            platformBridge = AndroidPlatformBridge(this)
        )
        containerRef
    }
}
