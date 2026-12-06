package io.glimpse.app.feature.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.glimpse.app.di.AppContainer
import io.glimpse.app.ui.GlimpseAsyncImage
import io.glimpse.app.ui.GlimpseMotion
import io.glimpse.app.ui.LocalGlimpseBackdrop
import io.glimpse.app.ui.LocalGlimpseSnackbarHostState
import io.glimpse.app.ui.component.BadgeTone
import io.glimpse.app.ui.component.MediaBadge
import io.glimpse.app.ui.component.formatBytes
import io.glimpse.core.database.AppSettings
import io.glimpse.core.database.DownloadHistoryEntry
import io.glimpse.core.model.CredentialLevel
import io.glimpse.core.model.GifExportFormat
import io.glimpse.core.model.LivePhotoExportMode
import io.glimpse.core.model.MediaItem
import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.Platform
import io.glimpse.core.model.VideoCodec
import io.glimpse.core.model.VideoStream
import io.glimpse.extractor.api.ExtractContext
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.anim.DecelerateEasing
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.glass.glassPress
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * 待入队下载动作抽象（用于命中历史去重后确认或强制重试）。
 */
sealed interface PendingDownloadAction {
    val dedupKey: String
    val existingEntry: DownloadHistoryEntry
}

data class PendingSingleVideoAction(
    override val dedupKey: String,
    override val existingEntry: DownloadHistoryEntry,
    val post: MediaPost,
    val item: MediaItem.VideoItem,
    val stream: VideoStream,
    val gifExportFormatOverride: GifExportFormat? = null
) : PendingDownloadAction

@Composable
fun HomeScreen(
    container: AppContainer,
    isWideScreen: Boolean,
    initialInputText: String? = null,
    externalPasteRequests: SharedFlow<String>? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onTextFieldFocusChanged: (Boolean) -> Unit = {},
    onNavigateToSettings: () -> Unit,
    onNavigateToDownloads: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = LocalGlimpseSnackbarHostState.current
    val settings by container.settingsRepository.settings.collectAsState(initial = AppSettings())
    val scrollState = rememberScrollState()
    var inputText by remember(initialInputText) { mutableStateOf(initialInputText.orEmpty()) }
    var isExtracting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var parsedPost by remember { mutableStateOf<MediaPost?>(null) }
    var feedbackBanner by remember { mutableStateOf<String?>(null) }

    fun triggerExtract(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) {
            errorMessage = "请先粘贴抖音或 X（Twitter）分享口令 / 作品链接"
            return
        }
        val extractor = container.extractorRegistry.resolve(cleaned)
        if (extractor == null) {
            errorMessage = "暂未匹配到支持的平台链接（当前支持抖音分享口令/短链与 X / Twitter 推文链接）"
            return
        }
        scope.launch {
            isExtracting = true
            errorMessage = null
            feedbackBanner = null
            val savedCookie = container.credentialStore.getCookie(extractor.platform)
            val result = extractor.extract(
                rawInput = cleaned,
                context = ExtractContext(
                    qualityMode = settings.qualityMode,
                    cookie = savedCookie
                )
            )
            isExtracting = false
            result.onSuccess { post ->
                parsedPost = post
            }.onFailure { err ->
                errorMessage = "解析失败：${err.message ?: "请检查网络或配置 Cookie 后重试"}"
            }
        }
    }

    LaunchedEffect(initialInputText) {
        if (!initialInputText.isNullOrBlank()) {
            inputText = initialInputText
            triggerExtract(initialInputText)
        }
    }

    LaunchedEffect(externalPasteRequests) {
        externalPasteRequests?.collect { pasted ->
            if (pasted.isNotBlank()) {
                inputText = pasted
                triggerExtract(pasted)
            }
        }
    }

    var lastErrorText by remember { mutableStateOf("") }
    errorMessage?.let { lastErrorText = it }
    var lastFeedbackText by remember { mutableStateOf("") }
    feedbackBanner?.let { lastFeedbackText = it }

    LaunchedEffect(feedbackBanner) {
        val msg = feedbackBanner ?: return@LaunchedEffect
        snackbarHostState?.showSnackbar(message = msg)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .verticalScroll(scrollState)
            .padding(
                top = contentPadding.calculateTopPadding() + 14.dp,
                bottom = contentPadding.calculateBottomPadding() + 16.dp
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val inputCard: @Composable () -> Unit = {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .animateContentSize(animationSpec = GlimpseMotion.layoutSpring()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "作品链接解析",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    GlassTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        label = "粘贴抖音口令或 X（Twitter）推文链接",
                        useLabelAsPlaceholder = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onTextFieldFocusChanged(it.isFocused) }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            text = "粘贴剪贴板",
                            onClick = {
                                val clip = container.platformBridge.readClipboardText()
                                if (!clip.isNullOrBlank()) {
                                    inputText = clip
                                    triggerExtract(clip)
                                } else {
                                    errorMessage = "剪贴板中没有文本内容"
                                }
                            }
                        )
                        AnimatedVisibility(
                            visible = inputText.isNotEmpty(),
                            enter = GlimpseMotion.chipEnter(),
                            exit = GlimpseMotion.chipExit()
                        ) {
                            TextButton(
                                text = "清空",
                                onClick = {
                                    inputText = ""
                                    errorMessage = null
                                }
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(
                            text = if (isExtracting) "解析中..." else "立即解析",
                            enabled = !isExtracting,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { triggerExtract(inputText) }
                        )
                    }

                    AnimatedVisibility(
                        visible = isExtracting,
                        enter = GlimpseMotion.panelEnter(),
                        exit = GlimpseMotion.panelExit()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            InfiniteProgressIndicator()
                            Text(
                                text = "正在追踪重定向并拉取原画质媒体流...",
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = errorMessage != null,
                        enter = GlimpseMotion.panelEnter(),
                        exit = GlimpseMotion.panelExit()
                    ) {
                        val msg = lastErrorText
                        val needsCookieHint = msg.contains("Cookie", ignoreCase = true) ||
                            msg.contains("UIFID", ignoreCase = true) ||
                            msg.contains("auth_token", ignoreCase = true) ||
                            msg.contains("敏感") ||
                            msg.contains("受限") ||
                            msg.contains("风控")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFFEF4444).copy(alpha = 0.12f))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = msg,
                                fontSize = 13.sp,
                                color = Color(0xFFDC2626),
                                modifier = Modifier.weight(1f)
                            )
                            if (needsCookieHint) {
                                TextButton(
                                    text = "去配置 Cookie",
                                    onClick = onNavigateToSettings
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = feedbackBanner != null,
                        enter = GlimpseMotion.panelEnter(),
                        exit = GlimpseMotion.panelExit()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = lastFeedbackText,
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                text = "查看队列",
                                onClick = onNavigateToDownloads
                            )
                        }
                    }
                }
            }
        }

        val post = parsedPost
        AnimatedContent(
            targetState = isWideScreen to post,
            transitionSpec = {
                (fadeIn(tween(240, easing = DecelerateEasing())) + scaleIn(
                    animationSpec = GlimpseMotion.quickSpring(),
                    initialScale = 0.98f
                )).togetherWith(fadeOut(tween(150)))
            },
            label = "home_result_layout"
        ) { (wide, currentPost) ->
            if (wide && currentPost != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(
                        modifier = Modifier.weight(0.44f),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        inputCard()
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text("桌面快捷提示", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(
                                    text = "• 未聚焦输入框时按 Ctrl+V 可直接粘贴解析\n• 支持将链接文本直接拖入当前窗口\n• 当前画质策略：${settings.qualityMode.name}",
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                        }
                    }
                    Box(modifier = Modifier.weight(0.56f)) {
                        PostPreviewCard(
                            post = currentPost,
                            settings = settings,
                            container = container,
                            onNavigateToSettings = onNavigateToSettings,
                            onEnqueuedFeedback = { feedbackBanner = it }
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    inputCard()
                    AnimatedVisibility(
                        visible = currentPost != null,
                        enter = GlimpseMotion.panelEnter(),
                        exit = GlimpseMotion.panelExit()
                    ) {
                        currentPost?.let { resolved ->
                            PostPreviewCard(
                                post = resolved,
                                settings = settings,
                                container = container,
                                onNavigateToSettings = onNavigateToSettings,
                                onEnqueuedFeedback = { feedbackBanner = it }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 作品解析结果卡片（首页与 Android ShareIntentActivity 底部弹窗共同复用）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PostPreviewCard(
    post: MediaPost,
    settings: AppSettings,
    container: AppContainer,
    onNavigateToSettings: (() -> Unit)? = null,
    onEnqueuedFeedback: (String) -> Unit
) {
    val backdrop = LocalGlimpseBackdrop.current
    val scope = rememberCoroutineScope()
    val singleVideoItem = remember(post) {
        if (post.items.size == 1) post.items.firstOrNull() as? MediaItem.VideoItem else null
    }
    val videoItems = remember(post) { post.items.filterIsInstance<MediaItem.VideoItem>() }
    val primaryVideoItem = remember(post) { videoItems.firstOrNull() }
    val gridItems = remember(post) {
        if (singleVideoItem != null) emptyList() else post.items
    }

    var selectedStream by remember(post) { mutableStateOf(singleVideoItem?.streams?.firstOrNull()) }
    var selectedGifFormat by remember(post, settings.gifExportFormat) { mutableStateOf(settings.gifExportFormat) }
    var showQualitySheet by remember { mutableStateOf(false) }

    var selectedItemIds by remember(post) {
        mutableStateOf(gridItems.map { it.itemId }.toSet())
    }
    var downloadBgm by remember(post) { mutableStateOf(false) }

    var dedupConflict by remember { mutableStateOf<PendingDownloadAction?>(null) }
    var galleryDupMessage by remember { mutableStateOf<String?>(null) }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .animateContentSize(animationSpec = GlimpseMotion.layoutSpring()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 降级橙色提醒条
            if (post.metadata.isDegraded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFFF7A00).copy(alpha = 0.14f))
                        .clickable(enabled = onNavigateToSettings != null) {
                            onNavigateToSettings?.invoke()
                        }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (post.platform == Platform.X) {
                                "当前已回退为 X 公开解析通道"
                            } else {
                                "当前已降级为移动端画质"
                            },
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = Color(0xFFD95B00)
                        )
                        Text(
                            text = post.metadata.degradeReason ?: "主接口受限，建议配置有效 Cookie 解锁",
                            fontSize = 12.sp,
                            color = Color(0xFFB45309)
                        )
                    }
                    if (onNavigateToSettings != null) {
                        Text(
                            text = "去配置 >",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFD95B00)
                        )
                    }
                }
            }

            // 2. 头部封面与作者/标题信息
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val coverFallbacks = remember(post) {
                    when (val first = post.items.firstOrNull()) {
                        is MediaItem.LivePhotoItem -> first.image.fallbackUrls
                        is MediaItem.StaticImageItem -> first.image.fallbackUrls
                        else -> emptyList()
                    }
                }
                val coverHeaders = remember(post) {
                    when (val first = post.items.firstOrNull()) {
                        is MediaItem.LivePhotoItem -> first.image.headers
                        is MediaItem.StaticImageItem -> first.image.headers
                        is MediaItem.VideoItem -> first.streams.firstOrNull()?.headers ?: emptyMap()
                        else -> emptyMap()
                    }
                }
                GlimpseAsyncImage(
                    url = post.coverUrl,
                    contentDescription = post.title,
                    modifier = Modifier
                        .size(width = 84.dp, height = 104.dp)
                        .clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop,
                    headers = coverHeaders,
                    fallbackUrls = coverFallbacks
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val authorText = if (post.metadata.isQuotedMedia && !post.metadata.quotedAuthor.isNullOrBlank()) {
                        "@${post.author.nickname}（引用 @${post.metadata.quotedAuthor}）"
                    } else {
                        "@${post.author.nickname}"
                    }
                    Text(
                        text = authorText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary
                    )
                    Text(
                        text = post.title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (post.metadata.credentialLevel == CredentialLevel.LOGGED_IN) {
                            "凭证：已登录 Cookie"
                        } else {
                            "凭证：匿名访客"
                        },
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            }

            // 3. 动态媒体角标区
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MediaBadge(
                    text = when (post.platform) {
                        Platform.DOUYIN -> "抖音"
                        Platform.X -> "X"
                        Platform.BILIBILI -> "B站"
                        Platform.XIAOHONGSHU -> "小红书"
                    },
                    tone = BadgeTone.PRIMARY
                )
                if (post.metadata.isQuotedMedia) {
                    MediaBadge("引用推文", BadgeTone.WARNING)
                }

                val liveCount = post.items.count { it is MediaItem.LivePhotoItem }
                val staticCount = post.items.count { it is MediaItem.StaticImageItem }
                val gifCount = videoItems.count { it.isAnimatedGif }
                val normalVideoCount = videoItems.count { !it.isAnimatedGif }
                val isMixedMedia = post.items.size > 1 &&
                    ((staticCount + liveCount > 0 && videoItems.isNotEmpty()) || videoItems.size > 1)
                if (isMixedMedia) {
                    MediaBadge("混合媒体", BadgeTone.PRIMARY)
                }

                val badgeStream = selectedStream ?: primaryVideoItem?.streams?.firstOrNull()
                if (badgeStream != null) {
                    if (badgeStream.is4K) MediaBadge("4K", BadgeTone.PRIMARY)
                    else if (badgeStream.is2K) MediaBadge("2K", BadgeTone.PRIMARY)
                    else {
                        val minEdge = minOf(badgeStream.width, badgeStream.height)
                        if (minEdge >= 1080) MediaBadge("1080P", BadgeTone.PRIMARY)
                        else if (minEdge >= 720) MediaBadge("720P", BadgeTone.NEUTRAL)
                    }
                    if (badgeStream.isHighFps) MediaBadge("${badgeStream.fps}FPS", BadgeTone.ACCENT_GREEN)
                    when (badgeStream.codec) {
                        VideoCodec.HEVC -> MediaBadge("HEVC", BadgeTone.PRIMARY)
                        VideoCodec.BYTEVC1 -> MediaBadge("ByteVC1", BadgeTone.PRIMARY)
                        VideoCodec.H264 -> MediaBadge("H.264", BadgeTone.NEUTRAL)
                        VideoCodec.AV1 -> MediaBadge("AV1", BadgeTone.PRIMARY)
                        VideoCodec.UNKNOWN -> Unit
                    }
                    badgeStream.sizeBytes?.let { MediaBadge(formatBytes(it), BadgeTone.NEUTRAL) }
                }

                if (gifCount > 0) {
                    MediaBadge(if (gifCount > 1) "GIF ×$gifCount" else "GIF", BadgeTone.ACCENT_GREEN)
                }
                if (normalVideoCount > 1) {
                    MediaBadge("视频 ×$normalVideoCount", BadgeTone.NEUTRAL)
                }
                if (liveCount > 0) MediaBadge("实况 ×$liveCount", BadgeTone.ACCENT_GREEN)
                if (staticCount > 0) {
                    MediaBadge(
                        if (post.platform == Platform.X) "原图 ×$staticCount" else "静图 ×$staticCount",
                        BadgeTone.NEUTRAL
                    )
                }
                if (post.backgroundMusic != null) MediaBadge("含 BGM", BadgeTone.WARNING)
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

            // 4. 单视频画质选择与一键下载 / 多媒体（图集、实况、视频+GIF 混合）网格选择
            if (videoItems.any { it.isAnimatedGif }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "动图（GIF）导出封装格式",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        GifExportFormat.entries.forEach { fmt ->
                            val active = selectedGifFormat == fmt
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (active) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                                        else MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    )
                                    .border(
                                        width = if (active) 1.5.dp else 1.dp,
                                        color = if (active) MiuixTheme.colorScheme.primary else Color.Transparent,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable { selectedGifFormat = fmt }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = fmt.shortLabel,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            if (singleVideoItem != null && selectedStream != null) {
                val stream = selectedStream!!
                val qualityRowInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassPress(qualityRowInteraction)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        .clickable(
                            interactionSource = qualityRowInteraction,
                            indication = null
                        ) { showQualitySheet = true }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("当前选中画质档位", fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text(
                            text = "${stream.label} · ${stream.width}×${stream.height}" +
                                (stream.sizeBytes?.let { " · ${formatBytes(it)}" }.orEmpty()),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Text("切换 (${singleVideoItem.streams.size})", fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                }

                TextButton(
                    text = if (singleVideoItem.isAnimatedGif) {
                        "一键下载 GIF (${selectedGifFormat.shortLabel})"
                    } else {
                        "一键下载 ${stream.label}"
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch {
                            val qualitySig = if (singleVideoItem.isAnimatedGif) {
                                "${stream.streamId}_${selectedGifFormat.name}"
                            } else {
                                stream.streamId
                            }
                            val dedupKey = container.downloadManager.buildDedupKey(
                                platform = post.platform,
                                postId = post.id,
                                itemId = singleVideoItem.itemId,
                                exportMode = settings.livePhotoExportMode,
                                qualitySignature = qualitySig
                            )
                            val existing = container.historyRepository.findByDedupKey(dedupKey)
                            if (existing != null) {
                                dedupConflict = PendingSingleVideoAction(
                                    dedupKey = dedupKey,
                                    existingEntry = existing,
                                    post = post,
                                    item = singleVideoItem,
                                    stream = stream,
                                    gifExportFormatOverride = if (singleVideoItem.isAnimatedGif) selectedGifFormat else null
                                )
                            } else {
                                container.downloadManager.enqueueVideo(
                                    post = post,
                                    item = singleVideoItem,
                                    selectedStream = stream,
                                    gifExportFormatOverride = if (singleVideoItem.isAnimatedGif) selectedGifFormat else null
                                )
                                onEnqueuedFeedback("已加入下载队列：${post.title}")
                            }
                        }
                    }
                )
            } else if (gridItems.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "已选 ${selectedItemIds.size}/${gridItems.size} 项",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = "全选",
                        onClick = { selectedItemIds = gridItems.map { it.itemId }.toSet() }
                    )
                    if (gridItems.any { it is MediaItem.LivePhotoItem }) {
                        TextButton(
                            text = "仅实况",
                            onClick = {
                                selectedItemIds = gridItems
                                    .filterIsInstance<MediaItem.LivePhotoItem>()
                                    .map { it.itemId }
                                    .toSet()
                            }
                        )
                    }
                }

                // 3 列响应式媒体网格（统一支持原图 / 实况 / 视频 / GIF 混合勾选）
                val chunked = gridItems.chunked(3)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    chunked.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowItems.forEach { item ->
                                val isLive = item is MediaItem.LivePhotoItem
                                val isGif = (item as? MediaItem.VideoItem)?.isAnimatedGif == true
                                val isVideo = item is MediaItem.VideoItem && !isGif
                                val imgUrl = when (item) {
                                    is MediaItem.LivePhotoItem -> item.image.preferredUrl
                                    is MediaItem.StaticImageItem -> item.image.preferredUrl
                                    is MediaItem.VideoItem -> item.coverUrl
                                }
                                val imgHeaders = when (item) {
                                    is MediaItem.LivePhotoItem -> item.image.headers
                                    is MediaItem.StaticImageItem -> item.image.headers
                                    is MediaItem.VideoItem -> item.streams.firstOrNull()?.headers ?: emptyMap()
                                }
                                val imgFallbacks = when (item) {
                                    is MediaItem.LivePhotoItem -> item.image.fallbackUrls
                                    is MediaItem.StaticImageItem -> item.image.fallbackUrls
                                    is MediaItem.VideoItem -> emptyList()
                                }
                                val badgeText = when {
                                    isLive -> "实况"
                                    isGif -> "GIF"
                                    isVideo -> {
                                        val s = (item as MediaItem.VideoItem).streams.firstOrNull()
                                        if (s != null && minOf(s.width, s.height) >= 1080) "1080P" else "视频"
                                    }
                                    post.platform == Platform.X -> "原图"
                                    else -> "静图"
                                }
                                val badgeColor = when {
                                    isLive || isGif -> Color(0xFF16A34A).copy(alpha = 0.88f)
                                    isVideo -> MiuixTheme.colorScheme.primary.copy(alpha = 0.88f)
                                    else -> Color.Black.copy(alpha = 0.6f)
                                }
                                val isSelected = selectedItemIds.contains(item.itemId)
                                val itemInteraction = remember { MutableInteractionSource() }
                                val selectScale by animateFloatAsState(
                                    targetValue = if (isSelected) 0.965f else 1f,
                                    animationSpec = GlimpseMotion.quickSpring(),
                                    label = "gallery_select_scale"
                                )
                                val borderWidth by animateDpAsState(
                                    targetValue = if (isSelected) 2.dp else 1.dp,
                                    animationSpec = GlimpseMotion.quickSpring(),
                                    label = "gallery_border_width"
                                )
                                val borderColor by animateColorAsState(
                                    targetValue = if (isSelected) MiuixTheme.colorScheme.primary
                                    else MiuixTheme.colorScheme.outline,
                                    animationSpec = GlimpseMotion.quickSpring(),
                                    label = "gallery_border_color"
                                )

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .aspectRatio(0.75f)
                                        .glassPress(itemInteraction)
                                        .graphicsLayer {
                                            scaleX = selectScale
                                            scaleY = selectScale
                                        }
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(
                                            width = borderWidth,
                                            color = borderColor,
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .clickable(
                                            interactionSource = itemInteraction,
                                            indication = null
                                        ) {
                                            selectedItemIds = if (isSelected) {
                                                selectedItemIds - item.itemId
                                            } else {
                                                selectedItemIds + item.itemId
                                            }
                                        }
                                ) {
                                    GlimpseAsyncImage(
                                        url = imgUrl,
                                        contentDescription = "媒体项 ${item.index + 1}",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop,
                                        headers = imgHeaders,
                                        fallbackUrls = imgFallbacks
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(6.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(badgeColor)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = badgeText,
                                            fontSize = 10.sp,
                                            color = Color.White,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Checkbox(
                                        state = if (isSelected) ToggleableState.On else ToggleableState.Off,
                                        onClick = {
                                            selectedItemIds = if (isSelected) {
                                                selectedItemIds - item.itemId
                                            } else {
                                                selectedItemIds + item.itemId
                                            }
                                        },
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(4.dp)
                                    )
                                }
                            }
                            repeat(3 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                // 全局 BGM 独立下载开关（与单张实况原声隔离）
                post.backgroundMusic?.let { bgm ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("附带下载作品背景音乐（BGM）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = "${bgm.title ?: "背景原声"} · ${bgm.author ?: post.author.nickname}",
                                fontSize = 11.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                        Switch(
                            checked = downloadBgm,
                            onCheckedChange = { downloadBgm = it }
                        )
                    }
                }

                galleryDupMessage?.let {
                    Text(
                        text = it,
                        fontSize = 12.sp,
                        color = Color(0xFFD95B00)
                    )
                }

                val hasLiveInGrid = gridItems.any { it is MediaItem.LivePhotoItem }
                val actionText = if (hasLiveInGrid) {
                    val exportTag = if (settings.livePhotoExportMode == LivePhotoExportMode.SEPARATE_FILES) {
                        "分离保存"
                    } else {
                        "动态照片封装"
                    }
                    "下载所选 (${selectedItemIds.size} 项 · $exportTag)"
                } else {
                    "下载所选 (${selectedItemIds.size} 项原画质媒体)"
                }
                TextButton(
                    text = actionText,
                    enabled = selectedItemIds.isNotEmpty() || downloadBgm,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch {
                            var queued = 0
                            var skippedDup = 0
                            gridItems.filter { selectedItemIds.contains(it.itemId) }.forEach { item ->
                                when (item) {
                                    is MediaItem.LivePhotoItem -> {
                                        val sig = item.motionVideoStreams.firstOrNull()?.streamId ?: "live"
                                        val key = container.downloadManager.buildDedupKey(
                                            post.platform, post.id, item.itemId, settings.livePhotoExportMode, sig
                                        )
                                        if (container.historyRepository.findByDedupKey(key) != null) {
                                            skippedDup++
                                        } else {
                                            container.downloadManager.enqueueLivePhoto(post, item)
                                            queued++
                                        }
                                    }
                                    is MediaItem.StaticImageItem -> {
                                        val key = container.downloadManager.buildDedupKey(
                                            post.platform, post.id, item.itemId, settings.livePhotoExportMode, "orig_img"
                                        )
                                        if (container.historyRepository.findByDedupKey(key) != null) {
                                            skippedDup++
                                        } else {
                                            container.downloadManager.enqueueStaticImage(post, item)
                                            queued++
                                        }
                                    }
                                    is MediaItem.VideoItem -> {
                                        val bestStream = item.streams.firstOrNull()
                                        if (bestStream != null) {
                                            val sig = if (item.isAnimatedGif) {
                                                "${bestStream.streamId}_${selectedGifFormat.name}"
                                            } else {
                                                bestStream.streamId
                                            }
                                            val key = container.downloadManager.buildDedupKey(
                                                post.platform, post.id, item.itemId, settings.livePhotoExportMode, sig
                                            )
                                            if (container.historyRepository.findByDedupKey(key) != null) {
                                                skippedDup++
                                            } else {
                                                container.downloadManager.enqueueVideo(
                                                    post = post,
                                                    item = item,
                                                    selectedStream = bestStream,
                                                    gifExportFormatOverride = if (item.isAnimatedGif) selectedGifFormat else null
                                                )
                                                queued++
                                            }
                                        }
                                    }
                                }
                            }
                            if (downloadBgm) {
                                post.backgroundMusic?.let { bgm ->
                                    container.downloadManager.enqueueBackgroundMusic(post, bgm)
                                    queued++
                                }
                            }
                            galleryDupMessage = if (skippedDup > 0) {
                                "已跳过 $skippedDup 项历史已下载内容（可在下载管理历史记录查看）"
                            } else null
                            if (queued > 0) {
                                onEnqueuedFeedback("已将 $queued 项任务加入下载队列")
                            }
                        }
                    }
                )
            }
        }
    }

    // 视频多画质档位选择弹窗（采用 GlassBottomSheet + LazyColumn，彻底避免 30+ 档位撑爆容器闪退）
    if (singleVideoItem != null) {
        GlassBottomSheet(
            show = showQualitySheet,
            backdrop = backdrop,
            title = "选择视频画质档位（共 ${singleVideoItem.streams.size} 档）",
            onDismissRequest = { showQualitySheet = false }
        ) { sheetPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .overScrollVertical(),
                contentPadding = PaddingValues(
                    start = sheetPadding.calculateStartPadding(LayoutDirection.Ltr),
                    end = sheetPadding.calculateEndPadding(LayoutDirection.Ltr),
                    top = 4.dp,
                    bottom = sheetPadding.calculateBottomPadding() + 16.dp
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(singleVideoItem.streams, key = { it.streamId }) { candidate ->
                    val isCurrent = candidate.streamId == selectedStream?.streamId
                    val rowInteraction = remember { MutableInteractionSource() }
                    val rowBg by animateColorAsState(
                        targetValue = if (isCurrent) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
                        else MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        animationSpec = GlimpseMotion.quickSpring(),
                        label = "quality_row_bg"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .glassPress(rowInteraction)
                            .clip(RoundedCornerShape(10.dp))
                            .background(rowBg)
                            .clickable(
                                interactionSource = rowInteraction,
                                indication = null
                            ) {
                                selectedStream = candidate
                                showQualitySheet = false
                            }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = candidate.label,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isCurrent) MiuixTheme.colorScheme.primary
                                else MiuixTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${candidate.width}×${candidate.height} · ${candidate.fps}FPS · ${formatBytes(candidate.sizeBytes)}",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                        if (isCurrent) {
                            MediaBadge("当前选择", BadgeTone.PRIMARY)
                        }
                    }
                }
            }
        }
    }

    // 历史去重确认弹窗（使用独立 WindowDialog 避免 Android OverlayDialog/Backdrop 冲突崩溃）
    val conflict = dedupConflict
    WindowDialog(
        show = conflict != null,
        title = "历史记录已存在",
        summary = conflict?.let { "作品「${it.existingEntry.title}」此前已使用相同画质下载完成。" },
        onDismissRequest = { dedupConflict = null }
    ) {
        if (conflict != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TextButton(
                    text = "定位旧文件",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        container.platformBridge.openOrRevealLocation(conflict.existingEntry.location)
                            .onSuccess { onEnqueuedFeedback(it) }
                            .onFailure { onEnqueuedFeedback("打开失败：${it.message}") }
                        dedupConflict = null
                    }
                )
                TextButton(
                    text = "重新下载",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (conflict is PendingSingleVideoAction) {
                            scope.launch {
                                container.downloadManager.enqueueVideo(
                                    post = conflict.post,
                                    item = conflict.item,
                                    selectedStream = conflict.stream,
                                    gifExportFormatOverride = conflict.gifExportFormatOverride
                                )
                                onEnqueuedFeedback("已重新加入下载队列")
                            }
                        }
                        dedupConflict = null
                    }
                )
            }
        }
    }
}
