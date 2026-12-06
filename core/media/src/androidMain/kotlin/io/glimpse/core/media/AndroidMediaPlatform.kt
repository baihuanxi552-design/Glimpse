package io.glimpse.core.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import io.glimpse.core.model.ImageFormat
import io.glimpse.core.model.StoredMediaLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume

class AndroidImageTranscoder : ImageTranscoder {
    override suspend fun transcodeToJpegQ100(
        sourceBytes: ByteArray,
        sourceFormat: ImageFormat
    ): ByteArray = withContext(Dispatchers.Default) {
        if (MotionPhotoMuxer.isStandardJpeg(sourceBytes)) return@withContext sourceBytes
        val bitmap = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size)
            ?: error("Android BitmapFactory 无法解码图片（格式：$sourceFormat）")
        try {
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)) {
                    "Android Bitmap 转码 JPEG Q100 失败"
                }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}

class AndroidMediaStreamMuxer : MediaStreamMuxer {
    override suspend fun muxVideoAndAudio(
        videoTempPath: String,
        audioTempPath: String,
        outputPath: String
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException("Android 端 DASH 无损混流将在二期 B 站扩展时通过 Media3 接入")
    )

    override suspend fun convertVideoToAnimatedGif(
        videoTempPath: String,
        outputGifPath: String,
        maxFps: Int,
        maxWidth: Int
    ): Result<Unit> = withContext(Dispatchers.Default) {
        runCatching {
            val frames = extractVideoFrames(videoTempPath, maxFps = maxFps, maxWidth = maxWidth)
            val rgbaFrames = frames.map { (bmp, delayMs) ->
                try {
                    val w = bmp.width
                    val h = bmp.height
                    val pixels = IntArray(w * h)
                    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
                    RgbaFrame(width = w, height = h, argbPixels = pixels, delayMs = delayMs)
                } finally {
                    bmp.recycle()
                }
            }
            val gifBytes = PureKotlinGifEncoder.encode(rgbaFrames, loopCount = 0)
            File(outputGifPath).writeBytes(gifBytes)
        }
    }

    override suspend fun convertVideoToAnimatedWebp(
        videoTempPath: String,
        outputWebpPath: String,
        maxFps: Int,
        maxWidth: Int
    ): Result<Unit> = withContext(Dispatchers.Default) {
        runCatching {
            val frames = extractVideoFrames(videoTempPath, maxFps = maxFps, maxWidth = maxWidth)
            var canvasW = 0
            var canvasH = 0
            val webpChunks = frames.map { (bmp, delayMs) ->
                try {
                    if (canvasW == 0) {
                        canvasW = bmp.width
                        canvasH = bmp.height
                    }
                    val baos = ByteArrayOutputStream()
                    val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                    check(bmp.compress(format, 82, baos)) { "Android 单帧 WebP 压缩失败" }
                    WebpFrameChunk(webpBytes = baos.toByteArray(), delayMs = delayMs)
                } finally {
                    bmp.recycle()
                }
            }
            val animatedBytes = PureKotlinAnimatedWebpMuxer.mux(
                width = canvasW,
                height = canvasH,
                frames = webpChunks,
                loopCount = 0
            )
            File(outputWebpPath).writeBytes(animatedBytes)
        }
    }

    private fun extractVideoFrames(
        videoPath: String,
        maxFps: Int,
        maxWidth: Int,
        maxFrames: Int = 150
    ): List<Pair<Bitmap, Int>> {
        val retriever = MediaMetadataRetriever()
        val result = mutableListOf<Pair<Bitmap, Int>>()
        try {
            retriever.setDataSource(videoPath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(100L) ?: 2000L
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()?.coerceAtLeast(1) ?: maxWidth
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()?.coerceAtLeast(1) ?: maxWidth

            val targetW = minOf(rawW, maxWidth).coerceAtLeast(2)
            val targetH = ((rawH.toDouble() / rawW.toDouble()) * targetW).toInt().coerceAtLeast(2)

            val desiredStepMs = (1000L / maxFps.coerceIn(5, 24)).coerceAtLeast(40L)
            val estimatedCount = ((durationMs + desiredStepMs - 1) / desiredStepMs).toInt()
            val actualCount = estimatedCount.coerceIn(1, maxFrames)
            val stepMs = if (actualCount > 1) (durationMs / actualCount).coerceAtLeast(desiredStepMs) else durationMs

            var tMs = 0L
            for (i in 0 until actualCount) {
                val frameTimeUs = tMs * 1000L
                val sampled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        frameTimeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        targetW,
                        targetH
                    )
                } else {
                    retriever.getFrameAtTime(frameTimeUs, MediaMetadataRetriever.OPTION_CLOSEST)?.let { rawBmp ->
                        if (rawBmp.width > targetW) {
                            val scaled = Bitmap.createScaledBitmap(rawBmp, targetW, targetH, true)
                            rawBmp.recycle()
                            scaled
                        } else {
                            rawBmp
                        }
                    }
                }
                if (sampled != null) {
                    val argb = if (sampled.config != Bitmap.Config.ARGB_8888) {
                        val copy = sampled.copy(Bitmap.Config.ARGB_8888, false)
                        sampled.recycle()
                        copy
                    } else {
                        sampled
                    }
                    result.add(argb to stepMs.toInt().coerceIn(30, 5000))
                }
                tMs += stepMs
                if (tMs >= durationMs) break
            }
            check(result.isNotEmpty()) { "无法从视频流解码出有效动图帧" }
            return result
        } catch (t: Throwable) {
            result.forEach { it.first.recycle() }
            throw t
        } finally {
            runCatching { retriever.release() }
        }
    }
}

/**
 * Android 媒体入库实现：
 * - API 29+ (Android 10+)：通过 MediaStore RELATIVE_PATH + IS_PENDING 原子写入并立即刷新系统相册（小米/Google Photos 实时识别实况图）；
 * - API 26~28 (Android 8~9)：写入公共媒体目录后调用 MediaScannerConnection.scanFile 触发入库并返回 content:// URI。
 */
class AndroidMediaStorage(
    private val context: Context,
    private val rootSubDirProvider: () -> String = { "Glimpse" }
) : MediaStorage {
    private fun sanitizeFolderSegment(raw: String): String =
        raw.trim()
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .trim('.', ' ', '_')

    private fun resolveRelativeSubDir(subDir: String): String {
        val root = sanitizeFolderSegment(rootSubDirProvider()).ifBlank { "Glimpse" }
        val cleanSub = sanitizeFolderSegment(subDir)
        return when {
            cleanSub.isBlank() -> root
            cleanSub.equals(root, ignoreCase = true) -> root
            else -> "$root/$cleanSub"
        }
    }

    override suspend fun saveImage(
        bytes: ByteArray,
        fileName: String,
        subDir: String,
        mimeType: String
    ): Result<StoredMediaLocation> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedSubDir = resolveRelativeSubDir(subDir)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val relativePath = "${Environment.DIRECTORY_PICTURES}/$resolvedSubDir"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore 创建图片记录失败")
                try {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: error("无法打开 MediaStore 输出流")
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    StoredMediaLocation.ContentUri(uri.toString())
                } catch (t: Throwable) {
                    resolver.delete(uri, null, null)
                    throw t
                }
            } else {
                @Suppress("DEPRECATION")
                val baseDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                val targetDir = File(baseDir, resolvedSubDir).apply { mkdirs() }
                val targetFile = File(targetDir, fileName)
                targetFile.writeBytes(bytes)
                val scannedUri = scanFileBlocking(targetFile.absolutePath, mimeType)
                if (scannedUri != null) {
                    StoredMediaLocation.ContentUri(scannedUri.toString())
                } else {
                    StoredMediaLocation.FilePath(targetFile.absolutePath)
                }
            }
        }
    }

    override suspend fun saveFileFromPath(
        tempFilePath: String,
        fileName: String,
        subDir: String,
        mimeType: String
    ): Result<StoredMediaLocation> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedSubDir = resolveRelativeSubDir(subDir)
            val isVideo = mimeType.startsWith("video/")
            val isImage = mimeType.startsWith("image/")
            val baseDirType = when {
                isImage -> Environment.DIRECTORY_PICTURES
                isVideo -> Environment.DIRECTORY_MOVIES
                else -> Environment.DIRECTORY_MUSIC
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val collection = when {
                    isImage -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$baseDirType/$resolvedSubDir")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values)
                    ?: error("MediaStore 创建媒体记录失败")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        File(tempFilePath).inputStream().use { input -> input.copyTo(out) }
                    } ?: error("无法打开 MediaStore 输出流")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    StoredMediaLocation.ContentUri(uri.toString())
                } catch (t: Throwable) {
                    resolver.delete(uri, null, null)
                    throw t
                }
            } else {
                @Suppress("DEPRECATION")
                val baseDir = Environment.getExternalStoragePublicDirectory(baseDirType)
                val targetDir = File(baseDir, resolvedSubDir).apply { mkdirs() }
                val targetFile = File(targetDir, fileName)
                File(tempFilePath).inputStream().use { input ->
                    targetFile.outputStream().use { out -> input.copyTo(out) }
                }
                val scannedUri = scanFileBlocking(targetFile.absolutePath, mimeType)
                if (scannedUri != null) {
                    StoredMediaLocation.ContentUri(scannedUri.toString())
                } else {
                    StoredMediaLocation.FilePath(targetFile.absolutePath)
                }
            }
        }
    }

    private suspend fun scanFileBlocking(path: String, mimeType: String): Uri? =
        suspendCancellableCoroutine { cont ->
            MediaScannerConnection.scanFile(
                context,
                arrayOf(path),
                arrayOf(mimeType)
            ) { _, uri ->
                if (cont.isActive) cont.resume(uri)
            }
        }
}
