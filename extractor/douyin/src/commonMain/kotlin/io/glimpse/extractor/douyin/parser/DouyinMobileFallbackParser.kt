package io.glimpse.extractor.douyin.parser

import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.model.ExtractionMetadata
import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.QualityMode
import io.glimpse.core.network.GlimpseHttpClient
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * 抖音移动端分享页（iesdouyin.com）降级兜底解析器。
 * 当 Web 4K 接口遇到风控、空返回或签名失效时，提取 `window._ROUTER_DATA` 中的作品 JSON 并标记 `isDegraded = true`。
 */
object DouyinMobileFallbackParser {
    private val ROUTER_DATA_REGEX = Regex(
        """window\._ROUTER_DATA\s*=\s*(\{.*?\})\s*;?\s*</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL)
    )

    fun parseShareHtml(
        html: String,
        sourceUrl: String,
        qualityMode: QualityMode,
        credentialLevel: CredentialLevel,
        degradeReason: String,
        extractedAtEpochMs: Long
    ): Result<MediaPost> = runCatching {
        val match = ROUTER_DATA_REGEX.find(html)
            ?: error("移动端分享页 HTML 中未找到 _ROUTER_DATA 结构")
        val routerJson = match.groupValues[1].trim().trimEnd(';')
        val root = GlimpseHttpClient.sharedJson.parseToJsonElement(routerJson).jsonObject
        val aweme = findAwemeObject(root)
            ?: error("未能从 _ROUTER_DATA 中定位到作品详情节点")

        DouyinWebParser.parseAwemeObject(
            aweme = aweme,
            sourceUrl = sourceUrl,
            qualityMode = qualityMode,
            metadata = ExtractionMetadata(
                isDegraded = true,
                degradeReason = degradeReason,
                credentialLevel = credentialLevel,
                extractedAtEpochMs = extractedAtEpochMs
            )
        )
    }

    /**
     * 递归查找包含 `aweme_id` 且同时含 `video` 或 `images` 的作品 JSON 节点。
     */
    private fun findAwemeObject(node: JsonObject): JsonObject? {
        if (node.containsKey("aweme_id") && (node.containsKey("video") || node.containsKey("images"))) {
            return node
        }
        val loaderData = node["loaderData"] as? JsonObject
        if (loaderData != null) {
            for (value in loaderData.values) {
                if (value is JsonObject) {
                    findAwemeObject(value)?.let { return it }
                }
            }
        }
        for (value in node.values) {
            when (value) {
                is JsonObject -> findAwemeObject(value)?.let { return it }
                is JsonArray -> {
                    for (item in value) {
                        if (item is JsonObject) {
                            findAwemeObject(item)?.let { return it }
                        }
                    }
                }
                else -> Unit
            }
        }
        return null
    }
}
