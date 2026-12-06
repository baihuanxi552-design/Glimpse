package io.glimpse.extractor.x

import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.Platform
import io.glimpse.core.network.GlimpseHttpClient
import io.glimpse.extractor.api.CookieHealth
import io.glimpse.extractor.api.ExtractContext
import io.glimpse.extractor.api.PlatformExtractor
import io.glimpse.extractor.x.parser.XMediaParser
import io.glimpse.extractor.x.parser.XRestrictedContentException
import io.glimpse.extractor.x.parser.XSyndicationToken
import io.glimpse.extractor.x.parser.XUrlResolver
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.concurrent.Volatile

/**
 * X（Twitter）全媒体无损提取器（纯 Kotlin 自主实现）：
 * - 已配置 Cookie（含 `auth_token` + `ct0`）：优先走 X Web GraphQL（`TweetResultByRestId` / `TweetDetail`）解锁 NSFW 与完整高码率流，异常时平滑降级 Syndication；
 * - 未配置 Cookie（免登录）：优先走 Syndication API，受限或缺失时通过 Guest Token + GraphQL 进一步判定，并给出清晰的 Cookie 配置引导。
 */
class XExtractor(
    private val httpClientProvider: () -> HttpClient
) : PlatformExtractor {
    override val platform: Platform = Platform.X
    override val displayName: String = "X (Twitter)"

    private val httpClient: HttpClient get() = httpClientProvider()

    @Volatile
    private var cachedGuestToken: String? = null

    /** 最近一次 Cookie 连通性检测的脱敏诊断信息（仅含 HTTP 状态码、错误码或异常类型，绝不含凭证） */
    @Volatile
    var lastValidationDiagnostic: String? = null
        private set

    override fun canHandle(rawInput: String): Boolean = XUrlResolver.canHandle(rawInput)

    override suspend fun extract(rawInput: String, context: ExtractContext): Result<MediaPost> = runCatching {
        val tweetId = XUrlResolver.resolveTweetId(rawInput, httpClient)
            ?: error("未能从输入中识别有效的 X（Twitter）推文链接或 ID")
        val sourceUrl = XUrlResolver.extractCanonicalSourceUrl(rawInput, tweetId)
        val nowMs = System.currentTimeMillis()
        val authPair = XCookieUtils.extractAuthPair(context.cookie)

        if (!context.preferFallback && authPair != null) {
            extractViaAuthenticatedGraphQl(
                tweetId = tweetId,
                sourceUrl = sourceUrl,
                auth = authPair,
                context = context,
                nowMs = nowMs
            )
        } else {
            extractViaAnonymousDualTrack(
                tweetId = tweetId,
                sourceUrl = sourceUrl,
                context = context,
                nowMs = nowMs
            )
        }
    }

    override suspend fun validateCookie(cookie: String): CookieHealth {
        val auth = XCookieUtils.extractAuthPair(cookie)
        if (auth == null) {
            lastValidationDiagnostic = "缺少有效 auth_token 或 ct0（或含非 ASCII 字符）"
            println("[Glimpse][XExtractor] validateCookie -> ANONYMOUS_ONLY | $lastValidationDiagnostic")
            return CookieHealth.ANONYMOUS_ONLY
        }

        var sawAuthRejected = false
        val diagnostics = mutableListOf<String>()

        for (url in XGraphQlConfig.ACCOUNT_VALIDATION_URLS) {
            val secFetchSite = if (url.contains("://api.x.com/")) "same-site" else "same-origin"
            val outcome = runCatching {
                val resp = httpClient.get(url) {
                    applyAuthenticatedHeaders(auth, secFetchSite = secFetchSite)
                }
                val status = resp.status.value
                val cfMitigated = resp.headers["cf-mitigated"]
                val body = runCatching { resp.bodyAsText() }.getOrDefault("")
                val trimmedBody = body.trimStart()
                when {
                    status == 200 && (trimmedBody.startsWith("{") || trimmedBody.startsWith("[")) -> {
                        lastValidationDiagnostic = "HTTP 200 OK"
                        println("[Glimpse][XExtractor] validateCookie -> VALID | $lastValidationDiagnostic ($url)")
                        return CookieHealth.VALID
                    }
                    status == 200 -> {
                        diagnostics.add("HTTP 200 (非 JSON 响应)")
                    }
                    status == 401 || status == 403 -> {
                        sawAuthRejected = true
                        val isCfHtml = !cfMitigated.isNullOrBlank() ||
                            trimmedBody.startsWith("<!doctype", ignoreCase = true) ||
                            trimmedBody.startsWith("<html", ignoreCase = true)
                        val detail = if (isCfHtml) {
                            "Cloudflare 拦截"
                        } else {
                            extractApiErrorBrief(trimmedBody)
                        }
                        diagnostics.add(
                            if (detail != null) "HTTP $status ($detail)" else "HTTP $status"
                        )
                    }
                    else -> {
                        val detail = extractApiErrorBrief(trimmedBody)
                        diagnostics.add(
                            if (detail != null) "HTTP $status ($detail)" else "HTTP $status"
                        )
                    }
                }
            }
            outcome.exceptionOrNull()?.let { err ->
                val cls = err::class.simpleName ?: "Exception"
                val msg = err.message?.replace(Regex("""\s+"""), " ")?.take(60).orEmpty()
                diagnostics.add(if (msg.isNotBlank()) "$cls: $msg" else cls)
            }
        }

        val result = if (sawAuthRejected) CookieHealth.EXPIRED else CookieHealth.NETWORK_ERROR
        lastValidationDiagnostic = diagnostics.distinct().take(2).joinToString("; ").ifBlank { "未知错误" }
        println("[Glimpse][XExtractor] validateCookie -> $result | $lastValidationDiagnostic")
        return result
    }

    private fun extractApiErrorBrief(body: String): String? {
        if (!body.startsWith("{")) return null
        return runCatching {
            val root = GlimpseHttpClient.sharedJson.parseToJsonElement(body).jsonObject
            val errors = root["errors"] as? JsonArray ?: return null
            val first = errors.firstOrNull()?.jsonObject ?: return null
            val code = first["code"]?.jsonPrimitive?.content?.trim()
            val message = first["message"]?.jsonPrimitive?.content?.trim()?.take(48)
            when {
                !code.isNullOrBlank() && !message.isNullOrBlank() -> "code=$code: $message"
                !code.isNullOrBlank() -> "code=$code"
                !message.isNullOrBlank() -> message
                else -> null
            }
        }.getOrNull()
    }

    private enum class GraphQlOperation(val label: String) {
        TWEET_RESULT_BY_REST_ID("TweetResultByRestId"),
        TWEET_DETAIL("TweetDetail")
    }

    private suspend fun fetchGraphQlWithSelfHeal(
        operation: GraphQlOperation,
        tweetId: String,
        auth: XAuthCookies
    ): String {
        for (attempt in 0..2) {
            val queryId = when (operation) {
                GraphQlOperation.TWEET_RESULT_BY_REST_ID ->
                    XGraphQlDiscovery.tweetResultByRestIdQueryId ?: XGraphQlConfig.TWEET_RESULT_BY_REST_ID_QUERY_ID
                GraphQlOperation.TWEET_DETAIL ->
                    XGraphQlDiscovery.tweetDetailQueryId ?: XGraphQlConfig.TWEET_DETAIL_QUERY_ID
            }
            val extraFeatures = XGraphQlDiscovery.extraFeatures
            val url = when (operation) {
                GraphQlOperation.TWEET_RESULT_BY_REST_ID ->
                    XGraphQlConfig.buildTweetResultByRestIdUrl(tweetId, queryId = queryId, extraFeatures = extraFeatures)
                GraphQlOperation.TWEET_DETAIL ->
                    XGraphQlConfig.buildTweetDetailUrl(tweetId, queryId = queryId, extraFeatures = extraFeatures)
            }

            val resp = httpClient.get(url) { applyAuthenticatedHeaders(auth) }
            val status = resp.status.value
            if (status == 401 || status == 403) {
                throw XRestrictedContentException(
                    "X Cookie 已失效或被风控拦截（HTTP $status），请重新登录或更新 Cookie（auth_token / ct0）",
                    requiresAuthCookie = true
                )
            }
            val body = resp.bodyAsText()
            if (status == 404 && attempt < 2) {
                if (XGraphQlDiscovery.refreshQueryIds(httpClient, auth.rawCookie)) {
                    continue
                }
            }
            if (status == 400 && attempt < 2) {
                if (XGraphQlDiscovery.recordMissingFeatures(body)) {
                    continue
                }
            }
            if (!resp.status.isSuccess()) {
                val brief = extractApiErrorBrief(body.trimStart())
                error(if (brief != null) "${operation.label} 返回 HTTP $status ($brief)" else "${operation.label} 返回 HTTP $status")
            }
            return body
        }
        error("${operation.label} 重试后仍请求失败")
    }

    private suspend fun extractViaAuthenticatedGraphQl(
        tweetId: String,
        sourceUrl: String,
        auth: XAuthCookies,
        context: ExtractContext,
        nowMs: Long
    ): MediaPost {
        // 1. 主 GraphQL 接口：TweetResultByRestId（支持 queryId 404 自动刷新与 400 缺失 feature 自愈）
        val primaryAttempt = runCatching {
            val body = fetchGraphQlWithSelfHeal(GraphQlOperation.TWEET_RESULT_BY_REST_ID, tweetId, auth)
            XMediaParser.parseGraphQlResponse(
                jsonText = body,
                tweetId = tweetId,
                sourceUrl = sourceUrl,
                qualityMode = context.qualityMode,
                credentialLevel = CredentialLevel.LOGGED_IN,
                extractedAtEpochMs = nowMs
            )
        }
        primaryAttempt.getOrNull()?.let { return it }

        val primaryErr = primaryAttempt.exceptionOrNull()
        // 2. 备选 GraphQL 接口：TweetDetail（当 TweetResultByRestId 返回异常或结构变更时）
        val detailAttempt = runCatching {
            val body = fetchGraphQlWithSelfHeal(GraphQlOperation.TWEET_DETAIL, tweetId, auth)
            XMediaParser.parseGraphQlResponse(
                jsonText = body,
                tweetId = tweetId,
                sourceUrl = sourceUrl,
                qualityMode = context.qualityMode,
                credentialLevel = CredentialLevel.LOGGED_IN,
                extractedAtEpochMs = nowMs
            )
        }
        detailAttempt.getOrNull()?.let { return it }

        // 3. 若两个 GraphQL 端点均失败（例如 queryId 或 features 轮换返回 HTTP 400），平滑回退至 Syndication
        val detailErr = detailAttempt.exceptionOrNull()
        val diagnostic = listOfNotNull(primaryErr?.message, detailErr?.message).joinToString("；")
        return runCatching {
            fetchSyndication(
                tweetId = tweetId,
                sourceUrl = sourceUrl,
                context = context,
                credentialLevel = CredentialLevel.LOGGED_IN,
                nowMs = nowMs,
                isDegraded = true,
                degradeReason = "GraphQL 接口异常（$diagnostic），已平滑回退至 Syndication 公开解析"
            )
        }.getOrElse { syndicationErr ->
            // 如果明确定位是 Cookie 失效，优先抛出清晰鉴权错误
            if (primaryErr is XRestrictedContentException && !primaryErr.requiresAuthCookie) throw primaryErr
            if (detailErr is XRestrictedContentException) throw detailErr
            if (primaryErr is XRestrictedContentException) throw primaryErr
            throw IllegalStateException(
                "X 登录态解析失败（$diagnostic），回退 Syndication 亦失败：${syndicationErr.message}"
            )
        }
    }

    private suspend fun extractViaAnonymousDualTrack(
        tweetId: String,
        sourceUrl: String,
        context: ExtractContext,
        nowMs: Long
    ): MediaPost {
        // 1. 免登录首选稳定方案：Syndication API
        val syndicationAttempt = runCatching {
            fetchSyndication(
                tweetId = tweetId,
                sourceUrl = sourceUrl,
                context = context,
                credentialLevel = CredentialLevel.ANONYMOUS,
                nowMs = nowMs,
                isDegraded = false,
                degradeReason = null
            )
        }
        syndicationAttempt.getOrNull()?.let { return it }

        // 2. Syndication 未返回有效媒体（如敏感/受限/Tombstone/404）时，尝试 Guest Token + GraphQL 进一步解析或确诊
        val guestAttempt = runCatching {
            var guestToken = obtainGuestToken(forceRefresh = false)
            var url = XGraphQlConfig.buildTweetResultByRestIdUrl(
                tweetId = tweetId,
                queryId = XGraphQlDiscovery.tweetResultByRestIdQueryId ?: XGraphQlConfig.TWEET_RESULT_BY_REST_ID_QUERY_ID,
                extraFeatures = XGraphQlDiscovery.extraFeatures
            )
            var resp = httpClient.get(url) { applyGuestHeaders(guestToken) }
            if (resp.status.value == 403 || resp.status.value == 401 || resp.status.value == 429) {
                guestToken = obtainGuestToken(forceRefresh = true)
                resp = httpClient.get(url) { applyGuestHeaders(guestToken) }
            }
            if (resp.status.value == 404 && XGraphQlDiscovery.refreshQueryIds(httpClient, null)) {
                url = XGraphQlConfig.buildTweetResultByRestIdUrl(
                    tweetId = tweetId,
                    queryId = XGraphQlDiscovery.tweetResultByRestIdQueryId ?: XGraphQlConfig.TWEET_RESULT_BY_REST_ID_QUERY_ID,
                    extraFeatures = XGraphQlDiscovery.extraFeatures
                )
                resp = httpClient.get(url) { applyGuestHeaders(guestToken) }
            }
            if (!resp.status.isSuccess()) {
                throw XRestrictedContentException(
                    XMediaParser.MSG_NEED_COOKIE_RESTRICTED,
                    requiresAuthCookie = true
                )
            }
            val body = resp.bodyAsText()
            XMediaParser.parseGraphQlResponse(
                jsonText = body,
                tweetId = tweetId,
                sourceUrl = sourceUrl,
                qualityMode = context.qualityMode,
                credentialLevel = CredentialLevel.ANONYMOUS,
                extractedAtEpochMs = nowMs
            )
        }
        guestAttempt.getOrNull()?.let { return it }

        val guestErr = guestAttempt.exceptionOrNull()
        val synErr = syndicationAttempt.exceptionOrNull()
        if (guestErr is XRestrictedContentException) throw guestErr
        if (synErr is XRestrictedContentException) throw synErr

        throw IllegalStateException(
            synErr?.message ?: guestErr?.message ?: XMediaParser.MSG_NEED_COOKIE_RESTRICTED
        )
    }

    private suspend fun fetchSyndication(
        tweetId: String,
        sourceUrl: String,
        context: ExtractContext,
        credentialLevel: CredentialLevel,
        nowMs: Long,
        isDegraded: Boolean,
        degradeReason: String?
    ): MediaPost {
        val token = XSyndicationToken.compute(tweetId)
        val url = XGraphQlConfig.buildSyndicationUrl(tweetId, token)
        val resp = httpClient.get(url) {
            header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
            header(HttpHeaders.Accept, "application/json, text/plain, */*")
            header(HttpHeaders.Referrer, "https://platform.twitter.com/")
        }
        if (resp.status.value == 404) {
            throw XRestrictedContentException(
                XMediaParser.MSG_NEED_COOKIE_RESTRICTED,
                requiresAuthCookie = true
            )
        }
        if (!resp.status.isSuccess()) {
            error("Syndication 接口返回 HTTP ${resp.status.value}")
        }
        val body = resp.bodyAsText()
        return XMediaParser.parseSyndicationResponse(
            jsonText = body,
            tweetId = tweetId,
            sourceUrl = sourceUrl,
            qualityMode = context.qualityMode,
            credentialLevel = credentialLevel,
            extractedAtEpochMs = nowMs,
            isDegraded = isDegraded,
            degradeReason = degradeReason
        )
    }

    private suspend fun obtainGuestToken(forceRefresh: Boolean): String {
        if (!forceRefresh) {
            cachedGuestToken?.let { return it }
        }
        val resp = httpClient.post(XGraphQlConfig.GUEST_ACTIVATE_URL) {
            header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
            header(HttpHeaders.Authorization, "Bearer ${XGraphQlConfig.WEB_BEARER_TOKEN}")
            header(HttpHeaders.Referrer, "https://x.com/")
        }
        if (!resp.status.isSuccess()) {
            error("激活 X Guest Token 失败（HTTP ${resp.status.value}）")
        }
        val obj: JsonObject = GlimpseHttpClient.sharedJson.parseToJsonElement(resp.bodyAsText()).jsonObject
        val token = obj["guest_token"]?.jsonPrimitive?.content?.trim().orEmpty()
        check(token.isNotEmpty()) { "X Guest Token 响应缺少 guest_token 字段" }
        cachedGuestToken = token
        return token
    }

    private fun HttpRequestBuilder.applyAuthenticatedHeaders(
        auth: XAuthCookies,
        secFetchSite: String = "same-origin"
    ) {
        header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
        header(HttpHeaders.Authorization, "Bearer ${XGraphQlConfig.WEB_BEARER_TOKEN}")
        header(HttpHeaders.Cookie, auth.rawCookie)
        header("x-csrf-token", auth.ct0)
        header("x-twitter-auth-type", "OAuth2Session")
        header("x-twitter-active-user", "yes")
        header("x-twitter-client-language", "en")
        header(HttpHeaders.Origin, "https://x.com")
        header(HttpHeaders.Referrer, "https://x.com/")
        header(HttpHeaders.Accept, "*/*")
        header(HttpHeaders.AcceptLanguage, "zh-CN,zh;q=0.9,en;q=0.8")
        header("Sec-Fetch-Dest", "empty")
        header("Sec-Fetch-Mode", "cors")
        header("Sec-Fetch-Site", secFetchSite)
    }

    private fun HttpRequestBuilder.applyGuestHeaders(guestToken: String) {
        header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
        header(HttpHeaders.Authorization, "Bearer ${XGraphQlConfig.WEB_BEARER_TOKEN}")
        header("x-guest-token", guestToken)
        header("x-twitter-active-user", "yes")
        header("x-twitter-client-language", "en")
        header(HttpHeaders.Origin, "https://x.com")
        header(HttpHeaders.Referrer, "https://x.com/")
        header(HttpHeaders.Accept, "*/*")
    }
}
