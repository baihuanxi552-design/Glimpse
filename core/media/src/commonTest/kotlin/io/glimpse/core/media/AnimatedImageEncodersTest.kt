package io.glimpse.core.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnimatedImageEncodersTest {
    @Test
    fun `PureKotlinGifEncoder encodes valid GIF89a with NETSCAPE2_0 loop and trailer`() {
        val w = 16
        val h = 16
        val frame1Pixels = IntArray(w * h) { 0xFFFF3344.toInt() }
        val frame2Pixels = IntArray(w * h) { idx ->
            if ((idx / w) % 2 == 0) 0xFF2288EE.toInt() else 0xFFEFEFEF.toInt()
        }

        val gifBytes = PureKotlinGifEncoder.encode(
            frames = listOf(
                RgbaFrame(width = w, height = h, argbPixels = frame1Pixels, delayMs = 80),
                RgbaFrame(width = w, height = h, argbPixels = frame2Pixels, delayMs = 100)
            ),
            loopCount = 0
        )

        assertTrue(gifBytes.size > 800, "GIF 应包含 768 字节全局色表与两帧 LZW 图像数据")
        assertEquals("GIF89a", String(gifBytes, 0, 6, Charsets.US_ASCII))
        val asciiView = String(gifBytes, Charsets.ISO_8859_1)
        assertTrue(asciiView.contains("NETSCAPE2.0"), "GIF 应包含无限循环 NETSCAPE2.0 扩展块")
        assertEquals(0x3B.toByte(), gifBytes.last(), "GIF 应以 0x3B Trailer 结尾")
    }

    @Test
    fun `PureKotlinAnimatedWebpMuxer produces valid RIFF WEBP VP8X ANIM ANMF container`() {
        // 构造两帧最小合法单帧 WebP (RIFF + WEBP + VP8L)
        val vp8lPayload = byteArrayOf(0x2F, 0x03, 0x00, 0x00, 0x00, 0x10) // 6 bytes
        val singleFrameWebp = buildMinimalSingleWebp(vp8lPayload)

        val animated = PureKotlinAnimatedWebpMuxer.mux(
            width = 4,
            height = 4,
            frames = listOf(
                WebpFrameChunk(webpBytes = singleFrameWebp, delayMs = 66),
                WebpFrameChunk(webpBytes = singleFrameWebp, delayMs = 100)
            ),
            loopCount = 0
        )

        assertEquals("RIFF", String(animated, 0, 4, Charsets.US_ASCII))
        assertEquals("WEBP", String(animated, 8, 4, Charsets.US_ASCII))
        assertEquals("VP8X", String(animated, 12, 4, Charsets.US_ASCII))

        val riffDeclaredSize = (animated[4].toInt() and 0xFF) or
            ((animated[5].toInt() and 0xFF) shl 8) or
            ((animated[6].toInt() and 0xFF) shl 16) or
            ((animated[7].toInt() and 0xFF) shl 24)
        assertEquals(animated.size - 8, riffDeclaredSize)

        val asciiView = String(animated, Charsets.US_ASCII)
        assertTrue(asciiView.contains("ANIM"))
        assertTrue(asciiView.contains("ANMF"))
    }

    private fun buildMinimalSingleWebp(vp8lData: ByteArray): ByteArray {
        val riffSize = 4 + 8 + vp8lData.size
        val out = ByteArray(8 + riffSize)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[4] = (riffSize and 0xFF).toByte()
        out[5] = ((riffSize ushr 8) and 0xFF).toByte()
        out[6] = ((riffSize ushr 16) and 0xFF).toByte()
        out[7] = ((riffSize ushr 24) and 0xFF).toByte()
        "WEBP".toByteArray(Charsets.US_ASCII).copyInto(out, 8)
        "VP8L".toByteArray(Charsets.US_ASCII).copyInto(out, 12)
        out[16] = (vp8lData.size and 0xFF).toByte()
        out[17] = ((vp8lData.size ushr 8) and 0xFF).toByte()
        out[18] = ((vp8lData.size ushr 16) and 0xFF).toByte()
        out[19] = ((vp8lData.size ushr 24) and 0xFF).toByte()
        vp8lData.copyInto(out, 20)
        return out
    }
}
