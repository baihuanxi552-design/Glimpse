package io.glimpse.app.util

import io.glimpse.core.model.Platform
import io.glimpse.extractor.x.XCookieUtils

/**
 * 智能 Cookie 导入解析器。
 * 支持自动识别三种常见来源：
 * 1. 标准浏览器 `Cookie:` 键值对串；
 * 2. 浏览器 DevTools "Copy as cURL" 命令（提取 `-H "Cookie: ..."` / `-H 'cookie: ...'` / `-b "..."`）；
 * 3. Netscape HTTP Cookie File (`cookies.txt`) 制表符格式（按平台自动过滤目标域名）。
 */
object CookieImportParser {
    private val CURL_HEADER_COOKIE = Regex(
        """(?:-H|--header)\s+['"]cookie\s*:\s*([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val CURL_B_FLAG = Regex("""(?:^|\s)(?:-b|--cookie)\s+['"]([^'"]+)['"]""")

    fun parse(rawInput: String, platform: Platform = Platform.DOUYIN): Result<String> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "输入内容不能为空" }

        val extractedCookie = when {
            // 1. 判断是否为 cURL 命令
            trimmed.startsWith("curl ", ignoreCase = true) || trimmed.contains(" --header", ignoreCase = true) -> {
                val fromHeader = CURL_HEADER_COOKIE.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
                val fromB = CURL_B_FLAG.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
                val extracted = (fromHeader ?: fromB)?.trim()?.trimEnd(';')
                require(!extracted.isNullOrBlank()) { "未能在 cURL 命令中识别到 Cookie 请求头" }
                normalizeCookiePairs(extracted)
            }
            // 2. 判断是否为 Netscape cookies.txt（多行且包含制表符分隔的 7 列）
            else -> {
                val lines = trimmed.lines()
                val primaryPairs = LinkedHashMap<String, String>()
                val fallbackPairs = LinkedHashMap<String, String>()
                var hasTabLines = false
                for (line in lines) {
                    val l = line.trim()
                    if (l.isEmpty() || l.startsWith("#")) continue
                    val cols = l.split('\t')
                    if (cols.size >= 7) {
                        hasTabLines = true
                        val domain = cols[0].trim().lowercase()
                        val name = cols[5].trim()
                        val value = cols[6].trim()
                        if (name.isEmpty() || value.isEmpty()) continue
                        classifyDomainCookie(
                            platform = platform,
                            domain = domain,
                            name = name,
                            value = value,
                            primaryPairs = primaryPairs,
                            fallbackPairs = fallbackPairs
                        )
                    }
                }
                if (hasTabLines) {
                    val selected = if (platform == Platform.DOUYIN) {
                        if (primaryPairs.isNotEmpty()) primaryPairs else fallbackPairs
                    } else {
                        LinkedHashMap<String, String>().apply {
                            putAll(fallbackPairs)
                            putAll(primaryPairs)
                        }
                    }
                    val targetName = if (platform == Platform.X) "x.com / twitter.com" else "douyin.com"
                    require(selected.isNotEmpty()) { "cookies.txt 中未找到 $targetName 相关 Cookie 记录" }
                    selected.entries.joinToString("; ") { "${it.key}=${it.value}" }
                } else {
                    // 3. 标准 Cookie 串（兼容带前缀 "Cookie:"）
                    val rawPairStr = trimmed
                        .removePrefix("Cookie:")
                        .removePrefix("cookie:")
                        .trim()
                    val normalized = normalizeCookiePairs(rawPairStr)
                    require(normalized.contains("=")) { "未检测到合法的 key=value 格式 Cookie" }
                    normalized
                }
            }
        }

        if (platform == Platform.X) {
            val missing = XCookieUtils.missingRequiredFields(extractedCookie)
            require(missing.isEmpty()) {
                "X Cookie 缺少必要认证字段：${missing.joinToString("、")}，请从已登录的 x.com 页面复制完整 Cookie 或使用内置登录"
            }
            XCookieUtils.sanitizeForX(extractedCookie)
        } else {
            extractedCookie
        }
    }

    private fun classifyDomainCookie(
        platform: Platform,
        domain: String,
        name: String,
        value: String,
        primaryPairs: MutableMap<String, String>,
        fallbackPairs: MutableMap<String, String>
    ) {
        when (platform) {
            Platform.DOUYIN -> {
                when {
                    domain == ".douyin.com" || domain == "www.douyin.com" -> primaryPairs[name] = value
                    domain.contains("douyin.com") ||
                        domain.contains("bytedance.com") ||
                        domain.contains("snssdk.com") -> fallbackPairs[name] = value
                }
            }
            Platform.X -> {
                when {
                    domain == ".x.com" || domain == "x.com" -> primaryPairs[name] = value
                    domain == ".twitter.com" ||
                        domain == "twitter.com" ||
                        domain.endsWith(".x.com") ||
                        domain.endsWith(".twitter.com") -> fallbackPairs[name] = value
                }
            }
            else -> {
                primaryPairs[name] = value
            }
        }
    }

    private fun normalizeCookiePairs(raw: String): String {
        val pairs = LinkedHashMap<String, String>()
        raw.split(';').forEach { segment ->
            val part = segment.trim()
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    pairs[k] = v
                }
            }
        }
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }
}
