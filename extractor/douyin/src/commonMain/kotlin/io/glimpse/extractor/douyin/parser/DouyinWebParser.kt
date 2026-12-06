package io.glimpse.extractor.douyin.parser

import io.glimpse.core.model.AudioTrack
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 抖音 Web 端 `/aweme/v1/web/aweme/detail/` JSON 解析器。
 * 同时供移动端降级解析器复用核心字段提取逻辑，保证双通道数据模型一致。
 */
object DouyinWebParser {
    private val DEFAULT_MEDIA_HEADERS = mapOf(
        "User-Agent" to GlimpseHttpClient.DEFAULT_WEB_USER_AGENT,
        "Referer" to "https://www.douyin.com/"
    )

    fun parseWebDetailResponse(
        rawJson: String,
        sourceUrl: String,
        qualityMode: QualityMode,
        credentialLevel: CredentialLevel,
        extractedAtEpochMs: Long
    ): Result<MediaPost> = runCatching {
        val root = GlimpseHttpClient.sharedJson.parseToJsonElement(rawJson).jsonObject
        val awemeDetail = root["aweme_detail"]?.asObjectOrNull()
            ?: error("Web 接口未返回 aweme_detail（可能触发风控或需要有效 Cookie）")

        parseAwemeObject(
            aweme = awemeDetail,
            sourceUrl = sourceUrl,
            qualityMode = qualityMode,
            metadata = ExtractionMetadata(
                isDegraded = false,
                degradeReason = null,
                credentialLevel = credentialLevel,
                extractedAtEpochMs = extractedAtEpochMs
            )
        )
    }

    internal fun parseAwemeObject(
        aweme: JsonObject,
        sourceUrl: String,
        qualityMode: QualityMode,
        metadata: ExtractionMetadata
    ): MediaPost {
        val awemeId = aweme.str("aweme_id") ?: error("缺少 aweme_id 字段")
        val title = aweme.str("desc").orEmpty().trim().ifEmpty { "抖音作品_$awemeId" }
        val createTime = aweme.long("create_time")

        val authorObj = aweme["author"]?.asObjectOrNull()
        val author = AuthorInfo(
            id = authorObj?.str("uid") ?: authorObj?.str("sec_uid") ?: "unknown",
            nickname = authorObj?.str("nickname")?.takeIf { it.isNotBlank() } ?: "未知作者",
            avatarUrl = authorObj?.obj("avatar_thumb")?.firstUrl()
                ?: authorObj?.obj("avatar_medium")?.firstUrl()
        )

        val rawImages = aweme["images"]?.asArrayOrNull()
            ?: aweme.obj("image_post_info")?.get("images")?.asArrayOrNull()
        val awemeType = aweme.int("aweme_type") ?: 0
        val isGalleryOrLive = !rawImages.isNullOrEmpty() || awemeType == 68

        val items: List<MediaItem> = if (isGalleryOrLive && !rawImages.isNullOrEmpty()) {
            parseGalleryAndLiveItems(awemeId, rawImages, qualityMode)
        } else {
            val videoObj = aweme["video"]?.asObjectOrNull()
                ?: error("该作品既不包含图文列表也缺少 video 结构")
            val streams = parseVideoStreams(videoObj, qualityMode)
            if (streams.isEmpty()) error("未从 video 中提取到有效视频流地址")
            val coverUrl = videoObj.obj("origin_cover")?.firstUrl()
                ?: videoObj.obj("cover")?.firstUrl()
            listOf(
                MediaItem.VideoItem(
                    index = 0,
                    itemId = "${awemeId}_video_0",
                    durationMs = videoObj.long("duration") ?: 0L,
                    coverUrl = coverUrl,
                    streams = streams
                )
            )
        }

        val backgroundMusic = parseBackgroundMusic(aweme["music"]?.asObjectOrNull())
        val coverUrl = when (val first = items.firstOrNull()) {
            is MediaItem.VideoItem -> first.coverUrl
            is MediaItem.StaticImageItem -> first.image.preferredUrl
            is MediaItem.LivePhotoItem -> first.image.preferredUrl
            null -> null
        } ?: aweme.obj("video")?.obj("cover")?.firstUrl()

        return MediaPost(
            id = awemeId,
            platform = Platform.DOUYIN,
            sourceUrl = sourceUrl,
            title = title,
            author = author,
            coverUrl = coverUrl,
            createdAtEpochSec = createTime,
            items = items,
            backgroundMusic = backgroundMusic,
            metadata = metadata
        )
    }

    private fun parseGalleryAndLiveItems(
        awemeId: String,
        imagesArray: JsonArray,
        qualityMode: QualityMode
    ): List<MediaItem> {
        return imagesArray.mapIndexedNotNull { idx, elem ->
            val imgObj = elem.asObjectOrNull() ?: return@mapIndexedNotNull null
            val imageAsset = parseImageAsset(imgObj) ?: return@mapIndexedNotNull null

            // 核心判据：当且仅当 images[i].video 存在有效播放流时，判定为实况照片（LivePhotoItem）
            val embeddedVideo = imgObj["video"]?.asObjectOrNull()
            val liveStreams = if (embeddedVideo != null) {
                parseVideoStreams(embeddedVideo, qualityMode)
            } else {
                emptyList()
            }

            if (liveStreams.isNotEmpty()) {
                MediaItem.LivePhotoItem(
                    index = idx,
                    itemId = "${awemeId}_live_$idx",
                    image = imageAsset,
                    motionVideoStreams = liveStreams,
                    presentationTimestampUs = 0L
                )
            } else {
                MediaItem.StaticImageItem(
                    index = idx,
                    itemId = "${awemeId}_img_$idx",
                    image = imageAsset
                )
            }
        }
    }

    internal fun parseImageAsset(imgObj: JsonObject): ImageAsset? {
        val rawUrls = imgObj.strList("url_list")
        if (rawUrls.isEmpty()) return null

        val uri = imgObj.str("uri")
        val cleanedCandidates = prioritizeOriginalJpegUrls(rawUrls, uri)
        val preferred = cleanedCandidates.firstOrNull() ?: rawUrls.first()
        val fallbacks = cleanedCandidates.drop(1)

        return ImageAsset(
            width = imgObj.int("width") ?: 0,
            height = imgObj.int("height") ?: 0,
            preferredUrl = preferred,
            fallbackUrls = fallbacks,
            detectedFormat = detectImageFormat(preferred),
            headers = DEFAULT_MEDIA_HEADERS
        )
    }

    /**
     * 清洗与排序图片 URL：
     * 1. 优先保留本身即为 `.jpeg`/`.jpg` 且不含 `~tplv-` 压缩模板的原始 URL；
     * 2. 若原始 URL 含 CDN 鉴权签名（x-signature / x-expires / lk3s），严禁剥离签名拼接无参 URL；
     * 3. 仅在无签名串时，才基于 `uri` 拼接无压缩 `.jpeg` 候选；
     * 4. 保留全部原始候选作为自动回退链，确保图文、封面与实况图预览不裂图。
     */
    internal fun prioritizeOriginalJpegUrls(rawUrls: List<String>, uri: String?): List<String> {
        val ordered = LinkedHashSet<String>()
        val hasSignedUrls = rawUrls.any {
            it.contains("x-signature=", ignoreCase = true) ||
                it.contains("x-expires=", ignoreCase = true) ||
                it.contains("lk3s=", ignoreCase = true)
        }

        // 1. 原本就是干净无模板的 jpeg/jpg 直链优先
        rawUrls.filter { url ->
            !url.contains("~tplv-", ignoreCase = true) && isJpegPath(url)
        }.forEach { ordered.add(it) }

        // 2. 原本就是 jpeg/jpg 的原始 URL（完整保留签名）
        rawUrls.filter { url -> isJpegPath(url) }
            .forEach { ordered.add(it) }

        // 3. 仅在无 CDN 签名校验时构造去模板 .jpeg 候选，防止命中 403
        if (!hasSignedUrls && !uri.isNullOrBlank()) {
            val cleanUri = uri.trimStart('/')
            val firstHost = rawUrls.firstNotNullOfOrNull { extractSchemeAndHost(it) }
            if (firstHost != null) {
                ordered.add("$firstHost/$cleanUri.jpeg")
            }
        }

        // 4. 其余不含压缩模板的直链
        rawUrls.filter { !it.contains("~tplv-", ignoreCase = true) }
            .forEach { ordered.add(it) }

        // 5. 原始顺序兜底（含 ~tplv- 与签名参数的可用直链）
        rawUrls.forEach { ordered.add(it) }

        return ordered.toList()
    }

    internal fun parseVideoStreams(
        videoObj: JsonObject,
        qualityMode: QualityMode
    ): List<VideoStream> {
        val collected = mutableListOf<VideoStream>()
        val bitRateArr = videoObj["bit_rate"]?.asArrayOrNull()

        if (!bitRateArr.isNullOrEmpty()) {
            for (elem in bitRateArr) {
                val brObj = elem.asObjectOrNull() ?: continue
                val playAddr = brObj["play_addr"]?.asObjectOrNull() ?: continue
                val urls = playAddr.strList("url_list")
                if (urls.isEmpty()) continue

                val width = playAddr.int("width") ?: videoObj.int("width") ?: 0
                val height = playAddr.int("height") ?: videoObj.int("height") ?: 0
                if (width <= 0 || height <= 0) continue

                val gearName = brObj.str("gear_name").orEmpty().ifEmpty { "${minOf(width, height)}p" }
                val fps = brObj.int("FPS") ?: brObj.int("fps") ?: 30
                val bitrate = brObj.long("bit_rate") ?: 0L
                val dataSize = playAddr.long("data_size")
                val codec = resolveCodec(
                    isBytevc1 = brObj.int("is_bytevc1") ?: 0,
                    isH265 = brObj.int("is_h265") ?: 0,
                    gearName = gearName
                )

                collected.add(
                    VideoStream(
                        streamId = gearName,
                        label = buildStreamLabel(width, height, fps, codec),
                        width = width,
                        height = height,
                        fps = fps,
                        bitrateBps = bitrate,
                        codec = codec,
                        sizeBytes = dataSize,
                        videoUrls = urls,
                        hasEmbeddedAudio = true,
                        headers = DEFAULT_MEDIA_HEADERS
                    )
                )
            }
        }

        // 当 bit_rate 缺失或未解析出有效流时，自动兜底到 video.play_addr / play_addr_h264
        if (collected.isEmpty()) {
            val fallbackPairs = listOfNotNull(
                videoObj["play_addr"]?.asObjectOrNull()?.let { "play_addr" to it },
                videoObj["play_addr_h264"]?.asObjectOrNull()?.let { "play_addr_h264" to it }
            )
            for ((tag, addr) in fallbackPairs) {
                val urls = addr.strList("url_list")
                if (urls.isEmpty()) continue
                val width = addr.int("width") ?: videoObj.int("width") ?: 1080
                val height = addr.int("height") ?: videoObj.int("height") ?: 1920
                val codec = if (tag == "play_addr_h264") VideoCodec.H264 else VideoCodec.UNKNOWN
                collected.add(
                    VideoStream(
                        streamId = tag,
                        label = buildStreamLabel(width, height, 30, codec),
                        width = width,
                        height = height,
                        fps = 30,
                        bitrateBps = 0L,
                        codec = codec,
                        sizeBytes = addr.long("data_size"),
                        videoUrls = urls.map { sanitizeNoWatermarkPlayUrl(it) },
                        hasEmbeddedAudio = true,
                        headers = DEFAULT_MEDIA_HEADERS
                    )
                )
            }
        }

        return StreamSelector.selectCandidates(collected, qualityMode)
    }

    private fun parseBackgroundMusic(musicObj: JsonObject?): AudioTrack? {
        if (musicObj == null) return null
        val playUrl = musicObj["play_url"]?.asObjectOrNull() ?: return null
        val urls = playUrl.strList("url_list")
        if (urls.isEmpty()) return null

        val id = musicObj.str("id_str")
            ?: musicObj.long("id")?.toString()
            ?: playUrl.str("uri")
            ?: "bgm"

        return AudioTrack(
            id = id,
            title = musicObj.str("title"),
            author = musicObj.str("author"),
            urls = urls,
            codec = if (urls.first().contains(".mp3", ignoreCase = true)) "mp3" else "aac",
            headers = DEFAULT_MEDIA_HEADERS
        )
    }

    private fun resolveCodec(isBytevc1: Int, isH265: Int, gearName: String): VideoCodec = when {
        isBytevc1 == 1 -> VideoCodec.BYTEVC1
        isH265 == 1 || gearName.contains("h265", ignoreCase = true) || gearName.contains("bytevc1", ignoreCase = true) ->
            VideoCodec.HEVC
        else -> VideoCodec.H264
    }

    private fun buildStreamLabel(width: Int, height: Int, fps: Int, codec: VideoCodec): String {
        val shortEdge = minOf(width, height)
        val longEdge = maxOf(width, height)
        val resTag = when {
            shortEdge >= 2160 || longEdge >= 3840 -> "4K"
            shortEdge >= 1440 || longEdge >= 2560 -> "2K"
            shortEdge >= 1080 -> "1080P"
            shortEdge >= 720 -> "720P"
            else -> "${shortEdge}P"
        }
        val codecTag = when (codec) {
            VideoCodec.H264 -> "H.264"
            VideoCodec.HEVC -> "HEVC"
            VideoCodec.BYTEVC1 -> "ByteVC1"
            VideoCodec.AV1 -> "AV1"
            VideoCodec.UNKNOWN -> "MP4"
        }
        return if (fps >= 50) "$resTag · ${fps}FPS · $codecTag" else "$resTag · $codecTag"
    }

    private fun sanitizeNoWatermarkPlayUrl(url: String): String =
        url.replace("/playwm/", "/play/")

    private fun isJpegPath(url: String): Boolean {
        val pathOnly = url.substringBefore('?').lowercase()
        return pathOnly.endsWith(".jpeg") || pathOnly.endsWith(".jpg")
    }

    private fun detectImageFormat(url: String): ImageFormat {
        val lower = url.substringBefore('?').lowercase()
        return when {
            lower.endsWith(".jpeg") || lower.endsWith(".jpg") -> ImageFormat.JPEG
            lower.endsWith(".webp") -> ImageFormat.WEBP
            lower.endsWith(".heic") || lower.endsWith(".heif") -> ImageFormat.HEIC
            lower.endsWith(".png") -> ImageFormat.PNG
            else -> ImageFormat.UNKNOWN
        }
    }

    private fun extractSchemeAndHost(url: String): String? {
        val idx = url.indexOf("://")
        if (idx < 0) return null
        val slash = url.indexOf('/', startIndex = idx + 3)
        return if (slash > 0) url.substring(0, slash) else url
    }
}

private fun JsonElement.asObjectOrNull(): JsonObject? = this as? JsonObject
private fun JsonElement.asArrayOrNull(): JsonArray? = this as? JsonArray
private fun JsonObject.obj(key: String): JsonObject? = this[key]?.asObjectOrNull()
private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull

private fun JsonObject.strList(key: String): List<String> =
    (this[key] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() } }
        .orEmpty()

private fun JsonObject.firstUrl(): String? = strList("url_list").firstOrNull()
