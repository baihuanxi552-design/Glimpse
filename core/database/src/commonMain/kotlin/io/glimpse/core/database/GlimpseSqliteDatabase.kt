package io.glimpse.core.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.glimpse.core.model.LivePhotoExportMode
import io.glimpse.core.model.Platform
import io.glimpse.core.model.StoredMediaLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 基于 androidx.sqlite:sqlite-bundled 的跨平台 SQLite 数据库包装器。
 * 在 Android 与 Windows 桌面端共享完全一致的 SQLite 引擎版本与 WAL 并发语义。
 */
class GlimpseSqliteDatabase(
    private val dbFilePath: String
) : AutoCloseable {
    private val mutex = Mutex()
    private var connection: SQLiteConnection? = null

    internal suspend fun <T> withConnection(block: (SQLiteConnection) -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val conn = ensureOpen()
                block(conn)
            }
        }

    private fun ensureOpen(): SQLiteConnection {
        connection?.let { return it }
        File(dbFilePath).parentFile?.mkdirs()
        val conn = BundledSQLiteDriver().open(dbFilePath)
        conn.execSQL("PRAGMA journal_mode=WAL;")
        conn.execSQL(
            """
            CREATE TABLE IF NOT EXISTS download_tasks (
                task_id TEXT PRIMARY KEY NOT NULL,
                dedup_key TEXT NOT NULL,
                platform TEXT NOT NULL,
                post_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                title TEXT NOT NULL,
                quality_label TEXT NOT NULL,
                export_mode TEXT NOT NULL,
                status TEXT NOT NULL,
                stage_message TEXT NOT NULL,
                downloaded_bytes INTEGER NOT NULL,
                total_bytes INTEGER NOT NULL,
                location_type TEXT,
                location_value TEXT,
                error_message TEXT,
                payload_json TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );
            """.trimIndent()
        )
        conn.execSQL(
            """
            CREATE TABLE IF NOT EXISTS download_history (
                dedup_key TEXT PRIMARY KEY NOT NULL,
                platform TEXT NOT NULL,
                post_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                title TEXT NOT NULL,
                quality_label TEXT NOT NULL,
                location_type TEXT NOT NULL,
                location_value TEXT NOT NULL,
                saved_at_ms INTEGER NOT NULL
            );
            """.trimIndent()
        )
        connection = conn
        return conn
    }

    override fun close() {
        connection?.close()
        connection = null
    }
}

class SqliteDownloadTaskRepository(
    private val database: GlimpseSqliteDatabase
) : DownloadTaskRepository {
    private val state = MutableStateFlow<List<DownloadTaskRecord>>(emptyList())
    override val tasks: Flow<List<DownloadTaskRecord>> = state.asStateFlow()

    suspend fun initialize() {
        refreshFlow()
    }

    override suspend fun findById(taskId: String): DownloadTaskRecord? =
        database.withConnection { conn ->
            conn.prepare("SELECT * FROM download_tasks WHERE task_id = ? LIMIT 1").use { stmt ->
                stmt.bindText(1, taskId)
                if (stmt.step()) readTaskRow(stmt) else null
            }
        }

    override suspend fun upsert(task: DownloadTaskRecord) {
        database.withConnection { conn ->
            conn.prepare(
                """
                INSERT OR REPLACE INTO download_tasks (
                    task_id, dedup_key, platform, post_id, item_id, title, quality_label,
                    export_mode, status, stage_message, downloaded_bytes, total_bytes,
                    location_type, location_value, error_message, payload_json,
                    created_at_ms, updated_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { stmt ->
                stmt.bindText(1, task.taskId)
                stmt.bindText(2, task.dedupKey)
                stmt.bindText(3, task.platform.name)
                stmt.bindText(4, task.postId)
                stmt.bindText(5, task.itemId)
                stmt.bindText(6, task.title)
                stmt.bindText(7, task.qualityLabel)
                stmt.bindText(8, task.exportMode.name)
                stmt.bindText(9, task.status.name)
                stmt.bindText(10, task.stageMessage)
                stmt.bindLong(11, task.downloadedBytes)
                stmt.bindLong(12, task.totalBytes)
                when (val loc = task.location) {
                    is StoredMediaLocation.ContentUri -> {
                        stmt.bindText(13, "CONTENT_URI")
                        stmt.bindText(14, loc.uri)
                    }
                    is StoredMediaLocation.FilePath -> {
                        stmt.bindText(13, "FILE_PATH")
                        stmt.bindText(14, loc.path)
                    }
                    null -> {
                        stmt.bindNull(13)
                        stmt.bindNull(14)
                    }
                }
                val err = task.errorMessage
                if (err != null) stmt.bindText(15, err) else stmt.bindNull(15)
                stmt.bindText(16, task.payloadJson)
                stmt.bindLong(17, task.createdAtEpochMs)
                stmt.bindLong(18, task.updatedAtEpochMs)
                stmt.step()
            }
        }
        refreshFlow()
    }

    override suspend fun deleteById(taskId: String) {
        database.withConnection { conn ->
            conn.prepare("DELETE FROM download_tasks WHERE task_id = ?").use { stmt ->
                stmt.bindText(1, taskId)
                stmt.step()
            }
        }
        refreshFlow()
    }

    override suspend fun clearCompleted() {
        database.withConnection { conn ->
            conn.prepare("DELETE FROM download_tasks WHERE status = ?").use { stmt ->
                stmt.bindText(1, DownloadTaskStatus.COMPLETED.name)
                stmt.step()
            }
        }
        refreshFlow()
    }

    override suspend fun recoverInterruptedTasks() {
        database.withConnection { conn ->
            conn.prepare(
                """
                UPDATE download_tasks
                SET status = ?, stage_message = ?
                WHERE status IN (?, ?, ?, ?)
                """.trimIndent()
            ).use { stmt ->
                stmt.bindText(1, DownloadTaskStatus.PAUSED.name)
                stmt.bindText(2, "应用重启后已暂停，点击重试继续")
                stmt.bindText(3, DownloadTaskStatus.QUEUED.name)
                stmt.bindText(4, DownloadTaskStatus.DOWNLOADING.name)
                stmt.bindText(5, DownloadTaskStatus.POST_PROCESSING.name)
                stmt.bindText(6, DownloadTaskStatus.SAVING.name)
                stmt.step()
            }
        }
        refreshFlow()
    }

    private suspend fun refreshFlow() {
        val list = database.withConnection { conn ->
            val items = mutableListOf<DownloadTaskRecord>()
            conn.prepare("SELECT * FROM download_tasks ORDER BY created_at_ms DESC").use { stmt ->
                while (stmt.step()) {
                    items.add(readTaskRow(stmt))
                }
            }
            items
        }
        state.value = list
    }

    private fun readTaskRow(stmt: androidx.sqlite.SQLiteStatement): DownloadTaskRecord {
        val locType = if (stmt.isNull(12)) null else stmt.getText(12)
        val locValue = if (stmt.isNull(13)) null else stmt.getText(13)
        val location = when {
            locType == "CONTENT_URI" && locValue != null -> StoredMediaLocation.ContentUri(locValue)
            locType == "FILE_PATH" && locValue != null -> StoredMediaLocation.FilePath(locValue)
            else -> null
        }
        return DownloadTaskRecord(
            taskId = stmt.getText(0),
            dedupKey = stmt.getText(1),
            platform = Platform.valueOf(stmt.getText(2)),
            postId = stmt.getText(3),
            itemId = stmt.getText(4),
            title = stmt.getText(5),
            qualityLabel = stmt.getText(6),
            exportMode = LivePhotoExportMode.valueOf(stmt.getText(7)),
            status = DownloadTaskStatus.valueOf(stmt.getText(8)),
            stageMessage = stmt.getText(9),
            downloadedBytes = stmt.getLong(10),
            totalBytes = stmt.getLong(11),
            location = location,
            errorMessage = if (stmt.isNull(14)) null else stmt.getText(14),
            payloadJson = stmt.getText(15),
            createdAtEpochMs = stmt.getLong(16),
            updatedAtEpochMs = stmt.getLong(17)
        )
    }
}

class SqliteDownloadHistoryRepository(
    private val database: GlimpseSqliteDatabase
) : DownloadHistoryRepository {
    private val state = MutableStateFlow<List<DownloadHistoryEntry>>(emptyList())
    override val entries: Flow<List<DownloadHistoryEntry>> = state.asStateFlow()

    suspend fun initialize() {
        refreshFlow()
    }

    override suspend fun findByDedupKey(dedupKey: String): DownloadHistoryEntry? =
        database.withConnection { conn ->
            conn.prepare("SELECT * FROM download_history WHERE dedup_key = ? LIMIT 1").use { stmt ->
                stmt.bindText(1, dedupKey)
                if (stmt.step()) readHistoryRow(stmt) else null
            }
        }

    override suspend fun upsert(entry: DownloadHistoryEntry) {
        database.withConnection { conn ->
            conn.prepare(
                """
                INSERT OR REPLACE INTO download_history (
                    dedup_key, platform, post_id, item_id, title, quality_label,
                    location_type, location_value, saved_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { stmt ->
                stmt.bindText(1, entry.dedupKey)
                stmt.bindText(2, entry.platform.name)
                stmt.bindText(3, entry.postId)
                stmt.bindText(4, entry.itemId)
                stmt.bindText(5, entry.title)
                stmt.bindText(6, entry.qualityLabel)
                when (val loc = entry.location) {
                    is StoredMediaLocation.ContentUri -> {
                        stmt.bindText(7, "CONTENT_URI")
                        stmt.bindText(8, loc.uri)
                    }
                    is StoredMediaLocation.FilePath -> {
                        stmt.bindText(7, "FILE_PATH")
                        stmt.bindText(8, loc.path)
                    }
                }
                stmt.bindLong(9, entry.savedAtEpochMs)
                stmt.step()
            }
        }
        refreshFlow()
    }

    override suspend fun deleteByDedupKey(dedupKey: String) {
        database.withConnection { conn ->
            conn.prepare("DELETE FROM download_history WHERE dedup_key = ?").use { stmt ->
                stmt.bindText(1, dedupKey)
                stmt.step()
            }
        }
        refreshFlow()
    }

    override suspend fun clearAll() {
        database.withConnection { conn ->
            conn.prepare("DELETE FROM download_history").use { stmt ->
                stmt.step()
            }
        }
        refreshFlow()
    }

    private suspend fun refreshFlow() {
        val list = database.withConnection { conn ->
            val items = mutableListOf<DownloadHistoryEntry>()
            conn.prepare("SELECT * FROM download_history ORDER BY saved_at_ms DESC").use { stmt ->
                while (stmt.step()) {
                    items.add(readHistoryRow(stmt))
                }
            }
            items
        }
        state.value = list
    }

    private fun readHistoryRow(stmt: androidx.sqlite.SQLiteStatement): DownloadHistoryEntry {
        val locType = stmt.getText(6)
        val locValue = stmt.getText(7)
        val location = if (locType == "CONTENT_URI") {
            StoredMediaLocation.ContentUri(locValue)
        } else {
            StoredMediaLocation.FilePath(locValue)
        }
        return DownloadHistoryEntry(
            dedupKey = stmt.getText(0),
            platform = Platform.valueOf(stmt.getText(1)),
            postId = stmt.getText(2),
            itemId = stmt.getText(3),
            title = stmt.getText(4),
            qualityLabel = stmt.getText(5),
            location = location,
            savedAtEpochMs = stmt.getLong(8)
        )
    }
}
