package io.glimpse.core.media

import io.glimpse.core.model.Platform
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 跨平台安全文件名与路径模板渲染器。
 * 过滤 Windows/Android 非法文件名字符并限制单段长度，防止路径穿越与截断异常。
 */
object FileNameSanitizer {
    private val INVALID_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd")
        .withZone(ZoneId.systemDefault())

    fun sanitizeSegment(raw: String, fallback: String = "untitled", maxLen: Int = 60): String {
        val cleaned = raw
            .replace(INVALID_CHARS, "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd('.', ' ')
        val safe = if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") fallback else cleaned
        return if (safe.length > maxLen) safe.substring(0, maxLen).trimEnd('.', ' ') else safe
    }

    /**
     * 渲染输出子目录与基础文件名（不含扩展名）。
     * 返回 Pair(subDir, baseName)。
     */
    fun renderPathTemplate(
        template: String,
        platform: Platform,
        author: String,
        postId: String,
        index: Int,
        title: String,
        quality: String,
        timestampMs: Long = System.currentTimeMillis(),
        prefixMvimg: Boolean = false
    ): Pair<String, String> {
        val dateStr = DATE_FORMATTER.format(Instant.ofEpochMilli(timestampMs))
        val safeAuthor = sanitizeSegment(author, "unknown_author", 32)
        val safePostId = sanitizeSegment(postId, "post", 32)
        val safeTitle = sanitizeSegment(title, safePostId, 48)
        val safeQuality = sanitizeSegment(quality, "best", 24)
        val safePlatform = platform.name.lowercase()

        val rendered = template
            .ifBlank { "{author}/{postId}_{index}" }
            .replace("{platform}", safePlatform)
            .replace("{author}", safeAuthor)
            .replace("{postId}", safePostId)
            .replace("{index}", index.toString())
            .replace("{title}", safeTitle)
            .replace("{quality}", safeQuality)
            .replace("{date}", dateStr)

        val parts = rendered.replace('\\', '/')
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }

        val dirParts = if (parts.size > 1) parts.dropLast(1).map { sanitizeSegment(it, "Glimpse", 40) } else emptyList()
        val rawBase = parts.lastOrNull()?.let { sanitizeSegment(it, "${safePostId}_$index", 80) }
            ?: "${safePostId}_$index"
        val finalBase = if (prefixMvimg && !rawBase.startsWith("MVIMG_")) {
            "MVIMG_${dateStr}_$rawBase"
        } else {
            rawBase
        }
        val subDir = if (dirParts.isEmpty()) "Glimpse" else "Glimpse/${dirParts.joinToString("/")}"
        return subDir to finalBase
    }
}
