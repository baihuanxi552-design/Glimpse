package io.glimpse.extractor.douyin.parser

import io.glimpse.core.network.GlimpseHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders

/**
 * 抖音链接解析目标结果。
 */
data class DouyinResolvedTarget(
    val awemeId: String,
    val kindHint: String?,
    val normalizedUrl: String
)

/**
 * 抖音链接提取、短链追踪与 ID 解析器。
 * 覆盖：v.douyin.com 分享口令短链、/video/{id}、/note/{id}、/slides/{id} 以及 ?modal_id={id}。
 */
object DouyinUrlResolver {
    private val URL_REGEX = Regex("""https?://[^\s\u4e00-\u9fa5<>"'`]+""", RegexOption.IGNORE_CASE)
    private val PATH_ID_REGEX = Regex("""/(video|note|slides)/(\d{10,25})""")
    private val MODAL_ID_REGEX = Regex("""[?&]modal_id=(\d{10,25})""")
    private val BARE_ID_REGEX = Regex("""^\d{15,25}$""")

    /**
     * 从整段分享口令或 URL 中提取首个属于抖音域名的 URL（自动去除末尾常见标点）。
     */
    fun extractDouyinUrl(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (BARE_ID_REGEX.matches(trimmed)) {
            return "https://www.douyin.com/video/$trimmed"
        }
        return URL_REGEX.findAll(trimmed)
            .map { it.value.trimEnd(')', ']', '>', ',', '.', '，', '。', '！', '!', '；', ';') }
            .firstOrNull { url ->
                val lower = url.lowercase()
                lower.contains("douyin.com") || lower.contains("iesdouyin.com")
            }
    }

    /**
     * 从非短链 URL 中直接提取作品 aweme_id 与类型线索。
     */
    fun extractIdFromUrl(url: String): DouyinResolvedTarget? {
        val pathMatch = PATH_ID_REGEX.find(url)
        if (pathMatch != null) {
            val kind = pathMatch.groupValues[1]
            val id = pathMatch.groupValues[2]
            return DouyinResolvedTarget(
                awemeId = id,
                kindHint = kind,
                normalizedUrl = url
            )
        }
        val modalMatch = MODAL_ID_REGEX.find(url)
        if (modalMatch != null) {
            val id = modalMatch.groupValues[1]
            return DouyinResolvedTarget(
                awemeId = id,
                kindHint = "modal",
                normalizedUrl = url
            )
        }
        return null
    }

    /**
     * 完整解析入口：若是短链（如 v.douyin.com），通过 HTTP 重定向跟踪落脚 URL 后提取 aweme_id。
     */
    suspend fun resolve(rawInput: String, httpClient: HttpClient): Result<DouyinResolvedTarget> = runCatching {
        val extractedUrl = extractDouyinUrl(rawInput)
            ?: error("未在输入文本中检测到有效的抖音链接或作品 ID")

        extractIdFromUrl(extractedUrl)?.let { return@runCatching it }

        val response = httpClient.get(extractedUrl) {
            header(HttpHeaders.UserAgent, GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
            header(HttpHeaders.AcceptLanguage, "zh-CN,zh;q=0.9")
        }
        val finalUrl = response.call.request.url.toString()
        extractIdFromUrl(finalUrl)
            ?: error("无法从重定向链接中提取抖音作品 ID：$finalUrl")
    }
}
