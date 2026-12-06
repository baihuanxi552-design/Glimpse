package io.glimpse.core.model

import kotlinx.serialization.Serializable

/**
 * 支持的社交内容平台枚举。
 */
@Serializable
enum class Platform {
    DOUYIN,
    BILIBILI,
    X,
    XIAOHONGSHU
}

/**
 * 视频编码格式。
 */
@Serializable
enum class VideoCodec {
    H264,
    HEVC,
    BYTEVC1,
    AV1,
    UNKNOWN
}

/**
 * 图片原始或目标封装格式。
 */
@Serializable
enum class ImageFormat {
    JPEG,
    WEBP,
    HEIC,
    PNG,
    UNKNOWN
}

/**
 * 当前解析所使用账号凭证级别。
 */
@Serializable
enum class CredentialLevel {
    /** 仅匿名访客凭证（如匿名 ttwid），可能受限于 1080P 或触发部分风控 */
    ANONYMOUS,
    /** 已导入登录态 Cookie，可解锁平台允许的最高 4K / 会员流 */
    LOGGED_IN
}

/**
 * 画质与编码偏好模式。
 */
@Serializable
enum class QualityMode {
    /** 绝对最高画质：优先 H.265/ByteVC1 4K -> 2K -> 1080P，60fps > 码率 */
    ABSOLUTE_BEST,
    /** 高兼容模式：优先 H.264 最高档（无 H.264 时回退并提示） */
    HIGH_COMPAT
}

/**
 * 实况图（Live Photo）导出模式。
 */
@Serializable
enum class LivePhotoExportMode {
    /** 默认：Google Motion Photo + Legacy MicroVideo 双标准单文件 .jpg（相册原生播放有声） */
    MOTION_PHOTO_JPG,
    /** 原始静态图 + 同名 .mp4 分离保存 */
    SEPARATE_FILES,
    /** 可选扩展：高画质 GIF / 动态 WebP */
    ANIMATED_GIF_WEBP
}

/**
 * 动图（如 X `animated_gif` 表情包）导出封装格式。
 */
@Serializable
enum class GifExportFormat(val label: String, val shortLabel: String) {
    /** 默认：转为标准 GIF89a 动图（.gif 表情包，兼容微信/QQ/浏览器直接发送） */
    GIF("动态 GIF（.gif 表情包，推荐）", ".gif 表情包"),
    /** 高画质小体积动态 WebP（.webp） */
    WEBP("动态 WebP（.webp 高画质）", ".webp 动图"),
    /** 保留原始无损循环 MP4 视频流（.mp4） */
    MP4("原始无损 MP4（.mp4 零转码）", ".mp4 原流"),
    /** 同时保存动态 .gif 与原始 .mp4 双份文件 */
    BOTH_GIF_AND_MP4("同时保存 GIF + MP4 双份", "GIF + MP4")
}

/**
 * 作品级解析元信息（用于 UI 展示降级提醒与凭证状态）。
 */
@Serializable
data class ExtractionMetadata(
    val isDegraded: Boolean = false,
    val degradeReason: String? = null,
    val credentialLevel: CredentialLevel = CredentialLevel.ANONYMOUS,
    val extractedAtEpochMs: Long,
    val isQuotedMedia: Boolean = false,
    val quotedAuthor: String? = null
)

/**
 * 作者基础信息。
 */
@Serializable
data class AuthorInfo(
    val id: String,
    val nickname: String,
    val avatarUrl: String? = null
)

/**
 * 统一作品领域模型。
 * 支持普通视频、纯图集、实况图以及图文混排，并独立挂载全局背景音乐（BGM）。
 */
@Serializable
data class MediaPost(
    val id: String,
    val platform: Platform,
    val sourceUrl: String,
    val title: String,
    val author: AuthorInfo,
    val coverUrl: String? = null,
    val createdAtEpochSec: Long? = null,
    val items: List<MediaItem>,
    val backgroundMusic: AudioTrack? = null,
    val metadata: ExtractionMetadata
)

/**
 * 单项媒体密封接口：彻底隔离普通视频、纯静态图、单项实况图（自带视频与原声）。
 */
@Serializable
sealed interface MediaItem {
    val index: Int
    val itemId: String

    /** 普通视频作品（或无声循环动图 MP4） */
    @Serializable
    data class VideoItem(
        override val index: Int,
        override val itemId: String,
        val durationMs: Long,
        val coverUrl: String? = null,
        val streams: List<VideoStream>,
        val isAnimatedGif: Boolean = false
    ) : MediaItem

    /** 纯静态原图项 */
    @Serializable
    data class StaticImageItem(
        override val index: Int,
        override val itemId: String,
        val image: ImageAsset
    ) : MediaItem

    /** 单项实况照片（Live Photo）：自带高清静态原图与配套短视频流（含原声） */
    @Serializable
    data class LivePhotoItem(
        override val index: Int,
        override val itemId: String,
        val image: ImageAsset,
        val motionVideoStreams: List<VideoStream>,
        val presentationTimestampUs: Long = 0L
    ) : MediaItem
}

/**
 * 高清图片资产（记录原始格式与清洗后的最高清候选链）。
 */
@Serializable
data class ImageAsset(
    val width: Int,
    val height: Int,
    val preferredUrl: String,
    val fallbackUrls: List<String> = emptyList(),
    val detectedFormat: ImageFormat = ImageFormat.UNKNOWN,
    val headers: Map<String, String> = emptyMap()
)

/**
 * 视频流档位模型（兼容单文件流与二期 B 站 DASH 分离流）。
 */
@Serializable
data class VideoStream(
    val streamId: String,
    val label: String,
    val width: Int,
    val height: Int,
    val fps: Int = 30,
    val bitrateBps: Long = 0L,
    val codec: VideoCodec = VideoCodec.UNKNOWN,
    val sizeBytes: Long? = null,
    val videoUrls: List<String>,
    val audioTrack: AudioTrack? = null,
    val hasEmbeddedAudio: Boolean = true,
    val headers: Map<String, String> = emptyMap()
) {
    val is4K: Boolean get() = maxOf(width, height) >= 3840 || minOf(width, height) >= 2160
    val is2K: Boolean get() = !is4K && (maxOf(width, height) >= 2560 || minOf(width, height) >= 1440)
    val isHighFps: Boolean get() = fps >= 50
}

/**
 * 独立音轨模型（用于作品全局 BGM 或 DASH 分离音轨）。
 */
@Serializable
data class AudioTrack(
    val id: String,
    val title: String? = null,
    val author: String? = null,
    val urls: List<String>,
    val bitrateBps: Long = 0L,
    val codec: String = "aac",
    val sizeBytes: Long? = null,
    val headers: Map<String, String> = emptyMap()
)

/**
 * 双端落盘后统一媒体定位标识，兼容 Android 分区存储与 Windows 本地路径。
 */
@Serializable
sealed interface StoredMediaLocation {
    /** Android MediaStore 返回的 content:// URI */
    @Serializable
    data class ContentUri(val uri: String) : StoredMediaLocation

    /** Windows 桌面端完整物理文件路径 */
    @Serializable
    data class FilePath(val path: String) : StoredMediaLocation
}

/**
 * 视频流择优排序器（分辨率短边 > 长边 > 帧率 > 码率 > 体积）。
 */
object StreamSelector {
    fun selectCandidates(
        streams: List<VideoStream>,
        qualityMode: QualityMode
    ): List<VideoStream> {
        val valid = streams.filter { it.width > 0 && it.height > 0 && it.videoUrls.isNotEmpty() }
        if (valid.isEmpty()) return emptyList()

        val pool = if (qualityMode == QualityMode.HIGH_COMPAT) {
            valid.filter { it.codec == VideoCodec.H264 }.ifEmpty { valid }
        } else {
            valid
        }

        return pool.sortedWith(
            compareByDescending<VideoStream> { minOf(it.width, it.height) }
                .thenByDescending { maxOf(it.width, it.height) }
                .thenByDescending { it.fps }
                .thenByDescending { it.bitrateBps }
                .thenByDescending { it.sizeBytes ?: 0L }
        )
    }
}
