package io.glimpse.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.glimpse.app.di.AppContainer
import io.glimpse.app.ui.GlimpseMotion
import io.glimpse.app.ui.glimpseCanvasBackground
import io.glimpse.core.database.DesktopSecureCredentialStore
import io.glimpse.core.media.DesktopFfmpegDetector
import io.glimpse.core.media.DesktopImageTranscoder
import io.glimpse.core.media.DesktopMediaStorage
import io.glimpse.core.media.DesktopMediaStreamMuxer
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.io.File

fun main() = application {
    val appDataDir = File(System.getProperty("user.home"), ".glimpse").apply { mkdirs() }
    val desktopBridge = DesktopPlatformBridge()
    lateinit var containerRef: AppContainer
    val baseOutputDirProvider = {
        val custom = runCatching {
            runBlocking { containerRef.settingsRepository.settings.first().customSaveDir }
        }.getOrDefault("")
        if (custom.isNotBlank()) File(custom) else File(System.getProperty("user.home"), "Pictures")
    }
    val ffmpegProvider = {
        val custom = runCatching {
            runBlocking { containerRef.settingsRepository.settings.first().ffmpegPath }
        }.getOrDefault("")
        DesktopFfmpegDetector.detect(custom)
    }

    containerRef = AppContainer(
        platformName = "Windows Desktop",
        appDataDir = appDataDir,
        credentialStore = DesktopSecureCredentialStore(File(appDataDir, "creds.enc")),
        imageTranscoder = DesktopImageTranscoder(ffmpegProvider),
        streamMuxer = DesktopMediaStreamMuxer(ffmpegProvider),
        mediaStorage = DesktopMediaStorage(baseOutputDirProvider),
        platformBridge = desktopBridge
    )

    val windowState = rememberWindowState(width = 1120.dp, height = 780.dp)
    val externalPasteRequests = remember { MutableSharedFlow<String>(extraBufferCapacity = 4) }
    val initialNavExpanded = remember {
        runCatching {
            runBlocking { containerRef.settingsRepository.settings.first().navigationRailExpanded }
        }.getOrDefault(true)
    }
    var currentTab by remember { mutableIntStateOf(0) }
    var isTextFieldFocused by remember { mutableStateOf(false) }

    val windowIcon = remember {
        runCatching {
            Thread.currentThread().contextClassLoader
                ?.getResourceAsStream("glimpse-icon.png")
                ?.use { BitmapPainter(it.readBytes().decodeToImageBitmap(), filterQuality = FilterQuality.High) }
        }.getOrNull()
    }
    val titleBarIcon = remember {
        runCatching {
            Thread.currentThread().contextClassLoader
                ?.getResourceAsStream("glimpse-icon-48.png")
                ?.use { BitmapPainter(it.readBytes().decodeToImageBitmap(), filterQuality = FilterQuality.Medium) }
        }.getOrNull()
    }

    Window(
        onCloseRequest = ::exitApplication,
        title = "微澜 · Glimpse",
        icon = windowIcon,
        undecorated = true,
        state = windowState,
        onPreviewKeyEvent = { event ->
            // 仅在首页且无输入框聚焦时拦截 Ctrl+V，避免抢占正常输入框粘贴
            if (event.type == KeyEventType.KeyDown &&
                event.isCtrlPressed &&
                event.key == Key.V &&
                currentTab == 0 &&
                !isTextFieldFocused
            ) {
                val clip = desktopBridge.readClipboardText()
                if (!clip.isNullOrBlank()) {
                    externalPasteRequests.tryEmit(clip)
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
    ) {
        // 窗口级链接拖拽监听
        DisposableEffect(window) {
            val prevTarget = window.dropTarget
            window.dropTarget = DropTarget(
                window,
                DnDConstants.ACTION_COPY,
                object : DropTargetAdapter() {
                    override fun drop(dtde: DropTargetDropEvent) {
                        runCatching {
                            dtde.acceptDrop(DnDConstants.ACTION_COPY)
                            val transferable = dtde.transferable
                            val droppedText = when {
                                transferable.isDataFlavorSupported(DataFlavor.stringFlavor) ->
                                    transferable.getTransferData(DataFlavor.stringFlavor) as? String
                                transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) -> {
                                    @Suppress("UNCHECKED_CAST")
                                    val files = transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                                    files?.firstOrNull()?.takeIf { it.isFile && it.length() < 16 * 1024 }
                                        ?.readText(Charsets.UTF_8)
                                }
                                else -> null
                            }
                            if (!droppedText.isNullOrBlank()) {
                                externalPasteRequests.tryEmit(droppedText)
                            }
                            dtde.dropComplete(true)
                        }.onFailure {
                            dtde.dropComplete(false)
                        }
                    }
                },
                true
            )
            onDispose {
                window.dropTarget = prevTarget
            }
        }

        GlimpseApp(
            container = containerRef,
            externalPasteRequests = externalPasteRequests,
            initialNavigationRailExpanded = initialNavExpanded,
            onStateChanged = { tab, focused ->
                currentTab = tab
                isTextFieldFocused = focused
            },
            desktopTitleBar = {
                WindowDraggableArea {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .background(glimpseCanvasBackground())
                            .padding(start = 16.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        (titleBarIcon ?: windowIcon)?.let { iconPainter ->
                            Image(
                                painter = iconPainter,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = "微澜 · Glimpse",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            WindowCaptionButton(
                                action = WindowCaptionAction.MINIMIZE,
                                onClick = { windowState.isMinimized = true }
                            )
                            WindowCaptionButton(
                                action = if (windowState.placement == WindowPlacement.Maximized) {
                                    WindowCaptionAction.RESTORE
                                } else {
                                    WindowCaptionAction.MAXIMIZE
                                },
                                onClick = {
                                    windowState.placement = if (windowState.placement == WindowPlacement.Maximized) {
                                        WindowPlacement.Floating
                                    } else {
                                        WindowPlacement.Maximized
                                    }
                                }
                            )
                            WindowCaptionButton(
                                action = WindowCaptionAction.CLOSE,
                                onClick = ::exitApplication
                            )
                        }
                    }
                }
            }
        )
    }
}

private enum class WindowCaptionAction {
    MINIMIZE,
    MAXIMIZE,
    RESTORE,
    CLOSE
}

/**
 * 统一规范化绘制的桌面窗口控制按钮，避免不同 Unicode 符号线宽和对齐不一致。
 */
@androidx.compose.runtime.Composable
private fun WindowCaptionButton(
    action: WindowCaptionAction,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    val surfaceColor = MiuixTheme.colorScheme.surface
    val isClose = action == WindowCaptionAction.CLOSE

    val containerBg by animateColorAsState(
        targetValue = when {
            isClose && isPressed -> Color(0xFFC42B1C)
            isClose && isHovered -> Color(0xFFE81123)
            isPressed -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f)
            isHovered -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
            else -> Color.Transparent
        },
        animationSpec = GlimpseMotion.quickSpring(),
        label = "caption_btn_bg"
    )
    val iconColor by animateColorAsState(
        targetValue = if (isClose && (isHovered || isPressed)) {
            Color.White
        } else if (isHovered || isPressed) {
            MiuixTheme.colorScheme.onSurface
        } else {
            MiuixTheme.colorScheme.onSurface.copy(alpha = 0.78f)
        },
        animationSpec = GlimpseMotion.quickSpring(),
        label = "caption_btn_icon"
    )
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.92f else 1f,
        animationSpec = GlimpseMotion.quickSpring(),
        label = "caption_btn_scale"
    )

    Box(
        modifier = Modifier
            .size(width = 36.dp, height = 28.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(RoundedCornerShape(8.dp))
            .background(containerBg)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(11.dp)) {
            val strokePx = 1.3.dp.toPx()
            val w = size.width
            val h = size.height
            when (action) {
                WindowCaptionAction.MINIMIZE -> {
                    val y = h / 2f
                    drawLine(
                        color = iconColor,
                        start = Offset(0.5f, y),
                        end = Offset(w - 0.5f, y),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round
                    )
                }

                WindowCaptionAction.MAXIMIZE -> {
                    val half = strokePx / 2f
                    drawRoundRect(
                        color = iconColor,
                        topLeft = Offset(half, half),
                        size = Size(w - strokePx, h - strokePx),
                        cornerRadius = CornerRadius(1.8.dp.toPx()),
                        style = Stroke(width = strokePx)
                    )
                }

                WindowCaptionAction.RESTORE -> {
                    val half = strokePx / 2f
                    val shift = 2.2.dp.toPx()
                    val boxW = w - shift - strokePx
                    val boxH = h - shift - strokePx
                    val radius = CornerRadius(1.6.dp.toPx())
                    // 后方错位窗口轮廓
                    drawRoundRect(
                        color = iconColor,
                        topLeft = Offset(shift + half, half),
                        size = Size(boxW, boxH),
                        cornerRadius = radius,
                        style = Stroke(width = strokePx)
                    )
                    // 前方主窗口轮廓（用背景色遮盖重影部分）
                    drawRoundRect(
                        color = if (containerBg == Color.Transparent) surfaceColor else containerBg,
                        topLeft = Offset(half, shift + half),
                        size = Size(boxW, boxH),
                        cornerRadius = radius
                    )
                    drawRoundRect(
                        color = iconColor,
                        topLeft = Offset(half, shift + half),
                        size = Size(boxW, boxH),
                        cornerRadius = radius,
                        style = Stroke(width = strokePx)
                    )
                }

                WindowCaptionAction.CLOSE -> {
                    val inset = 1.dp.toPx()
                    drawLine(
                        color = iconColor,
                        start = Offset(inset, inset),
                        end = Offset(w - inset, h - inset),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = iconColor,
                        start = Offset(w - inset, inset),
                        end = Offset(inset, h - inset),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}
