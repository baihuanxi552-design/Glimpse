package io.glimpse.core.media

import java.io.ByteArrayOutputStream

/**
 * 纯 Kotlin 跨平台动态图像编码与容器封装引擎（零 GPL / JNI 外部依赖）：
 * 1. `PureKotlinGifEncoder`：将 ARGB 帧序列编码为标准 GIF89a 动态表情包（256 色 6x6x6+灰度调色板 + 标准可变码长 LZW + NETSCAPE2.0 无限循环）；
 * 2. `PureKotlinAnimatedWebpMuxer`：将单帧 WebP 字节序列封装为标准 RIFF Extended 动画 WebP（VP8X + ANIM + ANMF）。
 */
data class RgbaFrame(
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
    val delayMs: Int
)

data class WebpFrameChunk(
    val webpBytes: ByteArray,
    val delayMs: Int
)

object PureKotlinGifEncoder {
    private val GLOBAL_PALETTE_BYTES: ByteArray by lazy { buildPaletteBytes() }
    private val COLOR_R = IntArray(256)
    private val COLOR_G = IntArray(256)
    private val COLOR_B = IntArray(256)

    private fun buildPaletteBytes(): ByteArray {
        val bytes = ByteArray(256 * 3)
        var idx = 0
        // 0..215: 6x6x6 均匀 RGB 立方体
        for (rIdx in 0..5) {
            val r = rIdx * 51
            for (gIdx in 0..5) {
                val g = gIdx * 51
                for (bIdx in 0..5) {
                    val b = bIdx * 51
                    COLOR_R[idx] = r
                    COLOR_G[idx] = g
                    COLOR_B[idx] = b
                    bytes[idx * 3] = r.toByte()
                    bytes[idx * 3 + 1] = g.toByte()
                    bytes[idx * 3 + 2] = b.toByte()
                    idx++
                }
            }
        }
        // 216..255: 40 级平滑灰度梯阶，提升黑白/阴影过渡细腻度
        for (i in 0 until 40) {
            val gray = (i * 255) / 39
            COLOR_R[idx] = gray
            COLOR_G[idx] = gray
            COLOR_B[idx] = gray
            bytes[idx * 3] = gray.toByte()
            bytes[idx * 3 + 1] = gray.toByte()
            bytes[idx * 3 + 2] = gray.toByte()
            idx++
        }
        return bytes
    }

    fun encode(frames: List<RgbaFrame>, loopCount: Int = 0): ByteArray {
        require(frames.isNotEmpty()) { "GIF 编码至少需要 1 帧图像" }
        val width = frames.first().width
        val height = frames.first().height
        require(width in 1..65535 && height in 1..65535) { "GIF 尺寸非法：${width}x$height" }

        val palette = GLOBAL_PALETTE_BYTES
        val out = ByteArrayOutputStream(width * height * frames.size / 2 + 2048)

        // 1. GIF89a Header
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))

        // 2. Logical Screen Descriptor (7 bytes)
        writeLe16(out, width)
        writeLe16(out, height)
        // Packed: Global Color Table=1, ColorRes=7 (8-bit), Sort=0, Size=7 (2^(7+1) = 256 colors) -> 0xF7
        out.write(0xF7)
        out.write(0x00) // Background color index
        out.write(0x00) // Pixel aspect ratio

        // 3. Global Color Table (256 * 3 = 768 bytes)
        out.write(palette)

        // 4. NETSCAPE2.0 Application Extension (Loop forever when loopCount == 0)
        out.write(0x21)
        out.write(0xFF)
        out.write(11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(3)
        out.write(1)
        writeLe16(out, loopCount)
        out.write(0)

        // 5. Frames
        val pixelCount = width * height
        val indices = ByteArray(pixelCount)
        for (frame in frames) {
            require(frame.width == width && frame.height == height) { "GIF 所有帧尺寸必须一致" }
            require(frame.argbPixels.size >= pixelCount) { "帧像素数量不足" }

            // Graphic Control Extension
            val delayCs = (frame.delayMs / 10).coerceIn(2, 65535)
            out.write(0x21)
            out.write(0xF9)
            out.write(4)
            out.write(0x04) // Disposal method 1 (do not dispose)
            writeLe16(out, delayCs)
            out.write(0x00) // Transparent color index (unused)
            out.write(0x00)

            // Image Descriptor
            out.write(0x2C)
            writeLe16(out, 0)
            writeLe16(out, 0)
            writeLe16(out, width)
            writeLe16(out, height)
            out.write(0x00) // Use Global Color Table, non-interlaced

            // Quantize ARGB pixels -> Palette indices (nearest cube / grayscale)
            quantizeFrame(frame.argbPixels, indices, pixelCount)

            // LZW Compressed Image Data (minCodeSize = 8)
            out.write(8)
            writeLzwBlocks(out, indices, 8)
            out.write(0x00) // Block terminator
        }

        // 6. Trailer
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun quantizeFrame(argb: IntArray, outIndices: ByteArray, count: Int) {
        for (i in 0 until count) {
            val c = argb[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF

            val rCube = (r * 5 + 127) / 255
            val gCube = (g * 5 + 127) / 255
            val bCube = (b * 5 + 127) / 255
            val cubeIdx = rCube * 36 + gCube * 6 + bCube

            val drC = r - COLOR_R[cubeIdx]
            val dgC = g - COLOR_G[cubeIdx]
            val dbC = b - COLOR_B[cubeIdx]
            val distCube = drC * drC + dgC * dgC + dbC * dbC

            // 若颜色接近灰阶，同步比较 40 级灰度调色板并择优
            val maxDiff = maxOf(kotlin.math.abs(r - g), kotlin.math.abs(g - b), kotlin.math.abs(r - b))
            if (maxDiff <= 28) {
                val lum = (r * 77 + g * 150 + b * 29) ushr 8
                val graySlot = (lum * 39 + 127) / 255
                val grayIdx = 216 + graySlot
                val drG = r - COLOR_R[grayIdx]
                val dgG = g - COLOR_G[grayIdx]
                val dbG = b - COLOR_B[grayIdx]
                val distGray = drG * drG + dgG * dgG + dbG * dbG
                outIndices[i] = (if (distGray < distCube) grayIdx else cubeIdx).toByte()
            } else {
                outIndices[i] = cubeIdx.toByte()
            }
        }
    }

    private fun writeLzwBlocks(out: ByteArrayOutputStream, indices: ByteArray, minCodeSize: Int) {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1

        // 哈希开放寻址表（容量 8192，负载 < 50%，O(1) 查找字典前缀+后缀）
        val tableKeys = IntArray(8192)
        val tableCodes = IntArray(8192)

        var codeSize = minCodeSize + 1
        var nextCode = eoiCode + 1
        var maxCodeLimit = 1 shl codeSize

        fun resetDict() {
            tableKeys.fill(-1)
            codeSize = minCodeSize + 1
            nextCode = eoiCode + 1
            maxCodeLimit = 1 shl codeSize
        }

        val blockBuf = ByteArray(255)
        var blockLen = 0
        var bitAcc = 0
        var bitCount = 0

        fun flushBlock() {
            if (blockLen > 0) {
                out.write(blockLen)
                out.write(blockBuf, 0, blockLen)
                blockLen = 0
            }
        }

        fun emitCode(code: Int) {
            bitAcc = bitAcc or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                blockBuf[blockLen++] = (bitAcc and 0xFF).toByte()
                if (blockLen == 255) flushBlock()
                bitAcc = bitAcc ushr 8
                bitCount -= 8
            }
        }

        resetDict()
        emitCode(clearCode)

        var prefix = indices[0].toInt() and 0xFF
        for (i in 1 until indices.size) {
            val k = indices[i].toInt() and 0xFF
            val key = (prefix shl 8) or k
            var slot = ((key * 0x9E3779B1.toInt()) ushr 19) and 0x1FFF
            var foundCode = -1
            while (tableKeys[slot] != -1) {
                if (tableKeys[slot] == key) {
                    foundCode = tableCodes[slot]
                    break
                }
                slot = (slot + 1) and 0x1FFF
            }

            if (foundCode != -1) {
                prefix = foundCode
            } else {
                emitCode(prefix)
                if (nextCode < 4096) {
                    tableKeys[slot] = key
                    tableCodes[slot] = nextCode++
                    if (nextCode > maxCodeLimit && codeSize < 12) {
                        codeSize++
                        maxCodeLimit = 1 shl codeSize
                    }
                } else {
                    emitCode(clearCode)
                    resetDict()
                }
                prefix = k
            }
        }

        emitCode(prefix)
        emitCode(eoiCode)
        if (bitCount > 0) {
            blockBuf[blockLen++] = (bitAcc and 0xFF).toByte()
        }
        flushBlock()
    }

    private fun writeLe16(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }
}

object PureKotlinAnimatedWebpMuxer {
    fun mux(
        width: Int,
        height: Int,
        frames: List<WebpFrameChunk>,
        loopCount: Int = 0
    ): ByteArray {
        require(frames.isNotEmpty()) { "动态 WebP 封装至少需要 1 帧" }
        require(width in 1..16777215 && height in 1..16777215) { "WebP 尺寸非法：${width}x$height" }

        val payload = ByteArrayOutputStream(frames.sumOf { it.webpBytes.size } + 1024)

        // 1. VP8X Chunk (10 bytes payload)
        payload.write("VP8X".toByteArray(Charsets.US_ASCII))
        writeLe32(payload, 10)
        payload.write(0x02) // Flags: Animation bit (bit 1)
        payload.write(0x00)
        payload.write(0x00)
        payload.write(0x00)
        writeLe24(payload, width - 1)
        writeLe24(payload, height - 1)

        // 2. ANIM Chunk (6 bytes payload)
        payload.write("ANIM".toByteArray(Charsets.US_ASCII))
        writeLe32(payload, 6)
        writeLe32(payload, 0) // Background color (BGRA = transparent/black)
        writeLe16(payload, loopCount)

        // 3. ANMF Chunks
        for (frame in frames) {
            val bitstreamChunk = extractVp8OrVp8lChunk(frame.webpBytes)
                ?: error("单帧 WebP 中未找到 VP8/VP8L 图像块")
            val anmfHeaderAndDataSize = 16 + bitstreamChunk.size
            payload.write("ANMF".toByteArray(Charsets.US_ASCII))
            writeLe32(payload, anmfHeaderAndDataSize)
            writeLe24(payload, 0) // Frame X / 2
            writeLe24(payload, 0) // Frame Y / 2
            writeLe24(payload, width - 1)
            writeLe24(payload, height - 1)
            writeLe24(payload, frame.delayMs.coerceIn(1, 0xFFFFFF))
            payload.write(0x02) // Blending=0, Disposal=1 (dispose to background)
            payload.write(bitstreamChunk)
            if ((anmfHeaderAndDataSize and 1) != 0) {
                payload.write(0)
            }
        }

        val bodyBytes = payload.toByteArray()
        val riffOut = ByteArrayOutputStream(12 + bodyBytes.size)
        riffOut.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLe32(riffOut, 4 + bodyBytes.size)
        riffOut.write("WEBP".toByteArray(Charsets.US_ASCII))
        riffOut.write(bodyBytes)
        return riffOut.toByteArray()
    }

    /**
     * 从单帧 WebP 容器中提取完整的 `VP8 ` 或 `VP8L` chunk（含 4 字节 FourCC + 4 字节长度 + 载荷 + 对齐补零）。
     */
    private fun extractVp8OrVp8lChunk(webpBytes: ByteArray): ByteArray? {
        if (webpBytes.size < 20) return null
        if (webpBytes[0] != 'R'.code.toByte() ||
            webpBytes[1] != 'I'.code.toByte() ||
            webpBytes[2] != 'F'.code.toByte() ||
            webpBytes[3] != 'F'.code.toByte()
        ) return null
        if (webpBytes[8] != 'W'.code.toByte() ||
            webpBytes[9] != 'E'.code.toByte() ||
            webpBytes[10] != 'B'.code.toByte() ||
            webpBytes[11] != 'P'.code.toByte()
        ) return null

        var offset = 12
        while (offset + 8 <= webpBytes.size) {
            val tag = String(webpBytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = readLe32(webpBytes, offset + 4)
            val paddedSize = chunkSize + (chunkSize and 1)
            val totalChunkLen = 8 + paddedSize
            if (offset + totalChunkLen > webpBytes.size) break
            if (tag == "VP8 " || tag == "VP8L") {
                return webpBytes.copyOfRange(offset, offset + totalChunkLen)
            }
            offset += totalChunkLen
        }
        return null
    }

    private fun readLe32(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)

    private fun writeLe16(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeLe24(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
    }

    private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
