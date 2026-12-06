package io.glimpse.extractor.api

import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.Platform
import io.glimpse.core.model.QualityMode

/**
 * 统一平台解析器插件接口（抖音 / B 站 / X / 小红书统一实现）。
 */
interface PlatformExtractor {
    val platform: Platform
    val displayName: String

    /** 从整段分享口令或 URL 中识别是否归属本平台 */
    fun canHandle(rawInput: String): Boolean

    /** 执行解析（含短链追踪、主接口请求、风控时平滑降级） */
    suspend fun extract(rawInput: String, context: ExtractContext): Result<MediaPost>

    /** 检测本地保存的 Cookie / 登录态是否仍然有效 */
    suspend fun validateCookie(cookie: String): CookieHealth
}

data class ExtractContext(
    val qualityMode: QualityMode,
    val cookie: String?,
    val preferFallback: Boolean = false
)

enum class CookieHealth {
    VALID,
    EXPIRED,
    ANONYMOUS_ONLY,
    NETWORK_ERROR
}

/**
 * 可插拔、可黄金样本单测的签名提供者接口。
 */
interface SignatureProvider {
    val name: String
    fun sign(params: SignInput): String
}

data class SignInput(
    val queryString: String,
    val userAgent: String,
    val body: String = "",
    val timestampMs: Long,
    val randomSeed: ByteArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SignInput) return false
        return queryString == other.queryString &&
            userAgent == other.userAgent &&
            body == other.body &&
            timestampMs == other.timestampMs &&
            randomSeed.contentEquals(other.randomSeed)
    }

    override fun hashCode(): Int {
        var result = queryString.hashCode()
        result = 31 * result + userAgent.hashCode()
        result = 31 * result + body.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + (randomSeed?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * 解析器注册表，按输入文本自动路由至对应平台插件。
 */
class ExtractorRegistry(
    private val extractors: List<PlatformExtractor>
) {
    fun resolve(rawInput: String): PlatformExtractor? =
        extractors.firstOrNull { it.canHandle(rawInput) }

    fun allExtractors(): List<PlatformExtractor> = extractors
}
