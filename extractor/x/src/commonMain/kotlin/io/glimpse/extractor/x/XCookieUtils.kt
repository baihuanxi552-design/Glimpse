package io.glimpse.extractor.x

/**
 * X（Twitter）Cookie 解析与必需凭证提取工具。
 */
data class XAuthCookies(
    val authToken: String,
    val ct0: String,
    val rawCookie: String
)

object XCookieUtils {
    /**
     * X（Twitter）请求所需的 Cookie 白名单，过滤第三方站点杂项与非 ASCII 值。
     */
    private val X_COOKIE_WHITELIST = setOf(
        "auth_token",
        "ct0",
        "twid",
        "kdt",
        "guest_id",
        "guest_id_marketing",
        "guest_id_ads",
        "personalization_id",
        "cf_clearance",
        "__cf_bm",
        "lang",
        "__cuid"
    )

    private fun isValidHeaderAscii(s: String): Boolean =
        s.isNotEmpty() && s.all { it in '\u0021'..'\u007E' }

    fun parseCookieMap(rawCookie: String?): Map<String, String> {
        if (rawCookie.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        rawCookie.split(';').forEach { segment ->
            val part = segment.trim()
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    result[k] = v
                }
            }
        }
        return result
    }

    /**
     * 仅保留 X 白名单内且符合 HTTP Header ASCII 规范的键值对，剥离无关站点 Cookie 与非 ASCII 字符。
     */
    fun sanitizeForX(rawCookie: String?): String {
        val map = parseCookieMap(rawCookie)
        if (map.isEmpty()) return ""
        return map.entries
            .filter { (key, value) ->
                key in X_COOKIE_WHITELIST && isValidHeaderAscii(key) && isValidHeaderAscii(value)
            }
            .joinToString("; ") { "${it.key}=${it.value}" }
    }

    /**
     * 提取用于 X Web GraphQL 认证的核心键值对：`auth_token` 与 `ct0`（CSRF Token）。
     * 仅当两者同时存在、非空且符合 ASCII 规范时返回有效认证对象，并对原始 Cookie 进行白名单提纯。
     */
    fun extractAuthPair(rawCookie: String?): XAuthCookies? {
        val map = parseCookieMap(rawCookie)
        val authToken = map["auth_token"]?.trim().orEmpty()
        val ct0 = map["ct0"]?.trim().orEmpty()
        if (!isValidHeaderAscii(authToken) || !isValidHeaderAscii(ct0)) return null
        val sanitized = sanitizeForX(rawCookie)
        return XAuthCookies(
            authToken = authToken,
            ct0 = ct0,
            rawCookie = sanitized
        )
    }

    /**
     * 返回缺失的关键 Cookie 字段名（用于设置页与引导提示）。
     */
    fun missingRequiredFields(rawCookie: String?): List<String> {
        val map = parseCookieMap(rawCookie)
        val missing = mutableListOf<String>()
        if (map["auth_token"].isNullOrBlank()) missing.add("auth_token")
        if (map["ct0"].isNullOrBlank()) missing.add("ct0")
        return missing
    }
}
