package io.glimpse.app.feature.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.glimpse.app.di.AppContainer
import io.glimpse.app.ui.GlimpseMotion
import io.glimpse.app.ui.GlimpsePaletteStyleOption
import io.glimpse.app.ui.GlimpseThemeModeOption
import io.glimpse.app.ui.GlimpseThemePreset
import io.glimpse.app.ui.LocalGlimpseBackdrop
import io.glimpse.app.ui.LocalGlimpseSnackbarHostState
import io.glimpse.app.util.CookieImportParser
import io.glimpse.core.database.AppSettings
import io.glimpse.core.model.GifExportFormat
import io.glimpse.core.model.LivePhotoExportMode
import io.glimpse.core.model.Platform
import io.glimpse.core.model.QualityMode
import io.glimpse.core.media.FileNameSanitizer
import io.glimpse.extractor.api.CookieHealth
import io.glimpse.extractor.x.XCookieUtils
import io.glimpse.extractor.x.XExtractor
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.ColorPalette
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.window.WindowDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onTextFieldFocusChanged: (Boolean) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val backdrop = LocalGlimpseBackdrop.current
    val snackbarHostState = LocalGlimpseSnackbarHostState.current
    val settings by container.settingsRepository.settings.collectAsState(initial = AppSettings())
    val scrollState = rememberScrollState()

    var douyinCookie by remember { mutableStateOf<String?>(null) }
    var cookieHealthLabel by remember { mutableStateOf("未导入登录态（当前仅匿名 ttwid）") }
    var xCookie by remember { mutableStateOf<String?>(null) }
    var xCookieHealthLabel by remember { mutableStateOf("未导入登录态（匿名模式可解析公开推文）") }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var lastStatusNotice by remember { mutableStateOf("") }
    statusNotice?.let { lastStatusNotice = it }

    var showCookieDialog by remember { mutableStateOf(false) }
    var cookieDialogPlatform by remember { mutableStateOf(Platform.DOUYIN) }
    var cookieDraft by remember { mutableStateOf("") }

    var showTemplateDialog by remember { mutableStateOf(false) }
    var templateDraft by remember { mutableStateOf("") }

    var showFfmpegDialog by remember { mutableStateOf(false) }
    var ffmpegDraft by remember { mutableStateOf("") }

    var showSaveDirDialog by remember { mutableStateOf(false) }
    var saveDirDraft by remember { mutableStateOf("Glimpse") }

    var showColorPaletteDialog by remember { mutableStateOf(false) }
    var colorDraft by remember { mutableStateOf(Color(settings.themeCustomColorArgb.toInt())) }

    LaunchedEffect(statusNotice) {
        val msg = statusNotice ?: return@LaunchedEffect
        if (snackbarHostState != null) {
            statusNotice = null
            snackbarHostState.showSnackbar(message = msg)
        }
    }

    val detectedFfmpeg = remember(settings.ffmpegPath) {
        container.platformBridge.detectFfmpegPath(settings.ffmpegPath)
    }

    LaunchedEffect(Unit) {
        val loaded = container.credentialStore.getCookie(Platform.DOUYIN)
        douyinCookie = loaded
        cookieHealthLabel = if (loaded.isNullOrBlank()) {
            "未导入登录态（当前仅匿名 ttwid）"
        } else {
            "已加密保存（长度 ${loaded.length} 字符，可点击检测有效性）"
        }

        val loadedX = container.credentialStore.getCookie(Platform.X)
        xCookie = loadedX
        xCookieHealthLabel = if (loadedX.isNullOrBlank()) {
            "未导入登录态（匿名模式可解析公开推文）"
        } else {
            val missing = XCookieUtils.missingRequiredFields(loadedX)
            if (missing.isEmpty()) {
                "已加密保存 auth_token + ct0（可解锁敏感/受限推文）"
            } else {
                "已保存但缺少 ${missing.joinToString("/")}（可能无法解锁敏感内容）"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .verticalScroll(scrollState)
            .padding(
                top = contentPadding.calculateTopPadding() + 18.dp,
                bottom = contentPadding.calculateBottomPadding() + 24.dp
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AnimatedVisibility(
            visible = statusNotice != null && snackbarHostState == null,
            enter = GlimpseMotion.panelEnter(),
            exit = GlimpseMotion.panelExit()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                    .padding(12.dp)
            ) {
                Text(text = lastStatusNotice, fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
            }
        }

        // 0. 外观与莫奈主题配色
        val currentModeOpt = GlimpseThemeModeOption.fromId(settings.themeMode)
        val currentPreset = GlimpseThemePreset.fromId(settings.themePreset)
        val currentPaletteOpt = GlimpsePaletteStyleOption.fromId(settings.themePaletteStyle)
        SmallTitle("外观与莫奈主题")
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.animateContentSize(animationSpec = GlimpseMotion.layoutSpring())) {
                GlassDropdownPreference(
                    items = GlimpseThemeModeOption.entries.map { it.label },
                    selectedIndex = GlimpseThemeModeOption.entries.indexOf(currentModeOpt).coerceAtLeast(0),
                    title = "外观模式",
                    summary = currentModeOpt.label,
                    backdrop = backdrop,
                    onSelectedIndexChange = { idx ->
                        val chosen = GlimpseThemeModeOption.entries.getOrNull(idx) ?: return@GlassDropdownPreference
                        scope.launch {
                            container.settingsRepository.update { it.copy(themeMode = chosen.id) }
                        }
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "主题配色方案",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = currentPreset.label,
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.primary
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val monetGradient = Brush.linearGradient(
                            colors = listOf(Color(0xFF4C8DF6), Color(0xFF7D66E8), Color(0xFF2CB598))
                        )
                        GlimpseThemePreset.entries.forEach { preset ->
                            val selected = preset == currentPreset
                            val ringColor = MiuixTheme.colorScheme.primary
                            val dotModifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .then(
                                    if (selected) {
                                        Modifier.border(2.5.dp, ringColor, CircleShape).padding(3.dp)
                                    } else {
                                        Modifier
                                    }
                                )
                                .clip(CircleShape)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    if (preset == GlimpseThemePreset.CUSTOM) {
                                        colorDraft = Color(settings.themeCustomColorArgb.toInt())
                                        showColorPaletteDialog = true
                                    } else {
                                        scope.launch {
                                            container.settingsRepository.update { it.copy(themePreset = preset.id) }
                                            statusNotice = "已切换主题：${preset.label}"
                                        }
                                    }
                                }
                            ) {
                                Box(
                                    modifier = dotModifier.let { base ->
                                        when (preset) {
                                            GlimpseThemePreset.MONET_WALLPAPER -> base.background(monetGradient)
                                            GlimpseThemePreset.CUSTOM -> base.background(Color(settings.themeCustomColorArgb.toInt()))
                                            else -> base.background(preset.seedColor ?: MiuixTheme.colorScheme.primary)
                                        }
                                    }
                                )
                                Text(
                                    text = preset.label.take(4),
                                    fontSize = 11.sp,
                                    color = if (selected) MiuixTheme.colorScheme.primary
                                    else MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                GlassDropdownPreference(
                    items = GlimpsePaletteStyleOption.entries.map { it.label },
                    selectedIndex = GlimpsePaletteStyleOption.entries.indexOf(currentPaletteOpt).coerceAtLeast(0),
                    title = "莫奈调色风格（Spec 2025）",
                    summary = currentPaletteOpt.label,
                    backdrop = backdrop,
                    onSelectedIndexChange = { idx ->
                        val chosen = GlimpsePaletteStyleOption.entries.getOrNull(idx) ?: return@GlassDropdownPreference
                        scope.launch {
                            container.settingsRepository.update { it.copy(themePaletteStyle = chosen.id) }
                        }
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                ArrowPreference(
                    title = "打开自定义调色板",
                    summary = if (currentPreset == GlimpseThemePreset.CUSTOM) {
                        "当前已应用自定义莫奈主色（点击重新调色）"
                    } else {
                        "使用 MiuiX 调色盘自由选取任意莫奈主色"
                    },
                    onClick = {
                        colorDraft = Color(settings.themeCustomColorArgb.toInt())
                        showColorPaletteDialog = true
                    }
                )
            }
        }

        // 1. 平台账号与 Cookie
        SmallTitle("平台账号与 Cookie（抖音）")
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.animateContentSize(animationSpec = GlimpseMotion.layoutSpring())) {
                ArrowPreference(
                    title = "抖音 Cookie 状态检测",
                    summary = cookieHealthLabel,
                    onClick = {
                        scope.launch {
                            val current = container.credentialStore.getCookie(Platform.DOUYIN).orEmpty()
                            if (current.isBlank()) {
                                cookieHealthLabel = "尚未导入登录态 Cookie（匿名 ttwid 模式）"
                                return@launch
                            }
                            cookieHealthLabel = "正在检测 Cookie 有效性..."
                            val ext = container.extractorRegistry.allExtractors()
                                .firstOrNull { it.platform == Platform.DOUYIN }
                            val health = ext?.validateCookie(current) ?: CookieHealth.NETWORK_ERROR
                            cookieHealthLabel = when (health) {
                                CookieHealth.VALID -> "登录态有效（可解锁 4K / 高码率）"
                                CookieHealth.EXPIRED -> "Cookie 已过期，请重新导入或登录"
                                CookieHealth.ANONYMOUS_ONLY -> "仅含匿名访客字段（无完整登录会话）"
                                CookieHealth.NETWORK_ERROR -> "检测时网络异常，请检查当前网络连接"
                            }
                        }
                    }
                )
                ArrowPreference(
                    title = "导入 Cookie / cURL / cookies.txt 文本",
                    summary = "支持直接粘贴浏览器 Cookie、Copy as cURL 或 cookies.txt 内容",
                    onClick = {
                        cookieDialogPlatform = Platform.DOUYIN
                        cookieDraft = container.platformBridge.readClipboardText().orEmpty()
                        showCookieDialog = true
                    }
                )
                if (!container.platformBridge.supportsWebViewLogin) {
                    ArrowPreference(
                        title = "从本地文件选择 cookies.txt 导入",
                        summary = "选择浏览器插件导出的 Netscape cookies.txt 文件",
                        onClick = {
                            val txt = container.platformBridge.pickCookiesTxtContent()
                            if (!txt.isNullOrBlank()) {
                                CookieImportParser.parse(txt, Platform.DOUYIN).onSuccess { parsed ->
                                    scope.launch {
                                        container.credentialStore.saveCookie(Platform.DOUYIN, parsed)
                                        douyinCookie = parsed
                                        cookieHealthLabel = "已导入 cookies.txt（${parsed.length} 字符）"
                                        statusNotice = "已加密保存抖音 Cookie"
                                    }
                                }.onFailure { err ->
                                    statusNotice = "cookies.txt 解析失败：${err.message}"
                                }
                            }
                        }
                    )
                } else {
                    ArrowPreference(
                        title = "内置 WebView 登录抖音提取 Cookie",
                        summary = "打开抖音网页版登录后自动提取并加密保存",
                        onClick = {
                            container.platformBridge.launchWebViewCookieLogin(Platform.DOUYIN) { extracted ->
                                if (!extracted.isNullOrBlank()) {
                                    scope.launch {
                                        container.credentialStore.saveCookie(Platform.DOUYIN, extracted)
                                        douyinCookie = extracted
                                        cookieHealthLabel = "已通过内置网页登录提取并加密保存"
                                        statusNotice = "抖音登录态已更新"
                                    }
                                }
                            }
                        }
                    )
                }
                if (!douyinCookie.isNullOrBlank()) {
                    ArrowPreference(
                        title = "清除已保存的抖音 Cookie",
                        summary = "清除后将回退到匿名 ttwid 访客解析",
                        onClick = {
                            scope.launch {
                                container.credentialStore.clearCookie(Platform.DOUYIN)
                                douyinCookie = null
                                cookieHealthLabel = "已清除（当前仅匿名 ttwid）"
                                statusNotice = "已清除抖音 Cookie"
                            }
                        }
                    )
                }
            }
        }

        // 1.5 X (Twitter) 账号与 Cookie
        SmallTitle("平台账号与 Cookie（X / Twitter）")
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.animateContentSize(animationSpec = GlimpseMotion.layoutSpring())) {
                ArrowPreference(
                    title = "X Cookie 状态检测",
                    summary = xCookieHealthLabel,
                    onClick = {
                        scope.launch {
                            val current = container.credentialStore.getCookie(Platform.X).orEmpty()
                            if (current.isBlank()) {
                                xCookieHealthLabel = "尚未导入 X Cookie（当前仅免登录 Syndication 解析公开推文）"
                                return@launch
                            }
                            xCookieHealthLabel = "正在检测 X Cookie（auth_token + ct0）有效性..."
                            val ext = container.extractorRegistry.allExtractors()
                                .firstOrNull { it.platform == Platform.X }
                            val health = ext?.validateCookie(current) ?: CookieHealth.NETWORK_ERROR
                            val diagnosticSuffix = (ext as? XExtractor)?.lastValidationDiagnostic
                                ?.takeIf { it.isNotBlank() }
                                ?.let { "（$it）" }
                                .orEmpty()
                            xCookieHealthLabel = when (health) {
                                CookieHealth.VALID -> "登录态有效（已就绪：可解锁敏感/年龄受限推文）"
                                CookieHealth.EXPIRED -> "X Cookie 已过期或被风控$diagnosticSuffix，请重新登录或导入"
                                CookieHealth.ANONYMOUS_ONLY -> "缺少 auth_token 或 ct0$diagnosticSuffix，无法完成 GraphQL 登录态认证"
                                CookieHealth.NETWORK_ERROR -> "检测时网络异常$diagnosticSuffix，请检查当前网络是否可访问 x.com"
                            }
                        }
                    }
                )
                ArrowPreference(
                    title = "导入 X Cookie / cURL / cookies.txt 文本",
                    summary = "自动识别并提取 auth_token 与 ct0",
                    onClick = {
                        cookieDialogPlatform = Platform.X
                        cookieDraft = container.platformBridge.readClipboardText().orEmpty()
                        showCookieDialog = true
                    }
                )
                if (!container.platformBridge.supportsWebViewLogin) {
                    ArrowPreference(
                        title = "从本地文件选择 X cookies.txt 导入",
                        summary = "自动过滤 .x.com / .twitter.com 并校验 auth_token 与 ct0",
                        onClick = {
                            val txt = container.platformBridge.pickCookiesTxtContent()
                            if (!txt.isNullOrBlank()) {
                                CookieImportParser.parse(txt, Platform.X).onSuccess { parsed ->
                                    scope.launch {
                                        container.credentialStore.saveCookie(Platform.X, parsed)
                                        xCookie = parsed
                                        xCookieHealthLabel = "已导入 X cookies.txt（含 auth_token + ct0）"
                                        statusNotice = "已加密保存 X Cookie"
                                    }
                                }.onFailure { err ->
                                    statusNotice = "X cookies.txt 解析失败：${err.message}"
                                }
                            }
                        }
                    )
                } else {
                    ArrowPreference(
                        title = "内置 WebView 登录 X 提取 Cookie",
                        summary = "打开 x.com/i/flow/login 登录后自动提取 auth_token 与 ct0",
                        onClick = {
                            container.platformBridge.launchWebViewCookieLogin(Platform.X) { extracted ->
                                if (!extracted.isNullOrBlank()) {
                                    scope.launch {
                                        container.credentialStore.saveCookie(Platform.X, extracted)
                                        xCookie = extracted
                                        xCookieHealthLabel = "已通过内置网页登录提取 auth_token + ct0"
                                        statusNotice = "X 登录态已更新"
                                    }
                                }
                            }
                        }
                    )
                }
                if (!xCookie.isNullOrBlank()) {
                    ArrowPreference(
                        title = "清除已保存的 X Cookie",
                        summary = "清除后将回退到免登录 Syndication 公开推文解析",
                        onClick = {
                            scope.launch {
                                container.credentialStore.clearCookie(Platform.X)
                                xCookie = null
                                xCookieHealthLabel = "已清除（当前仅免登录 Syndication 解析公开推文）"
                                statusNotice = "已清除 X Cookie"
                            }
                        }
                    )
                }
            }
        }

        // 2. 画质与实况图导出偏好
        SmallTitle("画质与实况图导出")
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.animateContentSize(animationSpec = GlimpseMotion.layoutSpring())) {
                SwitchPreference(
                    checked = settings.qualityMode == QualityMode.ABSOLUTE_BEST,
                    onCheckedChange = { best ->
                        scope.launch {
                            container.settingsRepository.update {
                                it.copy(qualityMode = if (best) QualityMode.ABSOLUTE_BEST else QualityMode.HIGH_COMPAT)
                            }
                        }
                    },
                    title = "绝对最高画质（优先 H.265 / 4K）",
                    summary = if (settings.qualityMode == QualityMode.ABSOLUTE_BEST) {
                        "开启：优先提取 4K/2K HEVC 60FPS 原画流"
                    } else {
                        "关闭：高兼容模式（优先 H.264 最高档位）"
                    }
                )
                SwitchPreference(
                    checked = settings.livePhotoExportMode == LivePhotoExportMode.MOTION_PHOTO_JPG,
                    onCheckedChange = { motion ->
                        scope.launch {
                            container.settingsRepository.update {
                                it.copy(
                                    livePhotoExportMode = if (motion) LivePhotoExportMode.MOTION_PHOTO_JPG
                                    else LivePhotoExportMode.SEPARATE_FILES
                                )
                            }
                        }
                    },
                    title = "实况导出为原生动态照片（单文件 .jpg）",
                    summary = if (settings.livePhotoExportMode == LivePhotoExportMode.MOTION_PHOTO_JPG) {
                        "开启：注入双标准 XMP 封装为单个 .jpg（小米/安卓相册可长按有声播放）"
                    } else {
                        "关闭：分离保存原图 .jpg 与同名 .mp4"
                    }
                )
                SwitchPreference(
                    checked = settings.useMvimgPrefix,
                    onCheckedChange = { mvimg ->
                        scope.launch {
                            container.settingsRepository.update { it.copy(useMvimgPrefix = mvimg) }
                        }
                    },
                    title = "动态照片启用 MVIMG_ 命名前缀",
                    summary = "提升各品牌系统图库与 Google Photos 识别率"
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                val gifFormats = GifExportFormat.entries
                val currentGifIdx = gifFormats.indexOf(settings.gifExportFormat).coerceAtLeast(0)
                GlassDropdownPreference(
                    items = gifFormats.map { it.label },
                    selectedIndex = currentGifIdx,
                    title = "动图（GIF）导出封装格式",
                    summary = "${settings.gifExportFormat.label}（用于 X 平台 GIF 表情包下载）",
                    backdrop = backdrop,
                    onSelectedIndexChange = { idx ->
                        val chosen = gifFormats.getOrNull(idx) ?: return@GlassDropdownPreference
                        scope.launch {
                            container.settingsRepository.update { it.copy(gifExportFormat = chosen) }
                            statusNotice = "已切换动图导出格式：${chosen.shortLabel}"
                        }
                    }
                )
            }
        }

        // 3. 存储路径与文件命名规则
        SmallTitle("存储路径与文件命名")
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.animateContentSize(animationSpec = GlimpseMotion.layoutSpring())) {
                ArrowPreference(
                    title = "保存目录",
                    summary = if (container.platformBridge.supportsWebViewLogin) {
                        val rootDir = settings.customSaveDir.ifBlank { "Glimpse" }
                        "Android 分区存储：Pictures/$rootDir、Movies/$rootDir（点击修改子目录）"
                    } else {
                        settings.customSaveDir.ifBlank { "默认目录：用户 Pictures/Glimpse（点击更改）" }
                    },
                    onClick = {
                        if (container.platformBridge.supportsWebViewLogin) {
                            saveDirDraft = settings.customSaveDir.ifBlank { "Glimpse" }
                            showSaveDirDialog = true
                        } else {
                            val picked = container.platformBridge.pickSaveDirectory(settings.customSaveDir)
                            if (!picked.isNullOrBlank()) {
                                scope.launch {
                                    container.settingsRepository.update { it.copy(customSaveDir = picked) }
                                    statusNotice = "保存目录已更新：$picked"
                                }
                            }
                        }
                    }
                )
                ArrowPreference(
                    title = "文件命名模板",
                    summary = settings.namingTemplate,
                    onClick = {
                        templateDraft = settings.namingTemplate
                        showTemplateDialog = true
                    }
                )
            }
        }

        // 4. 网络连通性与本地工具
        SmallTitle("网络与本地工具")
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.animateContentSize(animationSpec = GlimpseMotion.layoutSpring())) {
                ArrowPreference(
                    title = "测试网络连通性（X / 抖音）",
                    summary = "依次探测 X（x.com）与抖音主站的当前网络连通状态",
                    onClick = {
                        scope.launch {
                            statusNotice = "正在测试目标站点连通性..."
                            val xRes = container.testConnectivity("https://x.com/")
                            val dyRes = container.testConnectivity("https://www.douyin.com/")
                            val xText = xRes.fold(onSuccess = { "X HTTP $it" }, onFailure = { "X 失败(${it.message})" })
                            val dyText = dyRes.fold(onSuccess = { "抖音 HTTP $it" }, onFailure = { "抖音 失败(${it.message})" })
                            statusNotice = "连通性：$xText · $dyText"
                        }
                    }
                )
                if (!container.platformBridge.supportsWebViewLogin) {
                    ArrowPreference(
                        title = "桌面端 FFmpeg 路径配置",
                        summary = detectedFfmpeg?.let { "已就绪：$it" }
                            ?: "未检测到 ffmpeg.exe（点击手动指定，用于 HEIC 兜底与 B 站混流）",
                        onClick = {
                            ffmpegDraft = settings.ffmpegPath.ifBlank { detectedFfmpeg.orEmpty() }
                            showFfmpegDialog = true
                        }
                    )
                }
            }
        }
    }

    // 导入 Cookie 弹窗（按平台路由解析与校验）
    val targetPlatformLabel = if (cookieDialogPlatform == Platform.X) "X (Twitter)" else "抖音"
    WindowDialog(
        show = showCookieDialog,
        title = "导入 $targetPlatformLabel Cookie",
        summary = if (cookieDialogPlatform == Platform.X) {
            "支持粘贴 Cookie 串、DevTools cURL 或 cookies.txt（自动校验 auth_token 与 ct0）"
        } else {
            "支持粘贴 Cookie 串、DevTools cURL 命令或 cookies.txt 文本"
        },
        onDismissRequest = {
            onTextFieldFocusChanged(false)
            showCookieDialog = false
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(
                value = cookieDraft,
                onValueChange = { cookieDraft = it },
                label = "粘贴 Cookie / cURL / cookies.txt",
                useLabelAsPlaceholder = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 88.dp, max = 160.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "取消",
                    modifier = Modifier.weight(1f),
                    onClick = { showCookieDialog = false }
                )
                TextButton(
                    text = "解析并保存",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        CookieImportParser.parse(cookieDraft, cookieDialogPlatform).onSuccess { parsed ->
                            scope.launch {
                                container.credentialStore.saveCookie(cookieDialogPlatform, parsed)
                                if (cookieDialogPlatform == Platform.X) {
                                    xCookie = parsed
                                    xCookieHealthLabel = "已加密保存 auth_token + ct0（${parsed.length} 字符）"
                                    statusNotice = "X Cookie 导入并加密保存成功"
                                } else {
                                    douyinCookie = parsed
                                    cookieHealthLabel = "已加密保存（${parsed.length} 字符）"
                                    statusNotice = "抖音 Cookie 导入并加密保存成功"
                                }
                            }
                            showCookieDialog = false
                        }.onFailure { err ->
                            statusNotice = "导入失败：${err.message}"
                        }
                    }
                )
            }
        }
    }

    // 命名模板弹窗
    WindowDialog(
        show = showTemplateDialog,
        title = "编辑命名模板",
        summary = "使用 / 可创建子目录，点击下方变量标签可快速插入",
        onDismissRequest = { showTemplateDialog = false }
    ) {
        val (previewDir, previewName) = remember(templateDraft) {
            FileNameSanitizer.renderPathTemplate(
                template = templateDraft,
                platform = Platform.DOUYIN,
                author = "陈默",
                postId = "749123456",
                index = 1,
                title = "厦门vlog",
                quality = "2K"
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(
                value = templateDraft,
                onValueChange = { templateDraft = it },
                label = "例如：{author}/{postId}_{index}",
                useLabelAsPlaceholder = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TEMPLATE_VARIABLE_HINTS.forEach { (token, desc) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer)
                            .clickable {
                                templateDraft += token
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "$token · $desc",
                            fontSize = 11.sp,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.08f))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "预览：$previewDir/$previewName.mp4",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.primary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "恢复默认",
                    modifier = Modifier.weight(1f),
                    onClick = { templateDraft = "{author}/{postId}_{index}" }
                )
                TextButton(
                    text = "保存",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        scope.launch {
                            container.settingsRepository.update {
                                it.copy(namingTemplate = templateDraft.ifBlank { "{author}/{postId}_{index}" })
                            }
                        }
                        showTemplateDialog = false
                    }
                )
            }
        }
    }

    // FFmpeg 路径配置弹窗
    WindowDialog(
        show = showFfmpegDialog,
        title = "FFmpeg 路径配置",
        summary = "留空则自动从系统 PATH 或 winget 安装目录探测",
        onDismissRequest = { showFfmpegDialog = false }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(
                value = ffmpegDraft,
                onValueChange = { ffmpegDraft = it },
                label = "ffmpeg.exe 完整路径",
                useLabelAsPlaceholder = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "自动探测",
                    modifier = Modifier.weight(1f),
                    onClick = { ffmpegDraft = container.platformBridge.detectFfmpegPath("").orEmpty() }
                )
                TextButton(
                    text = "保存",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        scope.launch {
                            container.settingsRepository.update { it.copy(ffmpegPath = ffmpegDraft.trim()) }
                        }
                        showFfmpegDialog = false
                    }
                )
            }
        }
    }

    // Android 自定义相册子目录弹窗
    WindowDialog(
        show = showSaveDirDialog,
        title = "自定义相册子目录",
        summary = "Android 分区存储将把媒体保存至系统 Pictures / Movies 下的该子目录",
        onDismissRequest = { showSaveDirDialog = false }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(
                value = saveDirDraft,
                onValueChange = { saveDirDraft = it },
                label = "子目录名称（默认 Glimpse）",
                useLabelAsPlaceholder = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "恢复默认",
                    modifier = Modifier.weight(1f),
                    onClick = { saveDirDraft = "Glimpse" }
                )
                TextButton(
                    text = "保存",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val cleaned = saveDirDraft.trim()
                            .replace(Regex("""[\\/:*?"<>|]"""), "_")
                            .trim('.', ' ', '_')
                            .ifBlank { "Glimpse" }
                        scope.launch {
                            container.settingsRepository.update { it.copy(customSaveDir = cleaned) }
                            statusNotice = "保存子目录已更新：Pictures/$cleaned 与 Movies/$cleaned"
                        }
                        showSaveDirDialog = false
                    }
                )
            }
        }
    }

    // 自定义莫奈调色板弹窗
    WindowDialog(
        show = showColorPaletteDialog,
        title = "自定义莫奈主题主色",
        summary = "选取的色彩将作为 Spec 2025 莫奈引擎种子色生成全套配色",
        onDismissRequest = { showColorPaletteDialog = false }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ColorPalette(
                color = colorDraft,
                onColorChanged = { colorDraft = it },
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "取消",
                    modifier = Modifier.weight(1f),
                    onClick = { showColorPaletteDialog = false }
                )
                TextButton(
                    text = "应用配色",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val argb = colorDraft.toArgb().toLong() and 0xFFFFFFFFL
                        scope.launch {
                            container.settingsRepository.update {
                                it.copy(
                                    themePreset = GlimpseThemePreset.CUSTOM.id,
                                    themeCustomColorArgb = argb
                                )
                            }
                            statusNotice = "已应用自定义莫奈主题配色"
                        }
                        showColorPaletteDialog = false
                    }
                )
            }
        }
    }
}

private val TEMPLATE_VARIABLE_HINTS = listOf(
    "{platform}" to "平台名",
    "{author}" to "作者昵称",
    "{postId}" to "作品 ID",
    "{index}" to "序号",
    "{title}" to "作品标题",
    "{quality}" to "画质",
    "{date}" to "日期(YYYYMMDD)"
)
