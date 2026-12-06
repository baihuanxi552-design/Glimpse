package io.glimpse.core.media

import com.sun.net.httpserver.HttpServer
import io.glimpse.core.database.DownloadTaskStatus
import io.glimpse.core.database.GlimpseSqliteDatabase
import io.glimpse.core.database.InMemorySettingsRepository
import io.glimpse.core.database.SqliteDownloadHistoryRepository
import io.glimpse.core.database.SqliteDownloadTaskRepository
import io.glimpse.core.model.AuthorInfo
import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.model.ExtractionMetadata
import io.glimpse.core.model.ImageAsset
import io.glimpse.core.model.ImageFormat
import io.glimpse.core.model.LivePhotoExportMode
import io.glimpse.core.model.MediaItem
import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.Platform
import io.glimpse.core.model.StoredMediaLocation
import io.glimpse.core.model.VideoCodec
import io.glimpse.core.model.VideoStream
import io.glimpse.core.network.GlimpseHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DownloadPipelineTest {
    @Test
    fun `downloader enforces anti-hotlink headers switches backup CDN and handles 206 vs 200 fallback`() = runBlocking {
        val samplePayload = ByteArray(128 * 1024) { i -> ((i * 17) and 0xFF).toByte() }
        val rangeCalls = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // 1. 主 CDN 模拟 503
        server.createContext("/cdn_fail") { ex ->
            ex.sendResponseHeaders(503, -1)
            ex.close()
        }
        // 2. 支持 206 Range 分片且严格校验 Referer 与 UA
        server.createContext("/range_ok") { ex ->
            val ua = ex.requestHeaders.getFirst("User-Agent").orEmpty()
            val ref = ex.requestHeaders.getFirst("Referer").orEmpty()
            if (!ua.contains("Chrome") || ref != "https://www.douyin.com/") {
                ex.sendResponseHeaders(403, -1)
                ex.close()
                return@createContext
            }
            val rangeHeader = ex.requestHeaders.getFirst("Range")
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                rangeCalls.incrementAndGet()
                val spec = rangeHeader.removePrefix("bytes=").split("-")
                val start = spec[0].toInt()
                val end = if (spec.size > 1 && spec[1].isNotBlank()) spec[1].toInt() else samplePayload.lastIndex
                val slice = samplePayload.copyOfRange(start, end + 1)
                ex.responseHeaders.add("Content-Range", "bytes $start-$end/${samplePayload.size}")
                ex.sendResponseHeaders(206, slice.size.toLong())
                ex.responseBody.use { it.write(slice) }
            } else {
                ex.sendResponseHeaders(200, samplePayload.size.toLong())
                ex.responseBody.use { it.write(samplePayload) }
            }
        }
        // 3. 不支持 Range（忽略 Range 头强制返回 200）
        server.createContext("/no_range") { ex ->
            ex.sendResponseHeaders(200, samplePayload.size.toLong())
            ex.responseBody.use { it.write(samplePayload) }
        }
        server.start()

        val tempDir = Files.createTempDirectory("glimpse_dl_test_").toFile()
        val client = GlimpseHttpClient.create()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            // 阈值设为 32KB 以触发并发分片
            val downloader = ResilientMediaDownloader(client, chunkThresholdBytes = 32 * 1024L, defaultChunkCount = 4)

            val outRangeFile = File(tempDir, "range_video.mp4")
            downloader.downloadToFile(
                urls = listOf("$base/cdn_fail", "$base/range_ok"),
                targetFile = outRangeFile,
                headers = mapOf("Referer" to "https://www.douyin.com/")
            ) { _, _ -> }.getOrThrow()

            assertTrue(rangeCalls.get() >= 5, "预期至少触发 1 次探测 + 4 次并发分片请求")
            assertContentEquals(samplePayload, outRangeFile.readBytes())

            val outFallbackFile = File(tempDir, "single_stream.mp4")
            downloader.downloadToFile(
                urls = listOf("$base/no_range"),
                targetFile = outFallbackFile
            ) { _, _ -> }.getOrThrow()
            assertContentEquals(samplePayload, outFallbackFile.readBytes())
        } finally {
            client.close()
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `end to end live photo pipeline converts WebP muxes MP4 writes storage and records SQLite dedup`() = runBlocking {
        // 生成真实 WebP 原图字节与合法 ftyp MP4 字节
        val bitmap = Bitmap().apply {
            allocPixels(ImageInfo.makeN32(20, 20, ColorAlphaType.PREMUL))
        }
        val webpBytes = Image.makeFromBitmap(bitmap).use {
            it.encodeToData(EncodedImageFormat.WEBP, 90)?.bytes ?: error("Skiko 生成 WebP 失败")
        }
        val mp4Bytes = ByteArray(16 + 512).apply {
            this[3] = 0x10
            this[4] = 'f'.code.toByte(); this[5] = 't'.code.toByte()
            this[6] = 'y'.code.toByte(); this[7] = 'p'.code.toByte()
            this[8] = 'i'.code.toByte(); this[9] = 's'.code.toByte()
            this[10] = 'o'.code.toByte(); this[11] = 'm'.code.toByte()
            for (i in 16 until size) this[i] = ((i * 13) and 0xFF).toByte()
        }

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/live.webp") { ex ->
            if (ex.requestHeaders.getFirst("Referer") != "https://www.douyin.com/") {
                ex.sendResponseHeaders(403, -1); ex.close(); return@createContext
            }
            ex.sendResponseHeaders(200, webpBytes.size.toLong())
            ex.responseBody.use { it.write(webpBytes) }
        }
        server.createContext("/live.mp4") { ex ->
            if (ex.requestHeaders.getFirst("Referer") != "https://www.douyin.com/") {
                ex.sendResponseHeaders(403, -1); ex.close(); return@createContext
            }
            ex.sendResponseHeaders(200, mp4Bytes.size.toLong())
            ex.responseBody.use { it.write(mp4Bytes) }
        }
        server.start()

        val tempDir = Files.createTempDirectory("glimpse_e2e_live_").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val client = GlimpseHttpClient.create()
        val db = GlimpseSqliteDatabase(File(tempDir, "glimpse.db").absolutePath)

        try {
            val taskRepo = SqliteDownloadTaskRepository(db)
            val historyRepo = SqliteDownloadHistoryRepository(db)
            val settingsRepo = InMemorySettingsRepository()
            val outDir = File(tempDir, "output")

            val manager = DownloadManager(
                appScope = scope,
                downloader = ResilientMediaDownloader(client),
                imageTranscoder = DesktopImageTranscoder(),
                streamMuxer = DesktopMediaStreamMuxer(),
                mediaStorage = DesktopMediaStorage(outDir),
                taskRepository = taskRepo,
                historyRepository = historyRepo,
                settingsRepository = settingsRepo,
                workTempDir = File(tempDir, "tmp")
            )
            manager.initialize()

            val base = "http://127.0.0.1:${server.address.port}"
            val post = MediaPost(
                id = "7488888888888888888",
                platform = Platform.DOUYIN,
                sourceUrl = "https://www.douyin.com/note/7488888888888888888",
                title = "实况端到端测试",
                author = AuthorInfo("u1", "作者小明"),
                items = emptyList(),
                metadata = ExtractionMetadata(
                    isDegraded = false,
                    credentialLevel = CredentialLevel.LOGGED_IN,
                    extractedAtEpochMs = 1000L
                )
            )
            val liveItem = MediaItem.LivePhotoItem(
                index = 0,
                itemId = "7488888888888888888_live_0",
                image = ImageAsset(
                    width = 20,
                    height = 20,
                    preferredUrl = "$base/live.webp",
                    detectedFormat = ImageFormat.WEBP,
                    headers = mapOf("Referer" to "https://www.douyin.com/")
                ),
                motionVideoStreams = listOf(
                    VideoStream(
                        streamId = "live_high",
                        label = "1080P",
                        width = 1080,
                        height = 1440,
                        videoUrls = listOf("$base/live.mp4"),
                        headers = mapOf("Referer" to "https://www.douyin.com/")
                    )
                )
            )

            val taskId = manager.enqueueLivePhoto(post, liveItem)

            // 等待异步流水线完成（最多 10 秒）
            var finalTask = taskRepo.findById(taskId)
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline &&
                finalTask?.status != DownloadTaskStatus.COMPLETED &&
                finalTask?.status != DownloadTaskStatus.FAILED
            ) {
                delay(50)
                finalTask = taskRepo.findById(taskId)
            }

            assertNotNull(finalTask)
            assertEquals(DownloadTaskStatus.COMPLETED, finalTask.status, "失败原因：${finalTask.errorMessage}")
            val savedLoc = finalTask.location as? StoredMediaLocation.FilePath
            assertNotNull(savedLoc)
            val savedFile = File(savedLoc.path)
            assertTrue(savedFile.exists() && savedFile.name.startsWith("MVIMG_"))

            // 核心端到端断言：从落盘的 MVIMG_*.jpg 按 XMP 偏移无损还原出的 MP4 与服务端下发完全一致
            val finalBytes = savedFile.readBytes()
            val restoredMp4 = MotionPhotoMuxer.extractEmbeddedMp4(finalBytes)
            assertContentEquals(mp4Bytes, restoredMp4)

            // 校验 SQLite 去重表已写入该记录
            val dedupKey = manager.buildDedupKey(
                platform = Platform.DOUYIN,
                postId = post.id,
                itemId = liveItem.itemId,
                exportMode = LivePhotoExportMode.MOTION_PHOTO_JPG,
                qualitySignature = "live_high"
            )
            val historyEntry = historyRepo.findByDedupKey(dedupKey)
            assertNotNull(historyEntry)
            assertEquals(savedLoc, historyEntry.location)
            assertTrue(historyRepo.entries.first().isNotEmpty())
        } finally {
            scope.cancel()
            db.close()
            client.close()
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `downloader never injects douyin referer when headers omit Referer for X or third party hosts`() = runBlocking {
        val samplePayload = ByteArray(1024) { (it and 0xFF).toByte() }
        var capturedReferer: String? = "UNSET"

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/x_media") { ex ->
            capturedReferer = ex.requestHeaders.getFirst("Referer")
            if (capturedReferer != null && capturedReferer!!.contains("douyin.com")) {
                ex.sendResponseHeaders(403, -1)
                ex.close()
                return@createContext
            }
            ex.sendResponseHeaders(200, samplePayload.size.toLong())
            ex.responseBody.use { it.write(samplePayload) }
        }
        server.start()

        val client = GlimpseHttpClient.create()
        try {
            val downloader = ResilientMediaDownloader(client)
            val bytes = downloader.downloadToBytes(
                urls = listOf("http://127.0.0.1:${server.address.port}/x_media"),
                headers = emptyMap()
            ).getOrThrow()
            assertContentEquals(samplePayload, bytes)
            assertEquals(null, capturedReferer)
        } finally {
            client.close()
            server.stop(0)
        }
    }
}
