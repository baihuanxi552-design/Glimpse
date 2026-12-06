package io.glimpse.core.media

import io.glimpse.core.database.AppSettings
import io.glimpse.core.database.DownloadHistoryEntry
import io.glimpse.core.database.DownloadHistoryRepository
import io.glimpse.core.database.DownloadTaskRecord
import io.glimpse.core.database.DownloadTaskRepository
import io.glimpse.core.database.DownloadTaskStatus
import io.glimpse.core.database.SettingsRepository
import io.glimpse.core.model.AudioTrack
import io.glimpse.core.model.GifExportFormat
import io.glimpse.core.model.ImageFormat
import io.glimpse.core.model.LivePhotoExportMode
import io.glimpse.core.model.MediaItem
import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.Platform
import io.glimpse.core.model.StoredMediaLocation
import io.glimpse.core.model.VideoStream
import io.glimpse.core.network.GlimpseHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 持久化到 SQLite 的可重放任务载荷（支持暂停/失败/重启后恢复重试）。
 */
@Serializable
sealed interface DownloadTaskPayload {
    @Serializable
    data class VideoPayload(
        val postTitle: String,
        val authorName: String,
        val stream: VideoStream,
        val index: Int = 0,
        val isAnimatedGif: Boolean = false,
        val gifExportFormat: GifExportFormat = GifExportFormat.MP4
    ) : DownloadTaskPayload

    @Serializable
    data class StaticImagePayload(
        val postTitle: String,
        val authorName: String,
        val index: Int,
        val imageUrl: String,
        val fallbackUrls: List<String>,
        val headers: Map<String, String>
    ) : DownloadTaskPayload

    @Serializable
    data class LivePhotoPayload(
        val postTitle: String,
        val authorName: String,
        val index: Int,
        val imageUrl: String,
        val imageFallbacks: List<String>,
        val imageHeaders: Map<String, String>,
        val videoUrls: List<String>,
        val videoHeaders: Map<String, String>,
        val presentationTimestampUs: Long
    ) : DownloadTaskPayload

    @Serializable
    data class AudioPayload(
        val postTitle: String,
        val authorName: String,
        val audio: AudioTrack
    ) : DownloadTaskPayload
}

/**
 * 端到端下载调度器：
 * 运行在全局应用常驻作用域（AppContainer scope），保证界面销毁后任务不中断。
 * 串联下载、转码、MotionPhotoMuxer 封装、音视频混流、存储入库与 SQLite 去重历史。
 */
class DownloadManager(
    private val appScope: CoroutineScope,
    private val downloader: ResilientMediaDownloader,
    private val imageTranscoder: ImageTranscoder,
    private val streamMuxer: MediaStreamMuxer,
    private val mediaStorage: MediaStorage,
    private val taskRepository: DownloadTaskRepository,
    private val historyRepository: DownloadHistoryRepository,
    private val settingsRepository: SettingsRepository,
    private val workTempDir: File
) {
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val semaphore = Semaphore(3)

    val tasks: Flow<List<DownloadTaskRecord>> get() = taskRepository.tasks
    val history: Flow<List<DownloadHistoryEntry>> get() = historyRepository.entries

    suspend fun initialize() {
        taskRepository.recoverInterruptedTasks()
        (historyRepository as? io.glimpse.core.database.SqliteDownloadHistoryRepository)?.initialize()
    }

    fun buildDedupKey(
        platform: Platform,
        postId: String,
        itemId: String,
        exportMode: LivePhotoExportMode,
        qualitySignature: String
    ): String = "${platform.name}_${postId}_${itemId}_${exportMode.name}_$qualitySignature"

    suspend fun enqueueVideo(
        post: MediaPost,
        item: MediaItem.VideoItem,
        selectedStream: VideoStream,
        gifExportFormatOverride: GifExportFormat? = null
    ): String {
        val settings = settingsRepository.settings.first()
        val effectiveGifFormat = if (item.isAnimatedGif) {
            gifExportFormatOverride ?: settings.gifExportFormat
        } else {
            GifExportFormat.MP4
        }
        val qualitySig = if (item.isAnimatedGif) {
            "${selectedStream.streamId}_${effectiveGifFormat.name}"
        } else {
            selectedStream.streamId
        }
        val dedupKey = buildDedupKey(
            platform = post.platform,
            postId = post.id,
            itemId = item.itemId,
            exportMode = settings.livePhotoExportMode,
            qualitySignature = qualitySig
        )
        val payload = DownloadTaskPayload.VideoPayload(
            postTitle = post.title,
            authorName = post.author.nickname,
            stream = selectedStream,
            index = item.index,
            isAnimatedGif = item.isAnimatedGif,
            gifExportFormat = effectiveGifFormat
        )
        val qualityLabel = if (item.isAnimatedGif) {
            "GIF (${effectiveGifFormat.shortLabel})"
        } else {
            selectedStream.label
        }
        return submitTask(
            dedupKey = dedupKey,
            platform = post.platform,
            postId = post.id,
            itemId = item.itemId,
            title = if (post.items.size > 1) "${post.title} #${item.index + 1}" else post.title,
            qualityLabel = qualityLabel,
            exportMode = settings.livePhotoExportMode,
            payload = payload
        )
    }

    suspend fun enqueueStaticImage(
        post: MediaPost,
        item: MediaItem.StaticImageItem
    ): String {
        val settings = settingsRepository.settings.first()
        val dedupKey = buildDedupKey(
            platform = post.platform,
            postId = post.id,
            itemId = item.itemId,
            exportMode = settings.livePhotoExportMode,
            qualitySignature = "orig_img"
        )
        val payload = DownloadTaskPayload.StaticImagePayload(
            postTitle = post.title,
            authorName = post.author.nickname,
            index = item.index,
            imageUrl = item.image.preferredUrl,
            fallbackUrls = item.image.fallbackUrls,
            headers = item.image.headers
        )
        return submitTask(
            dedupKey = dedupKey,
            platform = post.platform,
            postId = post.id,
            itemId = item.itemId,
            title = "${post.title} #${item.index + 1}",
            qualityLabel = "原图 ${item.image.width}x${item.image.height}",
            exportMode = settings.livePhotoExportMode,
            payload = payload
        )
    }

    suspend fun enqueueLivePhoto(
        post: MediaPost,
        item: MediaItem.LivePhotoItem
    ): String {
        val settings = settingsRepository.settings.first()
        val bestMotionStream = item.motionVideoStreams.firstOrNull()
            ?: error("实况项 ${item.itemId} 缺少有效配套视频流")
        val dedupKey = buildDedupKey(
            platform = post.platform,
            postId = post.id,
            itemId = item.itemId,
            exportMode = settings.livePhotoExportMode,
            qualitySignature = bestMotionStream.streamId
        )
        val payload = DownloadTaskPayload.LivePhotoPayload(
            postTitle = post.title,
            authorName = post.author.nickname,
            index = item.index,
            imageUrl = item.image.preferredUrl,
            imageFallbacks = item.image.fallbackUrls,
            imageHeaders = item.image.headers,
            videoUrls = bestMotionStream.videoUrls,
            videoHeaders = bestMotionStream.headers,
            presentationTimestampUs = item.presentationTimestampUs
        )
        val modeLabel = if (settings.livePhotoExportMode == LivePhotoExportMode.SEPARATE_FILES) {
            "实况分离"
        } else {
            "动态照片"
        }
        return submitTask(
            dedupKey = dedupKey,
            platform = post.platform,
            postId = post.id,
            itemId = item.itemId,
            title = "${post.title} 实况#${item.index + 1}",
            qualityLabel = "$modeLabel · ${bestMotionStream.label}",
            exportMode = settings.livePhotoExportMode,
            payload = payload
        )
    }

    suspend fun enqueueBackgroundMusic(
        post: MediaPost,
        audio: AudioTrack
    ): String {
        val settings = settingsRepository.settings.first()
        val dedupKey = buildDedupKey(
            platform = post.platform,
            postId = post.id,
            itemId = "bgm_${audio.id}",
            exportMode = settings.livePhotoExportMode,
            qualitySignature = audio.codec
        )
        val payload = DownloadTaskPayload.AudioPayload(
            postTitle = post.title,
            authorName = post.author.nickname,
            audio = audio
        )
        return submitTask(
            dedupKey = dedupKey,
            platform = post.platform,
            postId = post.id,
            itemId = "bgm_${audio.id}",
            title = "${audio.title ?: post.title} (BGM)",
            qualityLabel = "BGM · ${audio.codec.uppercase()}",
            exportMode = settings.livePhotoExportMode,
            payload = payload
        )
    }

    fun pause(taskId: String) {
        activeJobs.remove(taskId)?.cancel(CancellationException("USER_PAUSED"))
        appScope.launch {
            val rec = taskRepository.findById(taskId) ?: return@launch
            taskRepository.upsert(
                rec.copy(
                    status = DownloadTaskStatus.PAUSED,
                    stageMessage = "已暂停",
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }
    }

    fun cancel(taskId: String) {
        activeJobs.remove(taskId)?.cancel(CancellationException("USER_CANCELLED"))
        appScope.launch {
            val rec = taskRepository.findById(taskId) ?: return@launch
            taskRepository.upsert(
                rec.copy(
                    status = DownloadTaskStatus.CANCELLED,
                    stageMessage = "已取消",
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }
    }

    fun retry(taskId: String) {
        appScope.launch {
            val rec = taskRepository.findById(taskId) ?: return@launch
            if (rec.payloadJson.isBlank()) return@launch
            val payload = GlimpseHttpClient.sharedJson.decodeFromString<DownloadTaskPayload>(rec.payloadJson)
            val reset = rec.copy(
                status = DownloadTaskStatus.QUEUED,
                stageMessage = "排队重试中...",
                errorMessage = null,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            taskRepository.upsert(reset)
            launchExecution(reset, payload)
        }
    }

    private suspend fun submitTask(
        dedupKey: String,
        platform: Platform,
        postId: String,
        itemId: String,
        title: String,
        qualityLabel: String,
        exportMode: LivePhotoExportMode,
        payload: DownloadTaskPayload
    ): String {
        val now = System.currentTimeMillis()
        val taskId = "${postId}_${itemId}_${UUID.randomUUID().toString().take(8)}"
        val record = DownloadTaskRecord(
            taskId = taskId,
            dedupKey = dedupKey,
            platform = platform,
            postId = postId,
            itemId = itemId,
            title = title,
            qualityLabel = qualityLabel,
            exportMode = exportMode,
            status = DownloadTaskStatus.QUEUED,
            stageMessage = "排队中...",
            payloadJson = GlimpseHttpClient.sharedJson.encodeToString(payload),
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
        taskRepository.upsert(record)
        launchExecution(record, payload)
        return taskId
    }

    private fun launchExecution(initialRecord: DownloadTaskRecord, payload: DownloadTaskPayload) {
        val job = appScope.launch {
            semaphore.withPermit {
                var current = initialRecord
                try {
                    val settings = settingsRepository.settings.first()
                    current = updateTask(
                        current,
                        status = DownloadTaskStatus.DOWNLOADING,
                        stageMessage = "正在下载媒体流..."
                    )

                    val savedLocation = when (payload) {
                        is DownloadTaskPayload.VideoPayload -> executeVideoPipeline(
                            record = current,
                            payload = payload,
                            settings = settings,
                            onStage = { st, msg ->
                                current = updateTask(current, status = st, stageMessage = msg)
                            },
                            onProgress = { d, t ->
                                current = current.copy(downloadedBytes = d, totalBytes = t)
                                appScope.launch { taskRepository.upsert(current) }
                            }
                        )
                        is DownloadTaskPayload.StaticImagePayload -> executeStaticImagePipeline(current, payload, settings) { d, t ->
                            current = current.copy(downloadedBytes = d, totalBytes = t)
                        }
                        is DownloadTaskPayload.LivePhotoPayload -> executeLivePhotoPipeline(
                            record = current,
                            payload = payload,
                            settings = settings,
                            onStage = { st, msg ->
                                current = updateTask(current, status = st, stageMessage = msg)
                            },
                            onProgress = { d, t ->
                                current = current.copy(downloadedBytes = d, totalBytes = t)
                            }
                        )
                        is DownloadTaskPayload.AudioPayload -> executeAudioPipeline(current, payload, settings) { d, t ->
                            current = current.copy(downloadedBytes = d, totalBytes = t)
                        }
                    }

                    val doneTime = System.currentTimeMillis()
                    current = updateTask(
                        current.copy(location = savedLocation),
                        status = DownloadTaskStatus.COMPLETED,
                        stageMessage = "已完成并入库"
                    )
                    historyRepository.upsert(
                        DownloadHistoryEntry(
                            dedupKey = current.dedupKey,
                            platform = current.platform,
                            postId = current.postId,
                            itemId = current.itemId,
                            title = current.title,
                            qualityLabel = current.qualityLabel,
                            location = savedLocation,
                            savedAtEpochMs = doneTime
                        )
                    )
                } catch (ce: CancellationException) {
                    val reason = ce.message
                    if (reason != "USER_PAUSED" && reason != "USER_CANCELLED") {
                        updateTask(current, DownloadTaskStatus.CANCELLED, "任务已取消")
                    }
                    throw ce
                } catch (t: Throwable) {
                    updateTask(
                        current.copy(errorMessage = t.message ?: t.javaClass.simpleName),
                        status = DownloadTaskStatus.FAILED,
                        stageMessage = "失败：${t.message ?: "未知错误"}"
                    )
                } finally {
                    activeJobs.remove(initialRecord.taskId)
                }
            }
        }
        activeJobs[initialRecord.taskId] = job
    }

    private suspend fun executeVideoPipeline(
        record: DownloadTaskRecord,
        payload: DownloadTaskPayload.VideoPayload,
        settings: AppSettings,
        onStage: suspend (DownloadTaskStatus, String) -> Unit,
        onProgress: (Long, Long) -> Unit
    ): StoredMediaLocation {
        workTempDir.mkdirs()
        val videoTemp = Files.createTempFile(workTempDir.toPath(), "vid_", ".mp4").toFile()
        val audioTemp = Files.createTempFile(workTempDir.toPath(), "aud_", ".m4a").toFile()
        val muxedTemp = Files.createTempFile(workTempDir.toPath(), "mux_", ".mp4").toFile()
        val gifTemp = Files.createTempFile(workTempDir.toPath(), "gif_", ".gif").toFile()
        val webpTemp = Files.createTempFile(workTempDir.toPath(), "webp_", ".webp").toFile()
        try {
            downloader.downloadToFile(
                urls = payload.stream.videoUrls,
                targetFile = videoTemp,
                headers = payload.stream.headers,
                onProgress = onProgress
            ).getOrThrow()

            val (subDir, baseName) = FileNameSanitizer.renderPathTemplate(
                template = settings.namingTemplate,
                platform = record.platform,
                author = payload.authorName,
                postId = record.postId,
                index = payload.index,
                title = payload.postTitle,
                quality = if (payload.isAnimatedGif) "GIF" else payload.stream.label,
                timestampMs = record.createdAtEpochMs
            )

            // X 动图（animated_gif）多格式封装分支
            if (payload.isAnimatedGif && payload.gifExportFormat != GifExportFormat.MP4) {
                when (payload.gifExportFormat) {
                    GifExportFormat.GIF -> {
                        onStage(DownloadTaskStatus.POST_PROCESSING, "正在封装为动态 GIF 表情包...")
                        streamMuxer.convertVideoToAnimatedGif(
                            videoTempPath = videoTemp.absolutePath,
                            outputGifPath = gifTemp.absolutePath
                        ).getOrThrow()
                        onStage(DownloadTaskStatus.SAVING, "正在保存 GIF 入库...")
                        return mediaStorage.saveFileFromPath(
                            tempFilePath = gifTemp.absolutePath,
                            fileName = "$baseName.gif",
                            subDir = subDir,
                            mimeType = "image/gif"
                        ).getOrThrow()
                    }
                    GifExportFormat.WEBP -> {
                        onStage(DownloadTaskStatus.POST_PROCESSING, "正在封装为动态 WebP 动图...")
                        streamMuxer.convertVideoToAnimatedWebp(
                            videoTempPath = videoTemp.absolutePath,
                            outputWebpPath = webpTemp.absolutePath
                        ).getOrThrow()
                        onStage(DownloadTaskStatus.SAVING, "正在保存动态 WebP 入库...")
                        return mediaStorage.saveFileFromPath(
                            tempFilePath = webpTemp.absolutePath,
                            fileName = "$baseName.webp",
                            subDir = subDir,
                            mimeType = "image/webp"
                        ).getOrThrow()
                    }
                    GifExportFormat.BOTH_GIF_AND_MP4 -> {
                        onStage(DownloadTaskStatus.SAVING, "正在保存原始 MP4...")
                        mediaStorage.saveFileFromPath(
                            tempFilePath = videoTemp.absolutePath,
                            fileName = "$baseName.mp4",
                            subDir = subDir,
                            mimeType = "video/mp4"
                        ).getOrThrow()

                        onStage(DownloadTaskStatus.POST_PROCESSING, "正在同步封装动态 GIF 表情包...")
                        streamMuxer.convertVideoToAnimatedGif(
                            videoTempPath = videoTemp.absolutePath,
                            outputGifPath = gifTemp.absolutePath
                        ).getOrThrow()
                        onStage(DownloadTaskStatus.SAVING, "正在保存 GIF 入库...")
                        return mediaStorage.saveFileFromPath(
                            tempFilePath = gifTemp.absolutePath,
                            fileName = "$baseName.gif",
                            subDir = subDir,
                            mimeType = "image/gif"
                        ).getOrThrow()
                    }
                    GifExportFormat.MP4 -> Unit
                }
            }

            val audioTrack = payload.stream.audioTrack
            val finalTempFile = if (audioTrack != null) {
                onStage(DownloadTaskStatus.POST_PROCESSING, "正在下载音轨并无损混流...")
                downloader.downloadToFile(
                    urls = audioTrack.urls,
                    targetFile = audioTemp,
                    headers = audioTrack.headers,
                    onProgress = { _, _ -> }
                ).getOrThrow()
                streamMuxer.muxVideoAndAudio(
                    videoTempPath = videoTemp.absolutePath,
                    audioTempPath = audioTemp.absolutePath,
                    outputPath = muxedTemp.absolutePath
                ).getOrThrow()
                muxedTemp
            } else {
                videoTemp
            }

            onStage(DownloadTaskStatus.SAVING, "正在保存入库...")
            return mediaStorage.saveFileFromPath(
                tempFilePath = finalTempFile.absolutePath,
                fileName = "$baseName.mp4",
                subDir = subDir,
                mimeType = "video/mp4"
            ).getOrThrow()
        } finally {
            videoTemp.delete()
            audioTemp.delete()
            muxedTemp.delete()
            gifTemp.delete()
            webpTemp.delete()
        }
    }

    private suspend fun executeStaticImagePipeline(
        record: DownloadTaskRecord,
        payload: DownloadTaskPayload.StaticImagePayload,
        settings: AppSettings,
        onProgress: (Long, Long) -> Unit
    ): StoredMediaLocation {
        val rawBytes = downloader.downloadToBytes(
            urls = listOf(payload.imageUrl) + payload.fallbackUrls,
            headers = payload.headers,
            onProgress = onProgress
        ).getOrThrow()

        val format = detectMagicFormat(rawBytes)
        val (finalBytes, ext, mime) = when (format) {
            ImageFormat.JPEG -> Triple(rawBytes, "jpg", "image/jpeg")
            ImageFormat.PNG -> Triple(rawBytes, "png", "image/png")
            else -> {
                val jpg = imageTranscoder.transcodeToJpegQ100(rawBytes, format)
                Triple(jpg, "jpg", "image/jpeg")
            }
        }

        val (subDir, baseName) = FileNameSanitizer.renderPathTemplate(
            template = settings.namingTemplate,
            platform = record.platform,
            author = payload.authorName,
            postId = record.postId,
            index = payload.index,
            title = payload.postTitle,
            quality = "orig",
            timestampMs = record.createdAtEpochMs
        )
        return mediaStorage.saveImage(
            bytes = finalBytes,
            fileName = "$baseName.$ext",
            subDir = subDir,
            mimeType = mime
        ).getOrThrow()
    }

    private suspend fun executeLivePhotoPipeline(
        record: DownloadTaskRecord,
        payload: DownloadTaskPayload.LivePhotoPayload,
        settings: AppSettings,
        onStage: suspend (DownloadTaskStatus, String) -> Unit,
        onProgress: (Long, Long) -> Unit
    ): StoredMediaLocation {
        val rawImageBytes = downloader.downloadToBytes(
            urls = listOf(payload.imageUrl) + payload.imageFallbacks,
            headers = payload.imageHeaders,
            onProgress = onProgress
        ).getOrThrow()

        val mp4Bytes = downloader.downloadToBytes(
            urls = payload.videoUrls,
            headers = payload.videoHeaders
        ).getOrThrow()

        onStage(DownloadTaskStatus.POST_PROCESSING, "正在预处理图像与封装实况...")
        val detectedImgFormat = detectMagicFormat(rawImageBytes)
        val standardJpegBytes = if (detectedImgFormat == ImageFormat.JPEG) {
            rawImageBytes
        } else {
            imageTranscoder.transcodeToJpegQ100(rawImageBytes, detectedImgFormat)
        }

        val (subDir, baseName) = FileNameSanitizer.renderPathTemplate(
            template = settings.namingTemplate,
            platform = record.platform,
            author = payload.authorName,
            postId = record.postId,
            index = payload.index,
            title = payload.postTitle,
            quality = "live",
            timestampMs = record.createdAtEpochMs,
            prefixMvimg = settings.useMvimgPrefix && record.exportMode == LivePhotoExportMode.MOTION_PHOTO_JPG
        )

        onStage(DownloadTaskStatus.SAVING, "正在保存实况入库...")
        return when (record.exportMode) {
            LivePhotoExportMode.SEPARATE_FILES -> {
                val imgLocation = mediaStorage.saveImage(
                    bytes = standardJpegBytes,
                    fileName = "$baseName.jpg",
                    subDir = subDir,
                    mimeType = "image/jpeg"
                ).getOrThrow()
                val tempMp4 = Files.createTempFile(workTempDir.toPath(), "live_sep_", ".mp4").toFile()
                try {
                    tempMp4.writeBytes(mp4Bytes)
                    mediaStorage.saveFileFromPath(
                        tempFilePath = tempMp4.absolutePath,
                        fileName = "$baseName.mp4",
                        subDir = subDir,
                        mimeType = "video/mp4"
                    ).getOrThrow()
                } finally {
                    tempMp4.delete()
                }
                imgLocation
            }
            LivePhotoExportMode.MOTION_PHOTO_JPG,
            LivePhotoExportMode.ANIMATED_GIF_WEBP -> {
                val motionPhotoBytes = MotionPhotoMuxer.buildMotionPhoto(
                    jpegBytes = standardJpegBytes,
                    mp4Bytes = mp4Bytes,
                    presentationTimestampUs = payload.presentationTimestampUs
                )
                mediaStorage.saveImage(
                    bytes = motionPhotoBytes,
                    fileName = "$baseName.jpg",
                    subDir = subDir,
                    mimeType = "image/jpeg"
                ).getOrThrow()
            }
        }
    }

    private suspend fun executeAudioPipeline(
        record: DownloadTaskRecord,
        payload: DownloadTaskPayload.AudioPayload,
        settings: AppSettings,
        onProgress: (Long, Long) -> Unit
    ): StoredMediaLocation {
        workTempDir.mkdirs()
        val ext = if (payload.audio.codec.equals("mp3", ignoreCase = true)) "mp3" else "m4a"
        val mime = if (ext == "mp3") "audio/mpeg" else "audio/mp4"
        val tempAudio = Files.createTempFile(workTempDir.toPath(), "bgm_", ".$ext").toFile()
        try {
            downloader.downloadToFile(
                urls = payload.audio.urls,
                targetFile = tempAudio,
                headers = payload.audio.headers,
                onProgress = onProgress
            ).getOrThrow()
            val (subDir, baseName) = FileNameSanitizer.renderPathTemplate(
                template = settings.namingTemplate,
                platform = record.platform,
                author = payload.authorName,
                postId = record.postId,
                index = 0,
                title = payload.audio.title ?: payload.postTitle,
                quality = "bgm",
                timestampMs = record.createdAtEpochMs
            )
            return mediaStorage.saveFileFromPath(
                tempFilePath = tempAudio.absolutePath,
                fileName = "${baseName}_BGM.$ext",
                subDir = subDir,
                mimeType = mime
            ).getOrThrow()
        } finally {
            tempAudio.delete()
        }
    }

    private suspend fun updateTask(
        record: DownloadTaskRecord,
        status: DownloadTaskStatus,
        stageMessage: String
    ): DownloadTaskRecord {
        val updated = record.copy(
            status = status,
            stageMessage = stageMessage,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        taskRepository.upsert(updated)
        return updated
    }

    private fun detectMagicFormat(bytes: ByteArray): ImageFormat = when {
        MotionPhotoMuxer.isStandardJpeg(bytes) -> ImageFormat.JPEG
        bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() -> ImageFormat.WEBP
        bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() -> ImageFormat.PNG
        bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte() -> ImageFormat.HEIC
        else -> ImageFormat.UNKNOWN
    }
}
