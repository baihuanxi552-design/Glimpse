package io.glimpse.extractor.douyin

import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.network.GlimpseHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.setCookie
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

/**
 * 抖音匿名访客 `ttwid` 自动注册与 Cookie 状态判定工具。
 */
internal class DouyinTtwidProvider(
    private val httpClientProvider: () -> HttpClient
) {
    private val httpClient: HttpClient get() = httpClientProvider()
    private val mutex = Mutex()
    private var cachedTtwid: String? = null

    suspend fun buildEffectiveCookie(userCookie: String?): Pair<String, CredentialLevel> {
        val cleaned = userCookie?.trim().orEmpty()
        if (cleaned.isNotEmpty()) {
            val hasLoginSession = cleaned.contains("sessionid=", ignoreCase = true) ||
                cleaned.contains("sessionid_ss=", ignoreCase = true) ||
                cleaned.contains("passport_csrf_token=", ignoreCase = true)
            val level = if (hasLoginSession) CredentialLevel.LOGGED_IN else CredentialLevel.ANONYMOUS
            if (cleaned.contains("ttwid=", ignoreCase = true)) {
                return cleaned to level
            }
            val ttwid = getOrFetchTtwid()
            val merged = if (ttwid != null) "$cleaned; ttwid=$ttwid" else cleaned
            return merged to level
        }

        val ttwid = getOrFetchTtwid()
        val msToken = generateMsToken()
        val anonCookie = buildString {
            if (!ttwid.isNullOrBlank()) {
                append("ttwid=").append(ttwid).append("; ")
            }
            append("msToken=").append(msToken)
        }
        return anonCookie to CredentialLevel.ANONYMOUS
    }

    suspend fun getOrFetchTtwid(): String? = mutex.withLock {
        cachedTtwid?.let { return@withLock it }
        val fetched = runCatching {
            val resp = httpClient.post("https://ttwid.bytedance.com/ttwid/union/register/") {
                header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
                header(HttpHeaders.Referrer, "https://www.douyin.com/")
                contentType(ContentType.Application.Json)
                setBody(
                    """{"region":"cn","aid":6383,"needFid":false,"service":"www.douyin.com","migrate_info":{"ticket":"","source":"node"},"cbUrlProtocol":"https","union":true}"""
                )
            }
            resp.setCookie().firstOrNull { it.name == "ttwid" }?.value
                ?: resp.headers.getAll(HttpHeaders.SetCookie)
                    ?.firstNotNullOfOrNull { header ->
                        Regex("""ttwid=([^;]+)""").find(header)?.groupValues?.getOrNull(1)
                    }
        }.getOrNull()
        if (!fetched.isNullOrBlank()) {
            cachedTtwid = fetched
        }
        fetched
    }

    fun generateMsToken(length: Int = 107): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
        return buildString(length) {
            repeat(length) {
                append(chars[Random.nextInt(chars.length)])
            }
        }
    }
}
