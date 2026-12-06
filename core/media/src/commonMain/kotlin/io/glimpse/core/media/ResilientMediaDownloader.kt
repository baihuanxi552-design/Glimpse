package io.glimpse.core.media

import io.glimpse.core.network.GlimpseHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * 防盗链 + 主备 CDN 自动切换 + Range 探测并发分片自适应下载器。
 */
class ResilientMediaDownloader(
    private val httpClientProvider: () -> HttpClient,
    private val chunkThresholdBytes: Long = DEFAULT_CHUNK_THRESHOLD_BYTES,
    private val defaultChunkCount: Int = 4
) {
    constructor(
        httpClient: HttpClient,
        chunkThresholdBytes: Long = DEFAULT_CHUNK_THRESHOLD_BYTES,
        defaultChunkCount: Int = 4
    ) : this(
        httpClientProvider = { httpClient },
        chunkThresholdBytes = chunkThresholdBytes,
        defaultChunkCount = defaultChunkCount
    )

    private val httpClient: HttpClient get() = httpClientProvider()
    /**
     * 拉取小体积资源（如静态原图、实况配套短片）到内存字节数组。
     * 自动携带 UA/Referer 并依次尝试主备 CDN URL。
     */
    suspend fun downloadToBytes(
        urls: List<String>,
        headers: Map<String, String> = emptyMap(),
        onProgress: ((downloaded: Long, total: Long) -> Unit)? = null
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        val uniqueUrls = urls.filter { it.isNotBlank() }.distinct()
        if (uniqueUrls.isEmpty()) return@withContext Result.failure(IllegalArgumentException("下载地址列表为空"))

        var lastError: Throwable? = null
        for (url in uniqueUrls) {
            coroutineContext.ensureActive()
            val attempt = runCatching {
                val resp: HttpResponse = httpClient.get(url) {
                    applyMediaHeaders(headers)
                }
                if (!resp.status.isSuccess()) {
                    error("HTTP ${resp.status.value} 请求失败：$url")
                }
                val bytes: ByteArray = resp.body()
                onProgress?.invoke(bytes.size.toLong(), bytes.size.toLong())
                bytes
            }
            if (attempt.isSuccess) return@withContext attempt
            lastError = attempt.exceptionOrNull()
        }
        Result.failure(lastError ?: IllegalStateException("所有备用 CDN 下载均失败"))
    }

    /**
     * 将大文件（视频 / 音轨）下载到目标路径（使用 `.part` 临时文件并在完成后原子重命名）。
     * 自动探测服务端是否支持 206 Partial Content：
     * - 支持且超过阈值时启用多线程 Range 分片并发写盘；
     * - 不支持（如仅返回 200 OK）则无缝回退单流顺序写盘。
     */
    suspend fun downloadToFile(
        urls: List<String>,
        targetFile: File,
        headers: Map<String, String> = emptyMap(),
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val uniqueUrls = urls.filter { it.isNotBlank() }.distinct()
        if (uniqueUrls.isEmpty()) return@withContext Result.failure(IllegalArgumentException("下载地址列表为空"))

        targetFile.parentFile?.mkdirs()
        val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
        var lastError: Throwable? = null

        for (url in uniqueUrls) {
            coroutineContext.ensureActive()
            val attempt = runCatching {
                if (partFile.exists()) partFile.delete()
                val probe = probeRangeSupport(url, headers)
                if (probe.supportsRange && probe.totalLength >= chunkThresholdBytes) {
                    downloadWithRangeChunks(
                        url = url,
                        partFile = partFile,
                        totalLength = probe.totalLength,
                        headers = headers,
                        onProgress = onProgress
                    )
                } else {
                    downloadSingleStream(
                        url = url,
                        partFile = partFile,
                        knownLength = probe.totalLength,
                        headers = headers,
                        onProgress = onProgress
                    )
                }
                if (targetFile.exists()) targetFile.delete()
                check(partFile.renameTo(targetFile)) {
                    "临时文件重命名失败：${partFile.absolutePath} -> ${targetFile.absolutePath}"
                }
                targetFile
            }
            if (attempt.isSuccess) return@withContext attempt
            partFile.delete()
            lastError = attempt.exceptionOrNull()
        }
        Result.failure(lastError ?: IllegalStateException("所有备用 CDN 下载均失败"))
    }

    private data class RangeProbeResult(
        val supportsRange: Boolean,
        val totalLength: Long
    )

    private suspend fun probeRangeSupport(
        url: String,
        headers: Map<String, String>
    ): RangeProbeResult {
        return runCatching {
            val resp = httpClient.get(url) {
                applyMediaHeaders(headers)
                header(HttpHeaders.Range, "bytes=0-0")
            }
            when (resp.status) {
                HttpStatusCode.PartialContent -> {
                    val contentRange = resp.headers[HttpHeaders.ContentRange]
                    val total = parseTotalFromContentRange(contentRange) ?: -1L
                    RangeProbeResult(supportsRange = total > 0L, totalLength = total)
                }
                HttpStatusCode.OK -> {
                    val len = resp.contentLength() ?: -1L
                    RangeProbeResult(supportsRange = false, totalLength = len)
                }
                else -> error("探测 HTTP ${resp.status.value} 失败")
            }
        }.getOrElse { t ->
            if (t is IllegalStateException && t.message?.startsWith("探测 HTTP") == true) throw t
            RangeProbeResult(supportsRange = false, totalLength = -1L)
        }
    }

    private suspend fun downloadWithRangeChunks(
        url: String,
        partFile: File,
        totalLength: Long,
        headers: Map<String, String>,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ) {
        RandomAccessFile(partFile, "rw").use { raf ->
            raf.setLength(totalLength)
        }

        val chunkCount = defaultChunkCount.coerceIn(2, 8).coerceAtMost(totalLength.toInt())
        val chunkSize = totalLength / chunkCount
        val totalRead = AtomicLong(0L)

        coroutineScope {
            val jobs = (0 until chunkCount).map { idx ->
                val start = idx * chunkSize
                val end = if (idx == chunkCount - 1) totalLength - 1L else (start + chunkSize - 1L)
                async(Dispatchers.IO) {
                    httpClient.prepareGet(url) {
                        applyMediaHeaders(headers)
                        header(HttpHeaders.Range, "bytes=$start-$end")
                    }.execute { resp ->
                        if (resp.status != HttpStatusCode.PartialContent && !resp.status.isSuccess()) {
                            error("分片 [$start-$end] HTTP ${resp.status.value} 失败")
                        }
                        val channel: ByteReadChannel = resp.bodyAsChannel()
                        val buffer = ByteArray(16 * 1024)
                        var writePos = start
                        RandomAccessFile(partFile, "rw").use { raf ->
                            raf.seek(writePos)
                            while (!channel.isClosedForRead) {
                                coroutineContext.ensureActive()
                                val read = channel.readAvailable(buffer, 0, buffer.size)
                                if (read <= 0) break
                                raf.write(buffer, 0, read)
                                writePos += read
                                val current = totalRead.addAndGet(read.toLong())
                                onProgress(current, totalLength)
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }
    }

    private suspend fun downloadSingleStream(
        url: String,
        partFile: File,
        knownLength: Long,
        headers: Map<String, String>,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ) {
        httpClient.prepareGet(url) {
            applyMediaHeaders(headers)
        }.execute { resp ->
            if (!resp.status.isSuccess()) {
                error("单流下载 HTTP ${resp.status.value} 失败：$url")
            }
            val total = resp.contentLength() ?: knownLength
            val channel: ByteReadChannel = resp.bodyAsChannel()
            val buffer = ByteArray(16 * 1024)
            var downloaded = 0L
            FileOutputStream(partFile).use { fos ->
                while (!channel.isClosedForRead) {
                    coroutineContext.ensureActive()
                    val read = channel.readAvailable(buffer, 0, buffer.size)
                    if (read <= 0) break
                    fos.write(buffer, 0, read)
                    downloaded += read
                    onProgress(downloaded, total)
                }
            }
        }
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyMediaHeaders(headers: Map<String, String>) {
        val hasUa = headers.keys.any { it.equals(HttpHeaders.UserAgent, ignoreCase = true) }
        if (!hasUa) {
            header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
        }
        // 严格按调用方或资产自带请求头注入，绝不向 X 等其它平台发送抖音 Referer
        headers.forEach { (k, v) ->
            header(k, v)
        }
    }

    private fun parseTotalFromContentRange(headerValue: String?): Long? {
        if (headerValue.isNullOrBlank()) return null
        val slashIdx = headerValue.lastIndexOf('/')
        if (slashIdx < 0) return null
        val totalPart = headerValue.substring(slashIdx + 1).trim()
        if (totalPart == "*") return null
        return totalPart.toLongOrNull()
    }

    companion object {
        const val DEFAULT_DOUYIN_REFERER = "https://www.douyin.com/"
        const val DEFAULT_CHUNK_THRESHOLD_BYTES = 2L * 1024L * 1024L
    }
}
