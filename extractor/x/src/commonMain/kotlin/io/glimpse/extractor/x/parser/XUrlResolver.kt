package io.glimpse.extractor.x.parser

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders

/**
 * X（Twitter）分享链接与推文 ID 提取器。
 *
 * 支持形态：
 * - `https://x.com/{user}/status/{id}`、`twitter.com/...`、`mobile.twitter.com/...`、`mobile.x.com/...`
 * - `https://x.com/i/status/{id}`、`https://x.com/i/web/status/{id}`、`https://twitter.com/i/web/status/{id}`
 * - 带 `/photo/1`、`/video/1` 后缀及 `?s=20&t=...` 参数
 * - 常见 X 嵌入镜像域名：`fxtwitter.com`、`vxtwitter.com`、`fixupx.com`、`fixvx.com`
 * - `https://t.co/{code}` 短链代理重定向追踪
 */
object XUrlResolver {
    private val STATUS_URL_REGEX = Regex(
        """https?://(?:(?:www|mobile)\.)?(?:x\.com|twitter\.com|fxtwitter\.com|vxtwitter\.com|fixupx\.com|fixvx\.com)/(?:i/(?:web/)?status|[^/?#\s]+/status)/(\d{1,25})""",
        RegexOption.IGNORE_CASE
    )

    private val T_CO_URL_REGEX = Regex(
        """https?://t\.co/[A-Za-z0-9]+""",
        RegexOption.IGNORE_CASE
    )

    private val SUPPORTED_HOST_REGEX = Regex(
        """https?://(?:(?:www|mobile)\.)?(?:x\.com|twitter\.com|fxtwitter\.com|vxtwitter\.com|fixupx\.com|fixvx\.com|t\.co)(?:/|$|\?)""",
        RegexOption.IGNORE_CASE
    )

    fun canHandle(rawInput: String): Boolean {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return false
        return STATUS_URL_REGEX.containsMatchIn(trimmed) ||
            T_CO_URL_REGEX.containsMatchIn(trimmed) ||
            SUPPORTED_HOST_REGEX.containsMatchIn(trimmed)
    }

    fun extractTweetId(rawInput: String): String? {
        return STATUS_URL_REGEX.find(rawInput)?.groupValues?.getOrNull(1)
    }

    fun extractShortUrl(rawInput: String): String? {
        return T_CO_URL_REGEX.find(rawInput)?.value
    }

    fun extractCanonicalSourceUrl(rawInput: String, tweetId: String): String {
        val matched = STATUS_URL_REGEX.find(rawInput)?.value
        return matched ?: "https://x.com/i/status/$tweetId"
    }

    /**
     * 先从文本直接提取推文 ID；若仅包含 `t.co` 短链，则通过传入的 `HttpClient`（走全局代理）
     * 追踪重定向后的真实 X/Twitter 地址并提取 `tweetId`。
     */
    suspend fun resolveTweetId(rawInput: String, httpClient: HttpClient): String? {
        extractTweetId(rawInput)?.let { return it }
        val shortUrl = extractShortUrl(rawInput) ?: return null

        // 优先 HEAD 追踪重定向后的最终地址
        val resolvedFromHead = runCatching {
            val resp = httpClient.head(shortUrl) {
                header(HttpHeaders.UserAgent, DEFAULT_BROWSER_UA)
            }
            val location = resp.headers[HttpHeaders.Location]
            val finalUrl = resp.call.request.url.toString()
            extractTweetId(location.orEmpty()) ?: extractTweetId(finalUrl)
        }.getOrNull()
        if (resolvedFromHead != null) return resolvedFromHead

        // 部分代理或网络节点拦截 HEAD 时回退 GET
        return runCatching {
            val resp = httpClient.get(shortUrl) {
                header(HttpHeaders.UserAgent, DEFAULT_BROWSER_UA)
            }
            val location = resp.headers[HttpHeaders.Location]
            val finalUrl = resp.call.request.url.toString()
            extractTweetId(location.orEmpty()) ?: extractTweetId(finalUrl)
        }.getOrNull()
    }

    private const val DEFAULT_BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
}
