package io.glimpse.app.feature.downloads

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.glimpse.app.di.AppContainer
import io.glimpse.app.ui.GlimpseMotion
import io.glimpse.app.ui.LocalGlimpseSnackbarHostState
import io.glimpse.app.ui.component.BadgeTone
import io.glimpse.app.ui.component.MediaBadge
import io.glimpse.app.ui.component.formatBytes
import io.glimpse.core.database.DownloadHistoryEntry
import io.glimpse.core.database.DownloadTaskRecord
import io.glimpse.core.database.DownloadTaskStatus
import io.glimpse.core.model.StoredMediaLocation
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.anim.DecelerateEasing
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

@Composable
fun DownloadsScreen(
    container: AppContainer,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = LocalGlimpseSnackbarHostState.current
    val tasks by container.downloadManager.tasks.collectAsState(initial = emptyList())
    val history by container.downloadManager.history.collectAsState(initial = emptyList())
    var subTab by remember { mutableIntStateOf(0) }
    var actionNotice by remember { mutableStateOf<String?>(null) }
    var lastActionNotice by remember { mutableStateOf("") }
    actionNotice?.let { lastActionNotice = it }

    LaunchedEffect(actionNotice) {
        val msg = actionNotice ?: return@LaunchedEffect
        if (snackbarHostState != null) {
            actionNotice = null
            snackbarHostState.showSnackbar(message = msg)
        }
    }

    val activeTasks = remember(tasks) {
        tasks.filter { it.status != DownloadTaskStatus.COMPLETED }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding() + 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val tabLabels = listOf("进行中 (${activeTasks.size})", "已完成 (${history.size})")
            val tabBackdrop = rememberLayerBackdrop()
            Box(modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clip(RoundedCornerShape(24.dp))
                        .layerBackdrop(tabBackdrop)
                        .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                )
                GlassSegmentedTabRow(
                    tabs = tabLabels,
                    selectedIndex = subTab,
                    onSelect = { subTab = it },
                    backdrop = tabBackdrop,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            AnimatedVisibility(
                visible = subTab == 1 && history.isNotEmpty(),
                enter = GlimpseMotion.chipEnter(),
                exit = GlimpseMotion.chipExit()
            ) {
                TextButton(
                    text = "清理完成",
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    onClick = {
                        scope.launch {
                            container.historyRepository.clearAll()
                            container.taskRepository.clearCompleted()
                            actionNotice = "已清理已完成记录（不会删除已保存的媒体文件）"
                        }
                    },
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = actionNotice != null && snackbarHostState == null,
            enter = GlimpseMotion.panelEnter(),
            exit = GlimpseMotion.panelExit()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(text = lastActionNotice, fontSize = 12.sp, color = MiuixTheme.colorScheme.primary)
            }
        }

        AnimatedContent(
            targetState = subTab,
            transitionSpec = {
                GlimpseMotion.pageTransition(forward = targetState > initialState)
            },
            modifier = Modifier.fillMaxSize(),
            label = "downloads_subtab_transition"
        ) { currentSubTab ->
            if (currentSubTab == 0) {
                if (activeTasks.isEmpty()) {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "暂无进行中的下载任务",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .overScrollVertical(),
                        contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(activeTasks, key = { it.taskId }) { task ->
                            ActiveTaskCard(
                                task = task,
                                onPause = { container.downloadManager.pause(task.taskId) },
                                onRetry = { container.downloadManager.retry(task.taskId) },
                                onCancel = { container.downloadManager.cancel(task.taskId) },
                                onRemove = { scope.launch { container.taskRepository.deleteById(task.taskId) } },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }
            } else {
                if (history.isEmpty()) {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "暂无已完成的下载历史（SQLite 去重表为空）",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .overScrollVertical(),
                        contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(history, key = { it.dedupKey }) { entry ->
                            CompletedHistoryCard(
                                entry = entry,
                                onOpen = {
                                    container.platformBridge.openOrRevealLocation(entry.location)
                                        .onSuccess { actionNotice = it }
                                        .onFailure { actionNotice = "无法打开：${it.message}" }
                                },
                                onDeleteRecord = {
                                    scope.launch { container.historyRepository.deleteByDedupKey(entry.dedupKey) }
                                },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveTaskCard(
    task: DownloadTaskRecord,
    onPause: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tone = when (task.status) {
        DownloadTaskStatus.FAILED -> BadgeTone.WARNING
        DownloadTaskStatus.POST_PROCESSING, DownloadTaskStatus.SAVING -> BadgeTone.ACCENT_GREEN
        DownloadTaskStatus.DOWNLOADING -> BadgeTone.PRIMARY
        else -> BadgeTone.NEUTRAL
    }
    val statusText = when (task.status) {
        DownloadTaskStatus.QUEUED -> "排队中"
        DownloadTaskStatus.DOWNLOADING -> "下载中"
        DownloadTaskStatus.POST_PROCESSING -> "封装/混流中"
        DownloadTaskStatus.SAVING -> "写入相册/目录"
        DownloadTaskStatus.PAUSED -> "已暂停"
        DownloadTaskStatus.FAILED -> "失败"
        DownloadTaskStatus.CANCELLED -> "已取消"
        DownloadTaskStatus.COMPLETED -> "已完成"
    }

    GlassCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .animateContentSize(animationSpec = GlimpseMotion.layoutSpring()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = task.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                MediaBadge(text = statusText, tone = tone)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${task.qualityLabel} · ${task.stageMessage}",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (task.totalBytes > 0L) {
                    Text(
                        text = "${formatBytes(task.downloadedBytes)} / ${formatBytes(task.totalBytes)}",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            }

            if (task.status == DownloadTaskStatus.DOWNLOADING ||
                task.status == DownloadTaskStatus.POST_PROCESSING ||
                task.status == DownloadTaskStatus.SAVING
            ) {
                val animatedProgress by animateFloatAsState(
                    targetValue = task.progress,
                    animationSpec = tween(durationMillis = 220, easing = DecelerateEasing()),
                    label = "task_progress"
                )
                LinearProgressIndicator(
                    progress = if (task.totalBytes > 0L) animatedProgress else null,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            task.errorMessage?.let { err ->
                Text(
                    text = err,
                    fontSize = 11.sp,
                    color = Color(0xFFDC2626),
                    maxLines = 2
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (task.status) {
                    DownloadTaskStatus.QUEUED,
                    DownloadTaskStatus.DOWNLOADING -> {
                        TextButton(text = "暂停", onClick = onPause)
                        Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                        TextButton(text = "取消", onClick = onCancel)
                    }
                    DownloadTaskStatus.PAUSED,
                    DownloadTaskStatus.FAILED,
                    DownloadTaskStatus.CANCELLED -> {
                        TextButton(
                            text = "重试",
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = onRetry
                        )
                        Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                        TextButton(text = "移除", onClick = onRemove)
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun CompletedHistoryCard(
    entry: DownloadHistoryEntry,
    onOpen: () -> Unit,
    onDeleteRecord: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pathSummary = when (val loc = entry.location) {
        is StoredMediaLocation.ContentUri -> "已入库系统相册 (${loc.uri})"
        is StoredMediaLocation.FilePath -> loc.path
    }
    val openLabel = when (entry.location) {
        is StoredMediaLocation.ContentUri -> "打开预览"
        is StoredMediaLocation.FilePath -> "在资源管理器中显示"
    }

    GlassCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .animateContentSize(animationSpec = GlimpseMotion.layoutSpring()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = entry.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                MediaBadge(text = entry.qualityLabel, tone = BadgeTone.ACCENT_GREEN)
            }

            Text(
                text = pathSummary,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(text = "删除记录", onClick = onDeleteRecord)
                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                TextButton(
                    text = openLabel,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = onOpen
                )
            }
        }
    }
}
