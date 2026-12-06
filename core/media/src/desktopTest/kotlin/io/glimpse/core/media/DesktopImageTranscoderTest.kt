package io.glimpse.core.media

import io.glimpse.core.model.ImageFormat
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopImageTranscoderTest {
    @Test
    fun `skiko converts real WebP bytes to valid Q100 JPEG`() = runBlocking {
        val bitmap = Bitmap().apply {
            allocPixels(ImageInfo.makeN32(16, 12, ColorAlphaType.PREMUL))
        }
        val webpBytes = Image.makeFromBitmap(bitmap).use { img ->
            img.encodeToData(EncodedImageFormat.WEBP, 90)?.bytes
                ?: error("Skiko 生成测试 WebP 失败")
        }

        val transcoder = DesktopImageTranscoder()
        val jpegBytes = transcoder.transcodeToJpegQ100(webpBytes, ImageFormat.WEBP)

        assertTrue(MotionPhotoMuxer.isStandardJpeg(jpegBytes))
        val decoded = Image.makeFromEncoded(jpegBytes)
        decoded.use {
            assertEquals(16, it.width)
            assertEquals(12, it.height)
        }
    }
}
