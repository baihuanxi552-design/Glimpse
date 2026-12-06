package io.glimpse.core.database

import io.glimpse.core.model.GifExportFormat
import io.glimpse.core.model.LivePhotoExportMode
import io.glimpse.core.model.Platform
import io.glimpse.core.model.QualityMode
import io.glimpse.core.model.StoredMediaLocation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

/**
 * 全局应用偏好设置模型。
 */
@Serializable
data class AppSettings(
    val qualityMode: QualityMode = QualityMode.ABSOLUTE_BEST,
    val livePhotoExportMode: LivePhotoExportMode = LivePhotoExportMode.MOTION_PHOTO_JPG,
    val gifExportFormat: GifExportFormat = GifExportFormat.GIF,
    val useMvimgPrefix: Boolean = true,
    val maxConcurrency: Int = 3,
    val customSaveDir: String = "",
    val namingTemplate: String = "{author}/{postId}_{index}",
    val ffmpegPath: String = "",
    val navigationRailExpanded: Boolean = true,
    val themeMode: String = "SYSTEM",
    val themePreset: String = "GLIMPSE_BLUE",
    val themeCustomColorArgb: Long = 0xFF3482FFL,
    val themePaletteStyle: String = "TONAL_SPOT"
)

/**
 * 下载任务状态枚举。
 */
@Serializable
enum class DownloadTaskStatus {
    QUEUED,
    DOWNLOADING,
    POST_PROCESSING,
    SAVING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

/**
 * 下载任务持久化记录。
 */
@Serializable
data class DownloadTaskRecord(
    val taskId: String,
    val dedupKey: String,
    val platform: Platform,
    val postId: String,
    val itemId: String,
    val title: String,
    val qualityLabel: String,
    val exportMode: LivePhotoExportMode,
    val status: DownloadTaskStatus,
    val stageMessage: String,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val location: StoredMediaLocation? = null,
    val errorMessage: String? = null,
    val payloadJson: String = "",
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
) {
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
}

/**
 * 下载历史记录实体（含去重键与双端媒体定位）。
 */
@Serializable
data class DownloadHistoryEntry(
    val dedupKey: String,
    val platform: Platform,
    val postId: String,
    val itemId: String,
    val title: String,
    val qualityLabel: String,
    val location: StoredMediaLocation,
    val savedAtEpochMs: Long
)

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

interface DownloadTaskRepository {
    val tasks: Flow<List<DownloadTaskRecord>>
    suspend fun findById(taskId: String): DownloadTaskRecord?
    suspend fun upsert(task: DownloadTaskRecord)
    suspend fun deleteById(taskId: String)
    suspend fun clearCompleted()
    suspend fun recoverInterruptedTasks()
}

interface DownloadHistoryRepository {
    val entries: Flow<List<DownloadHistoryEntry>>
    suspend fun findByDedupKey(dedupKey: String): DownloadHistoryEntry?
    suspend fun upsert(entry: DownloadHistoryEntry)
    suspend fun deleteByDedupKey(dedupKey: String)
    suspend fun clearAll()
}

interface SecureCredentialStore {
    suspend fun getCookie(platform: Platform): String?
    suspend fun saveCookie(platform: Platform, cookie: String)
    suspend fun clearCookie(platform: Platform)
}

/**
 * 轻量内存兜底实现（供纯单元测试或无需落盘场景使用）。
 */
class InMemorySettingsRepository : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override val settings: Flow<AppSettings> = state.asStateFlow()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        state.update(transform)
    }
}

class InMemoryDownloadTaskRepository : DownloadTaskRepository {
    private val state = MutableStateFlow<List<DownloadTaskRecord>>(emptyList())
    override val tasks: Flow<List<DownloadTaskRecord>> = state.asStateFlow()

    override suspend fun findById(taskId: String): DownloadTaskRecord? =
        state.value.firstOrNull { it.taskId == taskId }

    override suspend fun upsert(task: DownloadTaskRecord) {
        state.update { current ->
            listOf(task) + current.filterNot { it.taskId == task.taskId }
        }
    }

    override suspend fun deleteById(taskId: String) {
        state.update { current -> current.filterNot { it.taskId == taskId } }
    }

    override suspend fun clearCompleted() {
        state.update { current -> current.filterNot { it.status == DownloadTaskStatus.COMPLETED } }
    }

    override suspend fun recoverInterruptedTasks() {
        state.update { current ->
            current.map {
                if (it.status == DownloadTaskStatus.DOWNLOADING ||
                    it.status == DownloadTaskStatus.POST_PROCESSING ||
                    it.status == DownloadTaskStatus.SAVING
                ) {
                    it.copy(status = DownloadTaskStatus.PAUSED, stageMessage = "已暂停（可重试继续）")
                } else {
                    it
                }
            }
        }
    }
}

class InMemoryDownloadHistoryRepository : DownloadHistoryRepository {
    private val state = MutableStateFlow<List<DownloadHistoryEntry>>(emptyList())
    override val entries: Flow<List<DownloadHistoryEntry>> = state.asStateFlow()

    override suspend fun findByDedupKey(dedupKey: String): DownloadHistoryEntry? =
        state.value.firstOrNull { it.dedupKey == dedupKey }

    override suspend fun upsert(entry: DownloadHistoryEntry) {
        state.update { current ->
            listOf(entry) + current.filterNot { it.dedupKey == entry.dedupKey }
        }
    }

    override suspend fun deleteByDedupKey(dedupKey: String) {
        state.update { current -> current.filterNot { it.dedupKey == dedupKey } }
    }

    override suspend fun clearAll() {
        state.value = emptyList()
    }
}

class InMemoryCredentialStore : SecureCredentialStore {
    private val cookies = MutableStateFlow<Map<Platform, String>>(emptyMap())

    override suspend fun getCookie(platform: Platform): String? = cookies.value[platform]

    override suspend fun saveCookie(platform: Platform, cookie: String) {
        cookies.update { it + (platform to cookie.trim()) }
    }

    override suspend fun clearCookie(platform: Platform) {
        cookies.update { it - platform }
    }
}
