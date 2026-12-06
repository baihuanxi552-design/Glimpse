package io.glimpse.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.glimpse.app.di.AppContainer
import io.glimpse.app.feature.downloads.DownloadsScreen
import io.glimpse.app.feature.home.HomeScreen
import io.glimpse.app.feature.home.PostPreviewCard
import io.glimpse.app.feature.settings.SettingsScreen
import io.glimpse.app.ui.ConfigureGlimpseImageLoader
import io.glimpse.app.ui.GlimpseIcons
import io.glimpse.app.ui.GlimpseMotion
import io.glimpse.app.ui.LocalGlimpseBackdrop
import io.glimpse.app.ui.LocalGlimpseSnackbarHostState
import io.glimpse.app.ui.glimpseCanvasBackground
import io.glimpse.app.ui.rememberGlimpseThemeController
import io.glimpse.core.database.AppSettings
import io.glimpse.core.model.MediaPost
import io.glimpse.core.model.Platform
import io.glimpse.extractor.api.ExtractContext
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.GlassNavigationRail
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.rememberGlassNavigationRailState
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Glimpse（微澜）双端共享 MiuiX 0.9.5 液态玻璃（Liquid Glass）应用壳层：
 * - 移动端：GlassTopAppBar（渐进模糊）+ 悬浮胶囊 GlassNavigationBar；
 * - 桌面宽屏端：可展开/收起的官方 GlassNavigationRail 悬浮玻璃侧栏；
 * - 全应用统一通过 LocalGlimpseBackdrop 分发实时渲染背板给 GlassCard / GlassBottomSheet / GlassDialog。
 */
@Composable
fun GlimpseApp(
    container: AppContainer,
    initialSharedText: String? = null,
    externalPasteRequests: SharedFlow<String>? = null,
    desktopTitleBar: (@Composable () -> Unit)? = null,
    initialNavigationRailExpanded: Boolean? = null,
    onStateChanged: (selectedTab: Int, isTextFieldFocused: Boolean) -> Unit = { _, _ -> }
) {
    val persistedSettings by container.settingsRepository.settings.collectAsState(initial = null)
    val activeSettings = persistedSettings ?: AppSettings()
    val themeController = rememberGlimpseThemeController(activeSettings)
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by remember { mutableIntStateOf(0) }
    var isTextFieldFocused by remember { mutableStateOf(false) }

    val navItems = remember {
        listOf(
            GlassNavigationItem(icon = GlimpseIcons.Home, label = "首页解析"),
            GlassNavigationItem(icon = GlimpseIcons.Downloads, label = "下载管理"),
            GlassNavigationItem(icon = GlimpseIcons.Settings, label = "设置中心")
        )
    }
    val mobileNavItems = remember {
        listOf(
            GlassNavigationItem(icon = GlimpseIcons.Home, label = "首页"),
            GlassNavigationItem(icon = GlimpseIcons.Downloads, label = "下载"),
            GlassNavigationItem(icon = GlimpseIcons.Settings, label = "设置")
        )
    }

    LaunchedEffect(selectedTab, isTextFieldFocused) {
        onStateChanged(selectedTab, isTextFieldFocused)
    }

    LaunchedEffect(externalPasteRequests) {
        externalPasteRequests?.collect {
            if (it.isNotBlank()) {
                selectedTab = 0
            }
        }
    }

    // 启动即后台预热任务流、历史流与凭据读取，缩短首次切换至下载页与设置页的冷启动等待
    LaunchedEffect(container) {
        runCatching { container.downloadManager.tasks.first() }
        runCatching { container.downloadManager.history.first() }
        runCatching { container.credentialStore.getCookie(Platform.DOUYIN) }
        runCatching { container.credentialStore.getCookie(Platform.X) }
    }

    MiuixTheme(controller = themeController) {
        ConfigureGlimpseImageLoader(container)
        val backdrop = rememberLayerBackdrop()
        val pageBg = glimpseCanvasBackground()
        // 顶部渐变过渡画刷：基于自适应浅灰/深色画布无缝渐隐，既突出白色卡片分区又无断层线
        val topBarBandBrush = remember(pageBg) {
            Brush.verticalGradient(
                0.0f to pageBg.copy(alpha = 0.96f),
                0.65f to pageBg.copy(alpha = 0.74f),
                1.0f to Color.Transparent
            )
        }

        CompositionLocalProvider(
            LocalGlimpseBackdrop provides backdrop,
            LocalGlimpseSnackbarHostState provides snackbarHostState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(pageBg)
            ) {
                desktopTitleBar?.invoke()

                BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    val isWideScreen = maxWidth >= 720.dp

                    if (isWideScreen) {
                        val railState = rememberGlassNavigationRailState(
                            initialExpanded = initialNavigationRailExpanded
                                ?: persistedSettings?.navigationRailExpanded
                                ?: true
                        )
                        var railHydrated by remember {
                            mutableStateOf(initialNavigationRailExpanded != null)
                        }
                        LaunchedEffect(persistedSettings?.navigationRailExpanded) {
                            val saved = persistedSettings?.navigationRailExpanded ?: return@LaunchedEffect
                            if (!railHydrated) {
                                railState.expanded = saved
                                railHydrated = true
                            }
                        }
                        LaunchedEffect(railHydrated, railState.expanded) {
                            val saved = persistedSettings?.navigationRailExpanded ?: return@LaunchedEffect
                            if (railHydrated && railState.expanded != saved) {
                                container.settingsRepository.update {
                                    it.copy(navigationRailExpanded = railState.expanded)
                                }
                            }
                        }
                        val contentStartPadding by animateDpAsState(
                            targetValue = if (railState.expanded) 216.dp else 18.dp,
                            animationSpec = if (railState.expanded) GlassMotion.barExpand() else GlassMotion.barCollapse()
                        )
                        val contentTopPadding by animateDpAsState(
                            targetValue = if (railState.expanded) 14.dp else 68.dp,
                            animationSpec = if (railState.expanded) GlassMotion.barExpand() else GlassMotion.barCollapse()
                        )

                        Scaffold(
                            snackbarHost = { SnackbarHost(snackbarHostState) }
                        ) { _ ->
                            Box(modifier = Modifier.fillMaxSize()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .layerBackdrop(backdrop)
                                        .background(pageBg)
                                        .padding(
                                            start = contentStartPadding,
                                            top = contentTopPadding,
                                            end = 18.dp,
                                            bottom = 14.dp
                                        )
                                ) {
                                    GlimpseTabContent(
                                        selectedTab = selectedTab,
                                        isWideScreen = true,
                                        container = container,
                                        initialSharedText = initialSharedText,
                                        externalPasteRequests = externalPasteRequests,
                                        onTextFieldFocusChanged = { isTextFieldFocused = it },
                                        onNavigateToTab = { selectedTab = it }
                                    )
                                }

                                GlassNavigationRail(
                                    items = navItems,
                                    selectedIndex = selectedTab,
                                    onSelect = { index ->
                                        selectedTab = index
                                        if (index != 0) isTextFieldFocused = false
                                    },
                                    backdrop = backdrop,
                                    state = railState,
                                    expandedWidth = 188.dp
                                )
                            }
                        }
                    } else {
                        Scaffold(
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            topBar = {
                                GlassTopAppBar(
                                    title = "微澜 · Glimpse",
                                    subtitle = navItems[selectedTab].label.orEmpty(),
                                    expandable = false,
                                    progressiveBlur = true,
                                    bandBrush = topBarBandBrush,
                                    bandOverhang = 24.dp,
                                    backdrop = backdrop,
                                    actions = {
                                        GlassIconButton(
                                            onClick = {
                                                selectedTab = if (selectedTab == 2) 0 else 2
                                                isTextFieldFocused = false
                                            },
                                            inheritTopBarMaterial = true
                                        ) {
                                            Icon(
                                                imageVector = GlimpseIcons.Palette,
                                                contentDescription = "主题与外观设置",
                                                tint = MiuixTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                )
                            },
                            bottomBar = {
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    GlassNavigationBar(
                                        items = mobileNavItems,
                                        selectedIndex = selectedTab,
                                        onSelect = { index ->
                                            selectedTab = index
                                            if (index != 0) isTextFieldFocused = false
                                        },
                                        backdrop = backdrop,
                                        modifier = Modifier
                                            .padding(horizontal = 36.dp)
                                            .widthIn(max = 276.dp)
                                    )
                                }
                            }
                        ) { innerPadding ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .layerBackdrop(backdrop)
                                    .background(pageBg)
                                    .padding(horizontal = 14.dp)
                            ) {
                                GlimpseTabContent(
                                    selectedTab = selectedTab,
                                    isWideScreen = false,
                                    container = container,
                                    initialSharedText = initialSharedText,
                                    externalPasteRequests = externalPasteRequests,
                                    contentPadding = innerPadding,
                                    onTextFieldFocusChanged = { isTextFieldFocused = it },
                                    onNavigateToTab = { selectedTab = it }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlimpseTabContent(
    selectedTab: Int,
    isWideScreen: Boolean,
    container: AppContainer,
    initialSharedText: String?,
    externalPasteRequests: SharedFlow<String>?,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onTextFieldFocusChanged: (Boolean) -> Unit,
    onNavigateToTab: (Int) -> Unit
) {
    AnimatedContent(
        targetState = selectedTab,
        transitionSpec = {
            GlimpseMotion.pageTransition(forward = targetState > initialState)
        },
        label = "main_tab_transition"
    ) { tab ->
        when (tab) {
            0 -> HomeScreen(
                container = container,
                isWideScreen = isWideScreen,
                initialInputText = initialSharedText,
                externalPasteRequests = externalPasteRequests,
                contentPadding = contentPadding,
                onTextFieldFocusChanged = onTextFieldFocusChanged,
                onNavigateToSettings = { onNavigateToTab(2) },
                onNavigateToDownloads = { onNavigateToTab(1) }
            )
            1 -> DownloadsScreen(
                container = container,
                contentPadding = contentPadding
            )
            else -> SettingsScreen(
                container = container,
                contentPadding = contentPadding,
                onTextFieldFocusChanged = onTextFieldFocusChanged
            )
        }
    }
}

/**
 * Android Share Intent 快捷半屏玻璃弹窗（关闭弹窗不中断全局 DownloadManager 后台任务）。
 */
@Composable
fun ShareQuickParseSheet(
    container: AppContainer,
    sharedText: String,
    onOpenMainApp: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settings.collectAsState(initial = AppSettings())
    val themeController = rememberGlimpseThemeController(settings)

    var isExtracting by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var parsedPost by remember { mutableStateOf<MediaPost?>(null) }
    var queuedNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(sharedText) {
        val extractor = container.extractorRegistry.resolve(sharedText)
        if (extractor == null) {
            isExtracting = false
            errorMsg = "未在分享内容中识别到支持的平台链接"
            return@LaunchedEffect
        }
        val cookie = container.credentialStore.getCookie(extractor.platform)
        extractor.extract(
            rawInput = sharedText,
            context = ExtractContext(qualityMode = settings.qualityMode, cookie = cookie)
        ).onSuccess {
            parsedPost = it
            isExtracting = false
        }.onFailure {
            errorMsg = it.message ?: "解析失败"
            isExtracting = false
        }
    }

    MiuixTheme(controller = themeController) {
        ConfigureGlimpseImageLoader(container)
        val backdrop = rememberLayerBackdrop()

        CompositionLocalProvider(LocalGlimpseBackdrop provides backdrop) {
            Scaffold(containerColor = Color.Transparent) { _ ->
                Box(modifier = Modifier.fillMaxSize().layerBackdrop(backdrop))

                GlassBottomSheet(
                    show = true,
                    backdrop = backdrop,
                    title = "微澜 · 快捷解析",
                    onDismissRequest = onDismiss
                ) { sheetPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 560.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(
                                top = 6.dp,
                                bottom = sheetPadding.calculateBottomPadding() + 18.dp
                            ),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (isExtracting) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                InfiniteProgressIndicator()
                                Text("正在解析分享作品与最高画质流...")
                            }
                        }

                        errorMsg?.let { msg ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFEF4444).copy(alpha = 0.12f))
                                    .padding(12.dp)
                            ) {
                                Text(text = msg, color = Color(0xFFDC2626), fontSize = 13.sp)
                            }
                        }

                        queuedNotice?.let { notice ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = "$notice（后台正在下载，关闭此弹窗不会中断）",
                                    color = MiuixTheme.colorScheme.primary,
                                    fontSize = 13.sp
                                )
                            }
                        }

                        parsedPost?.let { post ->
                            PostPreviewCard(
                                post = post,
                                settings = settings,
                                container = container,
                                onNavigateToSettings = null,
                                onEnqueuedFeedback = { queuedNotice = it }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            TextButton(
                                text = "关闭",
                                modifier = Modifier.weight(1f),
                                onClick = onDismiss
                            )
                            TextButton(
                                text = "进入微澜主界面",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    scope.launch { onOpenMainApp() }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
