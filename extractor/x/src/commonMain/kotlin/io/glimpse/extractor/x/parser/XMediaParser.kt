package io.glimpse.extractor.x.parser

import io.glimpse.core.model.AuthorInfo
import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.model.ExtractionMetadata
import io.glimpse.core.model.ImageAsset
import io.glimpse.core.model.ImageFormat
import io.glimpse.core.model.MediaItem
import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.Platform
import io.glimpse.core.model.QualityMode
import io.glimpse.core.model.StreamSelector
import io.glimpse.core.model.VideoCodec
import io.glimpse.core.model.VideoStream
import io.glimpse.core.network.GlimpseHttpClient
import io.ktor.http.Url
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 标记该推文需登录态 Cookie 或属于受保护/受限内容，用于指导上层双轨切换与引导文案。
 */
class XRestrictedContentException(
    message: String,
    val requiresAuthCookie: Boolean
) : IllegalStateException(message)

/**
 * X（Twitter）Syndication & GraphQL 响应统一解析器：
 * - 原图强制 `name=orig` 拼装（保留 `jpg`/`png`/`webp` 原始格式，兼容带扩展名与带参数输入，绝无双 `?`）；
 * - 视频优先提取 `video/mp4` 并按分辨率 + 码率择优（避开 `.m3u8` 切片流）；
 * - `animated_gif` 标记 `isAnimatedGif = true`；
 * - 严格优先读取 `legacy.extended_entities.media`（缺失时回退 `legacy.entities.media`）；
 * - 支持 `TweetWithVisibilityResults`、`TweetUnavailable`、`retweeted_status_result`、`quoted_status_result`；
 * - 主推文无媒体时自动提取引用推文媒体并标记 `isQuotedMedia = true`。
 */
object XMediaParser {
    private val json = GlimpseHttpClient.sharedJson
    private val VIDEO_DIMENSION_REGEX = Regex("""/(\d{2,5})x(\d{2,5})/""")

    const val MSG_NEED_COOKIE_RESTRICTED =
        "该推文为敏感/受限内容，请前往设置中心导入 X 的 Cookie（含 auth_token 与 ct0）后重试"

    data class NormalizedImageUrls(
        val preferredUrl: String,
        val fallbackUrls: List<String>,
        val format: ImageFormat,
        val formatQueryValue: String
    )

    /**
     * 将任意形态的 `pbs.twimg.com/media/...` 链接规范化为原图 `name=orig`：
     * - 输入 `.../media/AbCdEf.png` -> `.../media/AbCdEf?format=png&name=orig`
     * - 输入 `.../media/AbCdEf?format=png&name=large` -> `.../media/AbCdEf?format=png&name=orig`
     * - 输入 `.../media/AbCdEf.jpg:large` -> `.../media/AbCdEf?format=jpg&name=orig`
     */
    fun normalizeOrigImageUrl(rawUrl: String): NormalizedImageUrls {
        val trimmed = rawUrl.trim()
        val parsed = runCatching { Url(trimmed) }.getOrNull()
        if (parsed == null) {
            return NormalizedImageUrls(
                preferredUrl = trimmed,
                fallbackUrls = emptyList(),
                format = ImageFormat.UNKNOWN,
                formatQueryValue = "jpg"
            )
        }

        val queryFormat = parsed.parameters["format"]?.trim()?.lowercase()
        val rawPath = parsed.encodedPath
        // 兼容旧式 `:large` / `:orig` 后缀
        val pathWithoutLegacySize = rawPath.substringBefore(':')
        val lastSlash = pathWithoutLegacySize.lastIndexOf('/')
        val fileName = if (lastSlash >= 0) pathWithoutLegacySize.substring(lastSlash + 1) else pathWithoutLegacySize
        val dirPath = if (lastSlash >= 0) pathWithoutLegacySize.substring(0, lastSlash + 1) else "/"

        val dotIdx = fileName.lastIndexOf('.')
        val mediaId = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val extFormat = if (dotIdx > 0) fileName.substring(dotIdx + 1).lowercase() else null

        val rawFormat = (queryFormat ?: extFormat ?: "jpg").lowercase()
        val formatQuery = when (rawFormat) {
            "jpeg" -> "jpg"
            "png", "webp", "jpg" -> rawFormat
            else -> "jpg"
        }
        val imageFormat = when (formatQuery) {
            "png" -> ImageFormat.PNG
            "webp" -> ImageFormat.WEBP
            "jpg" -> ImageFormat.JPEG
            else -> ImageFormat.UNKNOWN
        }

        val isTwimgMedia = parsed.host.contains("pbs.twimg.com", ignoreCase = true) &&
            dirPath.contains("/media/", ignoreCase = true)

        if (!isTwimgMedia || mediaId.isBlank()) {
            return NormalizedImageUrls(
                preferredUrl = trimmed,
                fallbackUrls = emptyList(),
                format = imageFormat,
                formatQueryValue = formatQuery
            )
        }

        val scheme = parsed.protocol.name
        val host = parsed.host
        val basePath = "$scheme://$host$dirPath$mediaId"
        val origUrl = "$basePath?format=$formatQuery&name=orig"
        val fallback4k = "$basePath?format=$formatQuery&name=4096x4096"
        val fallbackLarge = "$basePath?format=$formatQuery&name=large"
        val fallbacks = listOf(fallback4k, fallbackLarge, trimmed)
            .filter { it.isNotBlank() && it != origUrl }
            .distinct()

        return NormalizedImageUrls(
            preferredUrl = origUrl,
            fallbackUrls = fallbacks,
            format = imageFormat,
            formatQueryValue = formatQuery
        )
    }

    /**
     * 解析 `https://cdn.syndication.twimg.com/tweet-result` JSON 响应。
     */
    fun parseSyndicationResponse(
        jsonText: String,
        tweetId: String,
        sourceUrl: String,
        qualityMode: QualityMode,
        credentialLevel: CredentialLevel,
        extractedAtEpochMs: Long,
        isDegraded: Boolean = false,
        degradeReason: String? = null
    ): MediaPost {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty() || trimmed == "{}" || trimmed == "null") {
            throw XRestrictedContentException(
                message = MSG_NEED_COOKIE_RESTRICTED,
                requiresAuthCookie = true
            )
        }
        val root = json.parseToJsonElement(trimmed).jsonObject
        val typeName = root.str("__typename")
        if (typeName == "TweetTombstone" || root.obj("tombstone") != null) {
            val tombstoneText = root.obj("tombstone")?.obj("text")?.str("text").orEmpty()
            val deleted = tombstoneText.contains("deleted", ignoreCase = true) ||
                tombstoneText.contains("suspended", ignoreCase = true) ||
                tombstoneText.contains("已删除")
            if (deleted) {
                throw XRestrictedContentException("该推文已被作者删除或账号已封禁", requiresAuthCookie = false)
            }
            throw XRestrictedContentException(MSG_NEED_COOKIE_RESTRICTED, requiresAuthCookie = true)
        }

        // 解包核心推文节点（兼容主推文与引用推文）
        val primaryItems = extractSyndicationMediaItems(root, qualityMode)
        val quotedObj = root.obj("quoted_tweet")
        val useQuoted = primaryItems.isEmpty() && quotedObj != null
        val targetTweet = if (useQuoted) quotedObj else root
        val resolvedItems = if (useQuoted) extractSyndicationMediaItems(targetTweet, qualityMode) else primaryItems

        if (resolvedItems.isEmpty()) {
            val isSensitive = root.bool("possibly_sensitive") == true
            if (isSensitive && credentialLevel == CredentialLevel.ANONYMOUS) {
                throw XRestrictedContentException(MSG_NEED_COOKIE_RESTRICTED, requiresAuthCookie = true)
            }
            throw IllegalStateException("该推文未包含可下载的图片、视频或 GIF 媒体")
        }

        val resolvedId = root.str("id_str") ?: tweetId
        val primaryAuthor = extractSyndicationAuthor(root)
        val quotedAuthorScreenName = if (useQuoted) extractSyndicationAuthor(targetTweet).id else null
        val title = cleanTweetText(
            rawText = if (useQuoted) {
                root.str("text").orEmpty().ifBlank { targetTweet.str("text").orEmpty() }
            } else {
                root.str("text").orEmpty()
            },
            fallbackId = resolvedId
        )

        return MediaPost(
            id = resolvedId,
            platform = Platform.X,
            sourceUrl = sourceUrl,
            title = title,
            author = primaryAuthor,
            coverUrl = resolvePostCover(resolvedItems),
            createdAtEpochSec = null,
            items = resolvedItems,
            backgroundMusic = null,
            metadata = ExtractionMetadata(
                isDegraded = isDegraded,
                degradeReason = degradeReason,
                credentialLevel = credentialLevel,
                extractedAtEpochMs = extractedAtEpochMs,
                isQuotedMedia = useQuoted,
                quotedAuthor = quotedAuthorScreenName
            )
        )
    }

    /**
     * 解析 X Web GraphQL (`TweetResultByRestId` / `TweetDetail`) JSON 响应。
     */
    fun parseGraphQlResponse(
        jsonText: String,
        tweetId: String,
        sourceUrl: String,
        qualityMode: QualityMode,
        credentialLevel: CredentialLevel,
        extractedAtEpochMs: Long
    ): MediaPost {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val dataObj = root.obj("data")

        // 如果 GraphQL 返回顶层 errors 且没有可用 data，抛出明确错误以便走双轨回退
        val rawResultNode = findGraphQlTweetResultNode(dataObj, tweetId)
            ?: run {
                val errMsg = root.arr("errors")?.firstOrNull()?.let {
                    it as? JsonObject
                }?.str("message")
                if (!errMsg.isNullOrBlank()) {
                    error("X GraphQL 返回错误：$errMsg")
                }
                if (credentialLevel == CredentialLevel.ANONYMOUS) {
                    throw XRestrictedContentException(MSG_NEED_COOKIE_RESTRICTED, requiresAuthCookie = true)
                }
                error("未在 X GraphQL 响应中找到推文节点（id=$tweetId）")
            }

        var tweetNode = unwrapTweetResult(rawResultNode, credentialLevel)
        // 若为转推（Retweet），自动解包 retweeted_status_result 原推文
        val retweetedResult = tweetNode.obj("legacy")?.obj("retweeted_status_result")?.obj("result")
            ?: tweetNode.obj("retweeted_status_result")?.obj("result")
        if (retweetedResult != null && extractGraphQlMediaArray(tweetNode).isEmpty()) {
            tweetNode = unwrapTweetResult(retweetedResult, credentialLevel)
        }

        val primaryItems = extractGraphQlMediaItems(tweetNode, qualityMode)
        val quotedResult = tweetNode.obj("quoted_status_result")?.obj("result")
            ?: tweetNode.obj("legacy")?.obj("quoted_status_result")?.obj("result")

        val useQuoted = primaryItems.isEmpty() && quotedResult != null
        val mediaSourceTweet = if (useQuoted) {
            unwrapTweetResult(quotedResult, credentialLevel)
        } else {
            tweetNode
        }
        val resolvedItems = if (useQuoted) {
            extractGraphQlMediaItems(mediaSourceTweet, qualityMode)
        } else {
            primaryItems
        }

        if (resolvedItems.isEmpty()) {
            val isSensitive = tweetNode.obj("legacy")?.bool("possibly_sensitive") == true
            if (isSensitive && credentialLevel == CredentialLevel.ANONYMOUS) {
                throw XRestrictedContentException(MSG_NEED_COOKIE_RESTRICTED, requiresAuthCookie = true)
            }
            throw IllegalStateException("该推文未包含可下载的图片、视频或 GIF 媒体")
        }

        val resolvedId = tweetNode.str("rest_id") ?: tweetId
        val primaryAuthor = extractGraphQlAuthor(tweetNode)
        val quotedAuthorScreenName = if (useQuoted) extractGraphQlAuthor(mediaSourceTweet).id else null
        val mainText = tweetNode.obj("legacy")?.str("full_text").orEmpty()
        val quotedText = if (useQuoted) mediaSourceTweet.obj("legacy")?.str("full_text").orEmpty() else ""
        val title = cleanTweetText(mainText.ifBlank { quotedText }, resolvedId)

        return MediaPost(
            id = resolvedId,
            platform = Platform.X,
            sourceUrl = sourceUrl,
            title = title,
            author = primaryAuthor,
            coverUrl = resolvePostCover(resolvedItems),
            createdAtEpochSec = null,
            items = resolvedItems,
            backgroundMusic = null,
            metadata = ExtractionMetadata(
                isDegraded = false,
                degradeReason = null,
                credentialLevel = credentialLevel,
                extractedAtEpochMs = extractedAtEpochMs,
                isQuotedMedia = useQuoted,
                quotedAuthor = quotedAuthorScreenName
            )
        )
    }

    private fun findGraphQlTweetResultNode(dataObj: JsonObject?, tweetId: String): JsonObject? {
        if (dataObj == null) return null
        // 1. TweetResultByRestId 路径：data.tweetResult.result
        dataObj.obj("tweetResult")?.obj("result")?.let { return it }

        // 2. TweetDetail 路径：data.threaded_conversation_with_injections_v2.instructions[].entries[]
        val instructions = dataObj
            .obj("threaded_conversation_with_injections_v2")
            ?.arr("instructions")
            ?: return null

        var firstCandidate: JsonObject? = null
        for (inst in instructions) {
            val entries = (inst as? JsonObject)?.arr("entries") ?: continue
            for (entry in entries) {
                val entryObj = entry as? JsonObject ?: continue
                val result = entryObj
                    .obj("content")
                    ?.obj("itemContent")
                    ?.obj("tweet_results")
                    ?.obj("result")
                if (result != null) {
                    if (firstCandidate == null) firstCandidate = result
                    val restId = result.str("rest_id")
                        ?: result.obj("tweet")?.str("rest_id")
                    if (restId == tweetId || entryObj.str("entryId")?.contains(tweetId) == true) {
                        return result
                    }
                }
            }
        }
        return firstCandidate
    }

    private fun unwrapTweetResult(node: JsonObject, credentialLevel: CredentialLevel): JsonObject {
        val typeName = node.str("__typename")
        return when (typeName) {
            "TweetWithVisibilityResults" -> {
                node.obj("tweet")
                    ?: throw XRestrictedContentException(MSG_NEED_COOKIE_RESTRICTED, requiresAuthCookie = true)
            }
            "TweetUnavailable", "TweetTombstone" -> {
                val reason = node.str("reason").orEmpty()
                when {
                    reason.equals("BounceDeleted", ignoreCase = true) ->
                        throw XRestrictedContentException("该推文已被删除", requiresAuthCookie = false)
                    reason.equals("Suspended", ignoreCase = true) ->
                        throw XRestrictedContentException("该推文所属账号已被封禁", requiresAuthCookie = false)
                    reason.equals("Protected", ignoreCase = true) ->
                        throw XRestrictedContentException(
                            "该推文来自受保护账号（私密推文），请导入已关注该账号的 X Cookie（含 auth_token 与 ct0）后重试",
                            requiresAuthCookie = true
                        )
                    reason.contains("Nsfw", ignoreCase = true) ||
                        reason.contains("Age", ignoreCase = true) ||
                        reason.contains("Login", ignoreCase = true) ||
                        credentialLevel == CredentialLevel.ANONYMOUS ->
                        throw XRestrictedContentException(MSG_NEED_COOKIE_RESTRICTED, requiresAuthCookie = true)
                    else ->
                        throw XRestrictedContentException(
                            "该推文当前不可访问（$reason），如为受限内容请配置有效 X Cookie 后重试",
                            requiresAuthCookie = true
                        )
                }
            }
            else -> {
                // 部分情况外层直接包了一层 tweet
                node.obj("tweet") ?: node
            }
        }
    }

    private fun extractGraphQlMediaArray(tweetObj: JsonObject): List<JsonObject> {
        val legacy = tweetObj.obj("legacy") ?: return emptyList()
        // 严格优先读取 extended_entities.media，防止 4 图推文只取到 entities.media 中的第 1 张
        val extended = legacy.obj("extended_entities")?.arr("media")
        val fallback = legacy.obj("entities")?.arr("media")
        val chosen = when {
            extended != null && extended.isNotEmpty() -> extended
            fallback != null && fallback.isNotEmpty() -> fallback
            else -> return emptyList()
        }
        return chosen.mapNotNull { it as? JsonObject }
    }

    private fun extractGraphQlMediaItems(
        tweetObj: JsonObject,
        qualityMode: QualityMode
    ): List<MediaItem> {
        val mediaNodes = extractGraphQlMediaArray(tweetObj)
        if (mediaNodes.isEmpty()) return emptyList()
        return mediaNodes.mapIndexedNotNull { idx, mediaObj ->
            parseSingleMediaObject(mediaObj, idx, qualityMode)
        }
    }

    private fun extractSyndicationMediaItems(
        tweetObj: JsonObject,
        qualityMode: QualityMode
    ): List<MediaItem> {
        val mediaDetails = tweetObj.arr("mediaDetails")
        if (mediaDetails != null && mediaDetails.isNotEmpty()) {
            val items = mediaDetails.mapIndexedNotNull { idx, el ->
                (el as? JsonObject)?.let { parseSingleMediaObject(it, idx, qualityMode) }
            }
            if (items.isNotEmpty()) return items
        }

        // 兜底：部分旧版 Syndication 响应使用 photos[] 或 video 对象
        val photos = tweetObj.arr("photos")
        if (photos != null && photos.isNotEmpty()) {
            val items = photos.mapIndexedNotNull { idx, el ->
                val p = el as? JsonObject ?: return@mapIndexedNotNull null
                val rawUrl = p.str("url") ?: return@mapIndexedNotNull null
                val norm = normalizeOrigImageUrl(rawUrl)
                val w = p.int("width") ?: 0
                val h = p.int("height") ?: 0
                MediaItem.StaticImageItem(
                    index = idx,
                    itemId = "x_photo_$idx",
                    image = ImageAsset(
                        width = w,
                        height = h,
                        preferredUrl = norm.preferredUrl,
                        fallbackUrls = norm.fallbackUrls,
                        detectedFormat = norm.format,
                        headers = emptyMap()
                    )
                )
            }
            if (items.isNotEmpty()) return items
        }

        val videoObj = tweetObj.obj("video")
        if (videoObj != null) {
            val variants = videoObj.arr("variants")
            val poster = videoObj.str("poster")
            val streams = parseSyndicationVideoVariants(variants, qualityMode)
            if (streams.isNotEmpty()) {
                return listOf(
                    MediaItem.VideoItem(
                        index = 0,
                        itemId = "x_video_0",
                        durationMs = videoObj.long("durationMs") ?: 0L,
                        coverUrl = poster,
                        streams = streams,
                        isAnimatedGif = false
                    )
                )
            }
        }
        return emptyList()
    }

    private fun parseSingleMediaObject(
        mediaObj: JsonObject,
        index: Int,
        qualityMode: QualityMode
    ): MediaItem? {
        val type = mediaObj.str("type")?.lowercase().orEmpty()
        val mediaId = mediaObj.str("id_str") ?: mediaObj.str("media_key") ?: "x_$index"
        val origWidth = mediaObj.obj("original_info")?.int("width")
            ?: mediaObj.obj("sizes")?.obj("large")?.int("w")
            ?: 0
        val origHeight = mediaObj.obj("original_info")?.int("height")
            ?: mediaObj.obj("sizes")?.obj("large")?.int("h")
            ?: 0

        return when (type) {
            "photo", "" -> {
                val rawUrl = mediaObj.str("media_url_https") ?: mediaObj.str("media_url") ?: return null
                val norm = normalizeOrigImageUrl(rawUrl)
                MediaItem.StaticImageItem(
                    index = index,
                    itemId = "${mediaId}_$index",
                    image = ImageAsset(
                        width = origWidth,
                        height = origHeight,
                        preferredUrl = norm.preferredUrl,
                        fallbackUrls = norm.fallbackUrls,
                        detectedFormat = norm.format,
                        headers = emptyMap()
                    )
                )
            }
            "video", "animated_gif" -> {
                val isGif = type == "animated_gif"
                val videoInfo = mediaObj.obj("video_info") ?: return null
                val durationMs = videoInfo.long("duration_millis") ?: 0L
                val variants = videoInfo.arr("variants")
                val streams = parseGraphQlVideoVariants(
                    variants = variants,
                    fallbackWidth = origWidth,
                    fallbackHeight = origHeight,
                    isAnimatedGif = isGif,
                    qualityMode = qualityMode
                )
                if (streams.isEmpty()) return null
                val coverRaw = mediaObj.str("media_url_https") ?: mediaObj.str("media_url")
                val coverNorm = coverRaw?.let { normalizeOrigImageUrl(it).preferredUrl }
                MediaItem.VideoItem(
                    index = index,
                    itemId = "${mediaId}_$index",
                    durationMs = durationMs,
                    coverUrl = coverNorm,
                    streams = streams,
                    isAnimatedGif = isGif
                )
            }
            else -> null
        }
    }

    internal fun parseGraphQlVideoVariants(
        variants: JsonArray?,
        fallbackWidth: Int,
        fallbackHeight: Int,
        isAnimatedGif: Boolean,
        qualityMode: QualityMode
    ): List<VideoStream> {
        if (variants == null || variants.isEmpty()) return emptyList()

        val mp4Streams = mutableListOf<VideoStream>()
        val hlsUrls = mutableListOf<String>()

        variants.forEachIndexed { idx, el ->
            val v = el as? JsonObject ?: return@forEachIndexed
            val contentType = v.str("content_type")?.lowercase().orEmpty()
            val url = v.str("url")?.trim().orEmpty()
            if (url.isEmpty()) return@forEachIndexed

            if (contentType == "application/x-mpegurl" || url.contains(".m3u8", ignoreCase = true)) {
                hlsUrls.add(url)
                return@forEachIndexed
            }

            if (contentType == "video/mp4" || url.contains(".mp4", ignoreCase = true)) {
                val bitrate = v.long("bitrate") ?: 0L
                val (w, h) = extractDimensionsFromUrl(url, fallbackWidth, fallbackHeight)
                val codec = when {
                    url.contains("hevc", ignoreCase = true) || url.contains("h265", ignoreCase = true) -> VideoCodec.HEVC
                    url.contains("av01", ignoreCase = true) || url.contains("av1", ignoreCase = true) -> VideoCodec.AV1
                    else -> VideoCodec.H264
                }
                val label = buildStreamLabel(w, h, bitrate, isAnimatedGif)
                mp4Streams.add(
                    VideoStream(
                        streamId = "x_${if (isAnimatedGif) "gif" else "mp4"}_${w}x${h}_${bitrate}_$idx",
                        label = label,
                        width = w,
                        height = h,
                        fps = 30,
                        bitrateBps = bitrate,
                        codec = codec,
                        sizeBytes = null,
                        videoUrls = listOf(url),
                        audioTrack = null,
                        hasEmbeddedAudio = !isAnimatedGif,
                        headers = emptyMap()
                    )
                )
            }
        }

        if (mp4Streams.isNotEmpty()) {
            return StreamSelector.selectCandidates(mp4Streams, qualityMode)
                .ifEmpty { mp4Streams.sortedByDescending { it.bitrateBps } }
        }

        // 无直连 MP4 时才用 m3u8 作为末位兜底信息（正常 X 推文至少会提供一条 MP4 variant）
        if (hlsUrls.isNotEmpty()) {
            return listOf(
                VideoStream(
                    streamId = "x_hls_fallback",
                    label = "HLS 流（暂无直连 MP4）",
                    width = fallbackWidth.coerceAtLeast(1),
                    height = fallbackHeight.coerceAtLeast(1),
                    fps = 30,
                    bitrateBps = 0L,
                    codec = VideoCodec.H264,
                    videoUrls = hlsUrls,
                    hasEmbeddedAudio = !isAnimatedGif,
                    headers = emptyMap()
                )
            )
        }
        return emptyList()
    }

    private fun parseSyndicationVideoVariants(
        variants: JsonArray?,
        qualityMode: QualityMode
    ): List<VideoStream> {
        if (variants == null || variants.isEmpty()) return emptyList()
        val mapped = JsonArray(
            variants.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val type = obj.str("type") ?: obj.str("content_type")
                val src = obj.str("src") ?: obj.str("url")
                if (src == null) return@mapNotNull null
                JsonObject(
                    buildMap {
                        put("url", kotlinx.serialization.json.JsonPrimitive(src))
                        if (type != null) put("content_type", kotlinx.serialization.json.JsonPrimitive(type))
                        obj.long("bitrate")?.let {
                            put("bitrate", kotlinx.serialization.json.JsonPrimitive(it))
                        }
                    }
                )
            }
        )
        return parseGraphQlVideoVariants(
            variants = mapped,
            fallbackWidth = 1280,
            fallbackHeight = 720,
            isAnimatedGif = false,
            qualityMode = qualityMode
        )
    }

    private fun extractDimensionsFromUrl(
        url: String,
        fallbackWidth: Int,
        fallbackHeight: Int
    ): Pair<Int, Int> {
        val match = VIDEO_DIMENSION_REGEX.find(url)
        if (match != null) {
            val w = match.groupValues[1].toIntOrNull() ?: 0
            val h = match.groupValues[2].toIntOrNull() ?: 0
            if (w > 0 && h > 0) return w to h
        }
        return (if (fallbackWidth > 0) fallbackWidth else 1280) to (if (fallbackHeight > 0) fallbackHeight else 720)
    }

    private fun buildStreamLabel(
        width: Int,
        height: Int,
        bitrateBps: Long,
        isAnimatedGif: Boolean
    ): String {
        if (isAnimatedGif) return "GIF · 原画 MP4"
        val shortEdge = minOf(width, height)
        val longEdge = maxOf(width, height)
        val tier = when {
            longEdge >= 3840 || shortEdge >= 2160 -> "4K"
            longEdge >= 2560 || shortEdge >= 1440 -> "2K"
            shortEdge >= 1080 || longEdge >= 1920 -> "1080P"
            shortEdge >= 720 || longEdge >= 1280 -> "720P"
            shortEdge >= 480 -> "480P"
            shortEdge > 0 -> "${shortEdge}P"
            else -> "原画"
        }
        val kbps = bitrateBps / 1000L
        return if (kbps > 0L) "$tier · ${kbps}kbps" else tier
    }

    private fun extractGraphQlAuthor(tweetObj: JsonObject): AuthorInfo {
        val userResult = tweetObj.obj("core")?.obj("user_results")?.obj("result")
        val legacyUser = userResult?.obj("legacy")
        val coreUser = userResult?.obj("core")
        val screenName = legacyUser?.str("screen_name") ?: coreUser?.str("screen_name") ?: "x_user"
        val displayName = legacyUser?.str("name") ?: coreUser?.str("name") ?: screenName
        val avatar = legacyUser?.str("profile_image_url_https")
            ?: userResult?.obj("avatar")?.str("image_url")
        return AuthorInfo(
            id = screenName,
            nickname = displayName,
            avatarUrl = avatar
        )
    }

    private fun extractSyndicationAuthor(tweetObj: JsonObject): AuthorInfo {
        val user = tweetObj.obj("user")
        val screenName = user?.str("screen_name") ?: "x_user"
        val displayName = user?.str("name") ?: screenName
        val avatar = user?.str("profile_image_url_https")
        return AuthorInfo(
            id = screenName,
            nickname = displayName,
            avatarUrl = avatar
        )
    }

    private fun resolvePostCover(items: List<MediaItem>): String? = when (val first = items.firstOrNull()) {
        is MediaItem.StaticImageItem -> first.image.preferredUrl
        is MediaItem.LivePhotoItem -> first.image.preferredUrl
        is MediaItem.VideoItem -> first.coverUrl
        null -> null
    }

    private fun cleanTweetText(rawText: String, fallbackId: String): String {
        val noShortLink = rawText.replace(Regex("""https?://t\.co/\S+"""), "").trim()
        return noShortLink.ifBlank { "X 推文 $fallbackId" }
    }

    private fun JsonObject.obj(key: String): JsonObject? =
        (this[key] as? JsonObject)

    private fun JsonObject.arr(key: String): JsonArray? =
        (this[key] as? JsonArray)

    private fun JsonObject.str(key: String): String? =
        (this[key]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() })?.takeIf { it != "null" }

    private fun JsonObject.int(key: String): Int? =
        this[key]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }

    private fun JsonObject.long(key: String): Long? =
        this[key]?.let { runCatching { it.jsonPrimitive.longOrNull }.getOrNull() }

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.let { runCatching { it.jsonPrimitive.booleanOrNull }.getOrNull() }
}
