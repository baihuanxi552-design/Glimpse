package io.glimpse.app.ui

import androidx.compose.runtime.staticCompositionLocalOf
import top.yukonga.miuix.kmp.blur.Backdrop

/**
 * 全局共享的 MiuiX LayerBackdrop，供内层页面的 GlassCard、GlassBottomSheet、
 * GlassDialog 与 GlassSegmentedTabRow 采样背景并渲染实时液态玻璃效果。
 */
val LocalGlimpseBackdrop = staticCompositionLocalOf<Backdrop?> { null }
