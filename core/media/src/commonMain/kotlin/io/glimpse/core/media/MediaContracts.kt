package io.glimpse.core.media

import io.glimpse.core.model.ImageFormat
import io.glimpse.core.model.StoredMediaLocation

/**
 * 图像格式预处理接口：将非 JPEG（WebP / HEIC / PNG）以最高质量（Q100）转为标准 JPEG。
 */
interface ImageTranscoder {
    suspend fun transcodeToJpegQ100(sourceBytes: ByteArray, sourceFormat: ImageFormat): ByteArray
}

/**
 * 分离音视频流无损混流与动图转码封装接口。
 */
interface MediaStreamMuxer {
    suspend fun muxVideoAndAudio(
        videoTempPath: String,
        audioTempPath: String,
        outputPath: String
    ): Result<Unit>

    /** 将无声循环短视频（如 X `animated_gif`）封装为标准动态 GIF (.gif) */
    suspend fun convertVideoToAnimatedGif(
        videoTempPath: String,
        outputGifPath: String,
        maxFps: Int = 15,
        maxWidth: Int = 540
    ): Result<Unit> = Result.failure(UnsupportedOperationException("当前平台暂不支持转码为 GIF"))

    /** 将无声循环短视频封装为高画质动态 WebP (.webp) */
    suspend fun convertVideoToAnimatedWebp(
        videoTempPath: String,
        outputWebpPath: String,
        maxFps: Int = 15,
        maxWidth: Int = 640
    ): Result<Unit> = Result.failure(UnsupportedOperationException("当前平台暂不支持转码为动态 WebP"))
}

/**
 * 媒体存储入库接口（屏蔽 Android MediaStore 与 Windows 文件系统差异）。
 */
interface MediaStorage {
    suspend fun saveImage(
        bytes: ByteArray,
        fileName: String,
        subDir: String,
        mimeType: String = "image/jpeg"
    ): Result<StoredMediaLocation>

    suspend fun saveFileFromPath(
        tempFilePath: String,
        fileName: String,
        subDir: String,
        mimeType: String
    ): Result<StoredMediaLocation>
}
