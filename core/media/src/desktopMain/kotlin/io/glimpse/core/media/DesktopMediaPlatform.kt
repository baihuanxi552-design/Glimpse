package io.glimpse.core.media

import io.glimpse.core.model.ImageFormat
import io.glimpse.core.model.StoredMediaLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 自动探测 Windows 本机可用的 ffmpeg.exe 路径（优先用户配置，其次 PATH 与常见 winget 安装目录）。
 */
object DesktopFfmpegDetector {
    fun detect(configuredPath: String = ""): String? {
        if (configuredPath.isNotBlank() && File(configuredPath).exists()) {
            return configuredPath
        }
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            val candidate = File(dir, "ffmpeg.exe")
            if (candidate.isFile) return candidate.absolutePath
        }
        val localAppData = System.getenv("LOCALAPPDATA").orEmpty()
        if (localAppData.isNotBlank()) {
            val wingetDir = File(localAppData, "Microsoft/WinGet/Packages")
            if (wingetDir.isDirectory) {
                val found = wingetDir.walkTopDown()
                    .maxDepth(4)
                    .firstOrNull { it.name.equals("ffmpeg.exe", ignoreCase = true) && it.isFile }
                if (found != null) return found.absolutePath
            }
        }
        return null
    }
}

/**
 * Windows 桌面端图像转码器：
 * 1. 已是标准 JPEG（FF D8 FF）零转码直通；
 * 2. WebP / PNG 等优先通过 Compose 自带 Skiko 以 Quality 100 编码为标准 JPEG；
 * 3. 若遇 Skiko 不支持解码的 HEIC/HEIF，兜底调用本机 FFmpeg 转最高质量 JPEG。
 */
class DesktopImageTranscoder(
    private val ffmpegPathProvider: () -> String? = { DesktopFfmpegDetector.detect() }
) : ImageTranscoder {
    override suspend fun transcodeToJpegQ100(
        sourceBytes: ByteArray,
        sourceFormat: ImageFormat
    ): ByteArray = withContext(Dispatchers.IO) {
        if (MotionPhotoMuxer.isStandardJpeg(sourceBytes)) {
            return@withContext sourceBytes
        }

        val skikoEncoded = runCatching {
            val image = Image.makeFromEncoded(sourceBytes)
            image.use {
                it.encodeToData(EncodedImageFormat.JPEG, 100)?.bytes
            }
        }.getOrNull()

        if (skikoEncoded != null && MotionPhotoMuxer.isStandardJpeg(skikoEncoded)) {
            return@withContext skikoEncoded
        }

        transcodeViaFfmpeg(sourceBytes, sourceFormat)
    }

    private fun transcodeViaFfmpeg(sourceBytes: ByteArray, sourceFormat: ImageFormat): ByteArray {
        val ffmpeg = ffmpegPathProvider() ?: "ffmpeg"
        val ext = when (sourceFormat) {
            ImageFormat.HEIC -> "heic"
            ImageFormat.WEBP -> "webp"
            ImageFormat.PNG -> "png"
            else -> "img"
        }
        val tempIn = Files.createTempFile("glimpse_in_", ".$ext").toFile()
        val tempOut = Files.createTempFile("glimpse_out_", ".jpg").toFile()
        return try {
            tempIn.writeBytes(sourceBytes)
            val proc = ProcessBuilder(
                ffmpeg,
                "-y",
                "-i", tempIn.absolutePath,
                "-q:v", "1",
                tempOut.absolutePath
            ).redirectErrorStream(true).start()
            val exitCode = proc.waitFor()
            check(exitCode == 0 && tempOut.exists() && tempOut.length() > 0L) {
                "桌面端 Skiko 与 FFmpeg 均无法将图片（$sourceFormat）转换为 JPEG"
            }
            tempOut.readBytes()
        } finally {
            tempIn.delete()
            tempOut.delete()
        }
    }
}

/**
 * Windows 桌面端无损音视频混流器（基于 FFmpeg `-c copy -movflags +faststart`）。
 */
class DesktopMediaStreamMuxer(
    private val ffmpegPathProvider: () -> String? = { DesktopFfmpegDetector.detect() }
) : MediaStreamMuxer {
    override suspend fun muxVideoAndAudio(
        videoTempPath: String,
        audioTempPath: String,
        outputPath: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val ffmpeg = ffmpegPathProvider()
                ?: error("未检测到本机 FFmpeg，请在设置中配置 ffmpeg.exe 路径")
            val proc = ProcessBuilder(
                ffmpeg,
                "-y",
                "-i", videoTempPath,
                "-i", audioTempPath,
                "-c", "copy",
                "-movflags", "+faststart",
                outputPath
            ).redirectErrorStream(true).start()
            val outputLog = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            check(exitCode == 0 && File(outputPath).exists()) {
                "FFmpeg 无损混流失败（exit=$exitCode）：${outputLog.takeLast(300)}"
            }
        }
    }

    override suspend fun convertVideoToAnimatedGif(
        videoTempPath: String,
        outputGifPath: String,
        maxFps: Int,
        maxWidth: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val ffmpeg = ffmpegPathProvider()
                ?: error("未检测到本机 FFmpeg，请在设置中心配置 ffmpeg.exe 路径，或将动图导出格式设为 MP4")
            val filter =
                "fps=$maxFps,scale='min($maxWidth,iw)':-1:flags=lanczos,split[s0][s1];[s0]palettegen=stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=3"
            val proc = ProcessBuilder(
                ffmpeg,
                "-y",
                "-i", videoTempPath,
                "-vf", filter,
                "-loop", "0",
                outputGifPath
            ).redirectErrorStream(true).start()
            val outputLog = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            check(exitCode == 0 && File(outputGifPath).exists() && File(outputGifPath).length() > 0L) {
                "FFmpeg 转码 GIF 失败（exit=$exitCode）：${outputLog.takeLast(300)}"
            }
        }
    }

    override suspend fun convertVideoToAnimatedWebp(
        videoTempPath: String,
        outputWebpPath: String,
        maxFps: Int,
        maxWidth: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val ffmpeg = ffmpegPathProvider()
                ?: error("未检测到本机 FFmpeg，请在设置中心配置 ffmpeg.exe 路径，或将动图导出格式设为 MP4")
            val filter = "fps=$maxFps,scale='min($maxWidth,iw)':-1:flags=lanczos"
            val proc = ProcessBuilder(
                ffmpeg,
                "-y",
                "-i", videoTempPath,
                "-vcodec", "libwebp",
                "-vf", filter,
                "-lossless", "0",
                "-compression_level", "4",
                "-q:v", "80",
                "-loop", "0",
                "-preset", "default",
                "-an",
                "-vsync", "0",
                outputWebpPath
            ).redirectErrorStream(true).start()
            val outputLog = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            check(exitCode == 0 && File(outputWebpPath).exists() && File(outputWebpPath).length() > 0L) {
                "FFmpeg 转码动态 WebP 失败（exit=$exitCode）：${outputLog.takeLast(300)}"
            }
        }
    }
}

class DesktopMediaStorage(
    private val baseDirProvider: () -> File = {
        File(System.getProperty("user.home"), "Pictures/Glimpse")
    }
) : MediaStorage {
    constructor(baseOutputDir: File) : this({ baseOutputDir })

    override suspend fun saveImage(
        bytes: ByteArray,
        fileName: String,
        subDir: String,
        mimeType: String
    ): Result<StoredMediaLocation> = withContext(Dispatchers.IO) {
        runCatching {
            val targetDir = File(baseDirProvider(), subDir).apply { mkdirs() }
            val tempFile = File(targetDir, "$fileName.part")
            val finalFile = File(targetDir, fileName)
            tempFile.writeBytes(bytes)
            Files.move(tempFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            StoredMediaLocation.FilePath(finalFile.absolutePath)
        }
    }

    override suspend fun saveFileFromPath(
        tempFilePath: String,
        fileName: String,
        subDir: String,
        mimeType: String
    ): Result<StoredMediaLocation> = withContext(Dispatchers.IO) {
        runCatching {
            val targetDir = File(baseDirProvider(), subDir).apply { mkdirs() }
            val tempTarget = File(targetDir, "$fileName.part")
            val finalFile = File(targetDir, fileName)
            Files.copy(File(tempFilePath).toPath(), tempTarget.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.move(tempTarget.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            StoredMediaLocation.FilePath(finalFile.absolutePath)
        }
    }
}
