package io.glimpse.extractor.x

import io.glimpse.core.network.GlimpseHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/**
 * X Web GraphQL 动态 QueryId 自动发现与缺失 Feature 自愈缓存。
 * 当 X 前端发版轮换 `TweetResultByRestId` / `TweetDetail` 哈希返回 HTTP 404，
 * 或新增必填 feature flag 返回 HTTP 400 时，自动从官方前端 JS Bundle 解析最新参数并重试。
 */
object XGraphQlDiscovery {
    private val SCRIPT_URL_REGEX = Regex(
        """https://abs\.twimg\.com/responsive-web/client-web(?:-legacy)?/[A-Za-z0-9_.-]+\.js(?:\?[^"'\s<>]*)?"""
    )

    private val API_CHUNK_HASH_REGEX = Regex(
        """(?:["'])?(api|endpoints|bundle\.TweetDetail|bundle\.TweetActivity)(?:["'])?\s*:\s*["']([a-f0-9]{6,16})["']"""
    )

    private val MISSING_FEATURES_REGEX = Regex(
        """The following features cannot be null:\s*([^"\\\r\n}]+)"""
    )

    private val FEATURE_NAME_REGEX = Regex("""^[A-Za-z0-9_]+$""")

    private val refreshMutex = Mutex()

    @Volatile
    var tweetResultByRestIdQueryId: String? = null
        private set

    @Volatile
    var tweetDetailQueryId: String? = null
        private set

    @Volatile
    var extraFeatures: Map<String, Boolean> = emptyMap()
        private set

    /**
     * 从 HTML 文本中提取 `abs.twimg.com` 客户端 JS 脚本地址，按 `main.*`、`api`/`endpoints`/`bundle.TweetDetail` 优先排序去重。
     */
    fun extractScriptUrlsFromHtml(html: String): List<String> {
        if (html.isBlank()) return emptyList()
        val urls = SCRIPT_URL_REGEX.findAll(html).map { it.value }.distinct().toList()
        return urls.sortedBy { scriptPriority(it) }
    }

    /**
     * 从 HTML 或 `main.js` 的 webpack chunk 映射中提取 `api` / `endpoints` / `bundle.TweetDetail` 懒加载脚本 URL。
     */
    fun extractApiChunkUrls(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return API_CHUNK_HASH_REGEX.findAll(text)
            .map { match ->
                val chunkName = match.groupValues[1]
                val hash = match.groupValues[2]
                "https://abs.twimg.com/responsive-web/client-web/$chunkName.${hash}a.js"
            }
            .distinct()
            .toList()
    }

    /**
     * 从 X Web JS Bundle 中提取指定 GraphQL Operation 的最新 `queryId` 哈希。
     * 同时兼容 `queryId` 在前或 `operationName` 在前两种打包输出顺序。
     */
    fun extractQueryIdFromJs(js: String, operationName: String): String? {
        if (js.isBlank() || operationName.isBlank()) return null
        val escapedOp = Regex.escape(operationName)
        val forwardRegex = Regex(
            """queryId\s*:\s*["']([A-Za-z0-9_-]{10,40})["'](?:(?!operationName\s*:|queryId\s*:)[\s\S]){0,500}?operationName\s*:\s*["']$escapedOp["']"""
        )
        forwardRegex.find(js)?.groupValues?.getOrNull(1)?.let { return it }

        val reverseRegex = Regex(
            """operationName\s*:\s*["']$escapedOp["'](?:(?!operationName\s*:|queryId\s*:)[\s\S]){0,500}?queryId\s*:\s*["']([A-Za-z0-9_-]{10,40})["']"""
        )
        return reverseRegex.find(js)?.groupValues?.getOrNull(1)
    }

    /**
     * 解析 HTTP 400 响应体中的 `The following features cannot be null: ...` 缺失 feature 列表。
     */
    fun extractMissingFeatures(errorBody: String): List<String> {
        if (errorBody.isBlank()) return emptyList()
        val results = linkedSetOf<String>()
        MISSING_FEATURES_REGEX.findAll(errorBody).forEach { match ->
            match.groupValues[1].split(',').forEach { raw ->
                val name = raw.trim()
                if (FEATURE_NAME_REGEX.matches(name)) {
                    results.add(name)
                }
            }
        }
        return results.toList()
    }

    /**
     * 记录 HTTP 400 提示的缺失 feature（默认置为 `false`），若有新增项则返回 `true`。
     */
    fun recordMissingFeatures(errorBody: String): Boolean {
        val missing = extractMissingFeatures(errorBody)
        if (missing.isEmpty()) return false
        val current = extraFeatures
        val updated = LinkedHashMap(current)
        var added = false
        for (name in missing) {
            if (!updated.containsKey(name) && !XGraphQlConfig.DEFAULT_FEATURES_MAP.containsKey(name)) {
                updated[name] = false
                added = true
            }
        }
        if (added) {
            extraFeatures = updated
            println("[Glimpse][XDiscovery] recorded missing features: ${missing.joinToString(",")}")
        }
        return added
    }

    /**
     * 从 X 官方网页入口抓取前端 JS Bundle 并刷新 `TweetResultByRestId` 与 `TweetDetail` 的最新 `queryId`。
     */
    suspend fun refreshQueryIds(httpClient: HttpClient, rawCookie: String? = null): Boolean {
        return refreshMutex.withLock {
            var foundRestId: String? = null
            var foundDetail: String? = null
            val visitedScripts = linkedSetOf<String>()
            val candidateQueue = ArrayDeque<String>()

            val entryPages = listOf(
                "https://x.com/i/flow/login" to false,
                "https://x.com/" to true
            )

            for ((pageUrl, attachCookie) in entryPages) {
                if (foundRestId != null && foundDetail != null) break
                val html = runCatching {
                    val resp = httpClient.get(pageUrl) {
                        header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
                        header(HttpHeaders.Accept, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        header(HttpHeaders.AcceptLanguage, "zh-CN,zh;q=0.9,en;q=0.8")
                        if (attachCookie && !rawCookie.isNullOrBlank()) {
                            header(HttpHeaders.Cookie, rawCookie)
                        }
                    }
                    if (resp.status.isSuccess()) resp.bodyAsText() else ""
                }.getOrDefault("")

                if (html.isBlank()) continue

                (extractScriptUrlsFromHtml(html) + extractApiChunkUrls(html))
                    .distinct()
                    .sortedBy { scriptPriority(it) }
                    .forEach { url ->
                        if (visitedScripts.add(url)) {
                            candidateQueue.addLast(url)
                        }
                    }

                var scannedCount = 0
                while (candidateQueue.isNotEmpty() && scannedCount < 14) {
                    if (foundRestId != null && foundDetail != null) break
                    val scriptUrl = candidateQueue.removeFirst()
                    scannedCount++
                    val js = runCatching {
                        val resp = httpClient.get(scriptUrl) {
                            header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
                            header(HttpHeaders.Accept, "*/*")
                            header(HttpHeaders.Referrer, "https://x.com/")
                        }
                        if (resp.status.isSuccess()) resp.bodyAsText() else ""
                    }.getOrDefault("")
                    if (js.isBlank()) continue

                    if (foundRestId == null) {
                        foundRestId = extractQueryIdFromJs(js, "TweetResultByRestId")
                    }
                    if (foundDetail == null) {
                        foundDetail = extractQueryIdFromJs(js, "TweetDetail")
                    }

                    if (foundRestId == null || foundDetail == null) {
                        extractApiChunkUrls(js).forEach { chunkUrl ->
                            if (visitedScripts.add(chunkUrl)) {
                                candidateQueue.addFirst(chunkUrl)
                            }
                        }
                    }
                }
            }

            if (foundRestId != null) {
                tweetResultByRestIdQueryId = foundRestId
            }
            if (foundDetail != null) {
                tweetDetailQueryId = foundDetail
            }

            val updatedAny = foundRestId != null || foundDetail != null
            println(
                "[Glimpse][XDiscovery] refreshQueryIds -> restId=${foundRestId ?: "unchanged"}, detail=${foundDetail ?: "unchanged"}"
            )
            updatedAny
        }
    }

    private fun scriptPriority(url: String): Int = when {
        url.contains("/main.") -> 0
        url.contains("/api.") -> 1
        url.contains("/endpoints.") -> 2
        url.contains("TweetDetail") -> 3
        url.contains("/vendor.") || url.contains("/i18n/") -> 9
        else -> 5
    }
}
