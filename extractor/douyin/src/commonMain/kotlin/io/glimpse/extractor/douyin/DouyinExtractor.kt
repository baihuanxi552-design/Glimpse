package io.glimpse.extractor.douyin

import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.Platform
import io.glimpse.core.network.GlimpseHttpClient
import io.glimpse.extractor.api.CookieHealth
import io.glimpse.extractor.api.ExtractContext
import io.glimpse.extractor.api.PlatformExtractor
import io.glimpse.extractor.api.SignInput
import io.glimpse.extractor.api.SignatureProvider
import io.glimpse.extractor.douyin.parser.DouyinMobileFallbackParser
import io.glimpse.extractor.douyin.parser.DouyinUrlResolver
import io.glimpse.extractor.douyin.parser.DouyinWebParser
import io.glimpse.extractor.douyin.sign.ABogusSigner
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 浏览器内核详情抓取桥接（用于绕过抖音 ArgusSecurityPlugin 动态签名风控）：
 * - Windows 桌面端由本机无头 Edge/Chrome CDP 实现；
 * - Android 端由离屏 WebView JS 抓包钩子实现。
 */
fun interface DouyinBrowserDetailFetcher {
    suspend fun fetchDetailJson(
        awemeId: String,
        kindHint: String?,
        cookieHeader: String?
    ): Result<String>
}

/**
 * 抖音作品解析器：
 * 1. 优先请求 Web PC 详情接口（/aweme/v1/web/aweme/detail/ + a_bogus + ttwid/Cookie）以获取 4K/60FPS/HEVC 与实况原图；
 * 2. 若 Web 接口被 Argus 动态签名风控拦截，自动无缝切换到浏览器内核桥接（CDP / WebView）截获页面真实详情 JSON；
 * 3. 若仍受限，自动平滑降级到 iesdouyin.com 移动端分享页并在 metadata 标记降级原因。
 */
class DouyinExtractor(
    private val httpClientProvider: () -> HttpClient,
    private val signatureProvider: SignatureProvider = ABogusSigner(),
    private val browserDetailFetcher: DouyinBrowserDetailFetcher? = null
) : PlatformExtractor {
    constructor(
        httpClient: HttpClient = GlimpseHttpClient.create(),
        signatureProvider: SignatureProvider = ABogusSigner(),
        browserDetailFetcher: DouyinBrowserDetailFetcher? = null
    ) : this(
        httpClientProvider = { httpClient },
        signatureProvider = signatureProvider,
        browserDetailFetcher = browserDetailFetcher
    )

    private val httpClient: HttpClient get() = httpClientProvider()
    private val ttwidProvider = DouyinTtwidProvider(httpClientProvider)

    override val platform: Platform = Platform.DOUYIN
    override val displayName: String = "抖音"

    override fun canHandle(rawInput: String): Boolean {
        val text = rawInput.trim().lowercase()
        return text.contains("douyin.com") ||
            text.contains("iesdouyin.com") ||
            Regex("""^\d{15,25}$""").matches(text)
    }

    override suspend fun extract(rawInput: String, context: ExtractContext): Result<MediaPost> = runCatching {
        val target = DouyinUrlResolver.resolve(rawInput, httpClient).getOrThrow()
        val (cookieHeader, credentialLevel) = ttwidProvider.buildEffectiveCookie(context.cookie)
        val nowMs = System.currentTimeMillis()

        if (!context.preferFallback) {
            val webResult = fetchFromWebDetail(
                awemeId = target.awemeId,
                kindHint = target.kindHint,
                sourceUrl = target.normalizedUrl,
                cookieHeader = cookieHeader,
                credentialLevel = credentialLevel,
                context = context,
                nowMs = nowMs
            )
            if (webResult.isSuccess) {
                return@runCatching webResult.getOrThrow()
            }
            val webReason = webResult.exceptionOrNull()?.message ?: "Web 接口风控受限"

            var browserReason: String? = null
            if (browserDetailFetcher != null) {
                val browserJsonResult = browserDetailFetcher.fetchDetailJson(
                    awemeId = target.awemeId,
                    kindHint = target.kindHint,
                    cookieHeader = cookieHeader
                )
                if (browserJsonResult.isSuccess) {
                    val parsedBrowser = DouyinWebParser.parseWebDetailResponse(
                        rawJson = browserJsonResult.getOrThrow(),
                        sourceUrl = target.normalizedUrl,
                        qualityMode = context.qualityMode,
                        credentialLevel = credentialLevel,
                        extractedAtEpochMs = nowMs
                    )
                    if (parsedBrowser.isSuccess) {
                        return@runCatching parsedBrowser.getOrThrow()
                    }
                    browserReason = parsedBrowser.exceptionOrNull()?.message ?: "浏览器 JSON 解析失败"
                } else {
                    browserReason = browserJsonResult.exceptionOrNull()?.message ?: "浏览器内核抓取失败"
                }
            }

            val fallbackResult = fetchFromMobileFallback(
                awemeId = target.awemeId,
                kindHint = target.kindHint,
                sourceUrl = target.normalizedUrl,
                credentialLevel = credentialLevel,
                degradeReason = "已切换移动端降级解析：$webReason",
                context = context,
                nowMs = nowMs
            )
            if (fallbackResult.isSuccess) {
                return@runCatching fallbackResult.getOrThrow()
            }
            val isArgusBlocked = webReason.contains("403") ||
                webReason.contains("UIFID", ignoreCase = true) ||
                webReason.contains("Argus", ignoreCase = true)
            val hasUifidCookie = extractCookieField(cookieHeader, "UIFID") != null ||
                extractCookieField(cookieHeader, "UIFID_TEMP") != null
            if (isArgusBlocked && !hasUifidCookie) {
                val suffix = browserReason?.let { "（内置浏览器兜底：$it）" }.orEmpty()
                error("抖音已开启 Argus 风控（Web 接口返回 403 缺少 UIFID，且移动端分享页已下线作品数据）。请前往「设置中心」粘贴浏览器抖音 Cookie 或 cURL 后重试。$suffix")
            }
            val fallbackReason = fallbackResult.exceptionOrNull()?.message ?: "未知错误"
            val combined = buildString {
                append("Web 端：").append(webReason)
                if (!browserReason.isNullOrBlank()) {
                    append("；浏览器内核：").append(browserReason)
                }
                append("；移动端降级：").append(fallbackReason)
            }
            error(combined)
        }

        fetchFromMobileFallback(
            awemeId = target.awemeId,
            kindHint = target.kindHint,
            sourceUrl = target.normalizedUrl,
            credentialLevel = credentialLevel,
            degradeReason = "用户偏好或配置直接启用移动端解析",
            context = context,
            nowMs = nowMs
        ).getOrThrow()
    }

    override suspend fun validateCookie(cookie: String): CookieHealth {
        val trimmed = cookie.trim()
        if (trimmed.isEmpty()) return CookieHealth.ANONYMOUS_ONLY

        val hasLoginFields = extractCookieField(trimmed, "sessionid") != null ||
            extractCookieField(trimmed, "sessionid_ss") != null ||
            extractCookieField(trimmed, "passport_csrf_token") != null
        val hasVisitorFields = extractCookieField(trimmed, "UIFID") != null ||
            extractCookieField(trimmed, "UIFID_TEMP") != null ||
            extractCookieField(trimmed, "ttwid") != null

        return runCatching {
            val resp = httpClient.get("https://www.douyin.com/aweme/v1/web/user/profile/self/") {
                header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
                header(HttpHeaders.Referrer, DOUYIN_REFERER)
                header(HttpHeaders.Cookie, trimmed)
            }
            val body = resp.bodyAsText()
            if (resp.status.value == 403 || body.isBlank()) {
                // 抖音 Web 接口会对裸请求返回 403 或空包，依据本地核心指纹与会话字段判断可用性
                return@runCatching when {
                    hasLoginFields && hasVisitorFields -> CookieHealth.VALID
                    hasVisitorFields -> CookieHealth.ANONYMOUS_ONLY
                    else -> CookieHealth.EXPIRED
                }
            }
            val root = GlimpseHttpClient.sharedJson.parseToJsonElement(body).jsonObject
            val statusCode = root["status_code"]?.jsonPrimitive?.content?.toIntOrNull() ?: -1
            val hasUser = root.containsKey("user") && root["user"].toString() != "null"
            when {
                statusCode == 0 && hasUser -> CookieHealth.VALID
                hasLoginFields && hasVisitorFields -> CookieHealth.VALID
                hasLoginFields -> CookieHealth.EXPIRED
                else -> CookieHealth.ANONYMOUS_ONLY
            }
        }.getOrElse {
            CookieHealth.NETWORK_ERROR
        }
    }

    private suspend fun fetchFromWebDetail(
        awemeId: String,
        kindHint: String?,
        sourceUrl: String,
        cookieHeader: String,
        credentialLevel: CredentialLevel,
        context: ExtractContext,
        nowMs: Long
    ): Result<MediaPost> = runCatching {
        val ua = GlimpseHttpClient.DEFAULT_WEB_USER_AGENT
        val msToken = extractCookieField(cookieHeader, "msToken") ?: ttwidProvider.generateMsToken()
        val queryParams = buildWebDetailQuery(
            awemeId = awemeId,
            msToken = msToken,
            cookieHeader = cookieHeader
        )
        val aBogus = signatureProvider.sign(
            SignInput(
                queryString = queryParams,
                userAgent = ua,
                body = "",
                timestampMs = nowMs,
                randomSeed = null
            )
        )
        val refererUrl = if (kindHint == "note") {
            "https://www.douyin.com/note/$awemeId"
        } else {
            "https://www.douyin.com/video/$awemeId"
        }
        val fullUrl = "https://www.douyin.com/aweme/v1/web/aweme/detail/?$queryParams&a_bogus=${aBogus.encodeURLParameter()}"
        val resp = httpClient.get(fullUrl) {
            header(HttpHeaders.UserAgent, ua)
            header(HttpHeaders.Referrer, refererUrl)
            header(HttpHeaders.Accept, "application/json, text/plain, */*")
            header(HttpHeaders.AcceptLanguage, "zh-CN,zh;q=0.9")
            if (cookieHeader.isNotBlank()) {
                header(HttpHeaders.Cookie, cookieHeader)
            }
        }
        val body = resp.bodyAsText()
        if (resp.status.value == 403 ||
            body.contains("Uifid Not Found", ignoreCase = true) ||
            body.contains("ArgusSecurityPlugin", ignoreCase = true)
        ) {
            error("Web 接口被抖音 Argus 风控拦截（HTTP 403，缺少有效 UIFID Cookie）")
        }
        if (body.isBlank()) {
            error("Web 接口返回空响应（状态码：${resp.status.value}）")
        }
        DouyinWebParser.parseWebDetailResponse(
            rawJson = body,
            sourceUrl = sourceUrl,
            qualityMode = context.qualityMode,
            credentialLevel = credentialLevel,
            extractedAtEpochMs = nowMs
        ).getOrThrow()
    }

    private suspend fun fetchFromMobileFallback(
        awemeId: String,
        kindHint: String?,
        sourceUrl: String,
        credentialLevel: CredentialLevel,
        degradeReason: String,
        context: ExtractContext,
        nowMs: Long
    ): Result<MediaPost> = runCatching {
        val pathSegment = if (kindHint == "note" || kindHint == "slides") "note" else "video"
        val shareUrl = "https://www.iesdouyin.com/share/$pathSegment/$awemeId/"
        val html = httpClient.get(shareUrl) {
            header(HttpHeaders.UserAgent, MOBILE_USER_AGENT)
            header(HttpHeaders.AcceptLanguage, "zh-CN,zh;q=0.9")
        }.bodyAsText()

        DouyinMobileFallbackParser.parseShareHtml(
            html = html,
            sourceUrl = sourceUrl,
            qualityMode = context.qualityMode,
            credentialLevel = credentialLevel,
            degradeReason = degradeReason,
            extractedAtEpochMs = nowMs
        ).getOrThrow()
    }

    companion object {
        const val DOUYIN_REFERER = "https://www.douyin.com/"
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Xiaomi 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        /**
         * 构造抖音 Web 详情接口查询串，并将 Cookie 中的 `UIFID`/`UIFID_TEMP` 与 `s_v_web_id` 自动透传为同源参数。
         */
        internal fun buildWebDetailQuery(
            awemeId: String,
            msToken: String,
            cookieHeader: String = ""
        ): String {
            val uifid = extractCookieField(cookieHeader, "UIFID")
                ?: extractCookieField(cookieHeader, "UIFID_TEMP")
            val sVWebId = extractCookieField(cookieHeader, "s_v_web_id")

            return buildList {
                add("device_platform=webapp")
                add("aid=6383")
                add("channel=channel_pc_web")
                add("aweme_id=$awemeId")
                add("update_version_code=170400")
                add("pc_client_type=1")
                add("version_code=290100")
                add("version_name=29.1.0")
                add("cookie_enabled=true")
                add("screen_width=1920")
                add("screen_height=1080")
                add("browser_language=zh-CN")
                add("browser_platform=Win32")
                add("browser_name=Chrome")
                add("browser_version=131.0.0.0")
                add("browser_online=true")
                add("engine_name=Blink")
                add("engine_version=131.0.0.0")
                add("os_name=Windows")
                add("os_version=10")
                add("cpu_core_num=16")
                add("device_memory=8")
                add("platform=PC")
                add("downlink=10")
                add("effective_type=4g")
                add("round_trip_time=50")
                if (!uifid.isNullOrBlank()) {
                    add("uifid=${uifid.encodeURLParameter()}")
                }
                if (!sVWebId.isNullOrBlank()) {
                    val encodedFp = sVWebId.encodeURLParameter()
                    add("verifyFp=$encodedFp")
                    add("fp=$encodedFp")
                }
                add("msToken=${msToken.encodeURLParameter()}")
            }.joinToString("&")
        }

        internal fun extractCookieField(cookie: String, key: String): String? =
            Regex("""(?:^|;\s*)${Regex.escape(key)}=([^;]+)""", RegexOption.IGNORE_CASE)
                .find(cookie)
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
    }
}
