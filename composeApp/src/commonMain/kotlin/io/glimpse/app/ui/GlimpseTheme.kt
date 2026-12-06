package io.glimpse.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import io.glimpse.core.database.AppSettings
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

/**
 * 全应用统一的 MiuiX 0.9.5 原生 Snackbar 宿主通道。
 */
val LocalGlimpseSnackbarHostState = staticCompositionLocalOf<SnackbarHostState?> { null }

/**
 * 内置主题预设色系（包含系统壁纸莫奈取色与多套精选主题种子色）。
 */
enum class GlimpseThemePreset(
    val id: String,
    val label: String,
    val seedColor: Color?
) {
    MONET_WALLPAPER("MONET_WALLPAPER", "系统莫奈", null),
    GLIMPSE_BLUE("GLIMPSE_BLUE", "微澜海蓝", Color(0xFF3482FF)),
    BAMBOO_GREEN("BAMBOO_GREEN", "翠竹青绿", Color(0xFF1F9D6B)),
    CORAL_SUNSET("CORAL_SUNSET", "落日珊瑚", Color(0xFFE86446)),
    LAVENDER_MIST("LAVENDER_MIST", "薰衣草紫", Color(0xFF7B5CE6)),
    AMBER_GOLD("AMBER_GOLD", "琥珀暖金", Color(0xFFD98A1C)),
    ROSE_CRIMSON("ROSE_CRIMSON", "玫瑰绯红", Color(0xFFD94378)),
    SLATE_GRAPHITE("SLATE_GRAPHITE", "钛灰极简", Color(0xFF5A6B7C)),
    CUSTOM("CUSTOM", "自定义色", null);

    companion object {
        fun fromId(id: String): GlimpseThemePreset =
            entries.firstOrNull { it.id == id } ?: GLIMPSE_BLUE
    }
}

/**
 * 外观与明暗模式选项（同时支持经典与莫奈动态模式）。
 */
enum class GlimpseThemeModeOption(
    val id: String,
    val label: String,
    val baseMode: ColorSchemeMode,
    val monetMode: ColorSchemeMode
) {
    SYSTEM("SYSTEM", "跟随系统", ColorSchemeMode.System, ColorSchemeMode.MonetSystem),
    LIGHT("LIGHT", "浅色模式", ColorSchemeMode.Light, ColorSchemeMode.MonetLight),
    DARK("DARK", "深色模式", ColorSchemeMode.Dark, ColorSchemeMode.MonetDark),
    MONET_SYSTEM("MONET_SYSTEM", "莫奈·跟随系统", ColorSchemeMode.MonetSystem, ColorSchemeMode.MonetSystem),
    MONET_LIGHT("MONET_LIGHT", "莫奈·浅色", ColorSchemeMode.MonetLight, ColorSchemeMode.MonetLight),
    MONET_DARK("MONET_DARK", "莫奈·深色", ColorSchemeMode.MonetDark, ColorSchemeMode.MonetDark);

    companion object {
        fun fromId(id: String): GlimpseThemeModeOption =
            entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

/**
 * 莫奈调色盘风格算法选项（基于 MiuiX 0.9.5 Spec2025 动态色彩引擎）。
 */
enum class GlimpsePaletteStyleOption(
    val id: String,
    val label: String,
    val style: ThemePaletteStyle
) {
    TONAL_SPOT("TONAL_SPOT", "标准均衡", ThemePaletteStyle.TonalSpot),
    VIBRANT("VIBRANT", "鲜艳生动", ThemePaletteStyle.Vibrant),
    EXPRESSIVE("EXPRESSIVE", "艺术表现", ThemePaletteStyle.Expressive),
    NEUTRAL("NEUTRAL", "柔和中性", ThemePaletteStyle.Neutral),
    MONOCHROME("MONOCHROME", "极简黑白", ThemePaletteStyle.Monochrome),
    FIDELITY("FIDELITY", "忠实原色", ThemePaletteStyle.Fidelity);

    companion object {
        fun fromId(id: String): GlimpsePaletteStyleOption =
            entries.firstOrNull { it.id == id } ?: TONAL_SPOT
    }
}

/**
 * 根据持久化的用户设置构建响应式的 MiuiX [ThemeController]：
 * - 选择「系统莫奈」时在 Android 12+ 自动提取壁纸配色（桌面端柔和回退）；
 * - 选择任意预设色或自定义色时，结合 Spec2025 动态调色风格生成完整协调主题色板。
 */
@Composable
fun rememberGlimpseThemeController(settings: AppSettings): ThemeController {
    val preset = GlimpseThemePreset.fromId(settings.themePreset)
    val modeOpt = GlimpseThemeModeOption.fromId(settings.themeMode)
    val paletteOpt = GlimpsePaletteStyleOption.fromId(settings.themePaletteStyle)
    val customColor = Color(settings.themeCustomColorArgb.toInt())

    val isDefaultStaticBlue = preset == GlimpseThemePreset.GLIMPSE_BLUE &&
        (modeOpt == GlimpseThemeModeOption.SYSTEM ||
            modeOpt == GlimpseThemeModeOption.LIGHT ||
            modeOpt == GlimpseThemeModeOption.DARK)

    val effectiveMode = if (isDefaultStaticBlue) modeOpt.baseMode else modeOpt.monetMode
    val effectiveKeyColor: Color? = when {
        preset == GlimpseThemePreset.MONET_WALLPAPER -> null
        preset == GlimpseThemePreset.CUSTOM -> customColor
        isDefaultStaticBlue -> null
        else -> preset.seedColor
    }

    return remember(effectiveMode, effectiveKeyColor, paletteOpt.style) {
        ThemeController(
            colorSchemeMode = effectiveMode,
            keyColor = effectiveKeyColor,
            colorSpec = ThemeColorSpec.Spec2025,
            paletteStyle = paletteOpt.style
        )
    }
}

/**
 * 计算全应用页面主画布底色：
 * - 浅色模式（包括经典浅色与莫奈浅色）将过浅的 #F7F7F7 适度压深为柔和雾灰并融合微量主题色调，
 *   确保纯白/半透液态玻璃卡片与页面背景之间拥有明确舒适的层级分区对比度；
 * - 深色模式直接使用系统深色 surface。
 */
@Composable
fun glimpseCanvasBackground(): Color {
    val cs = MiuixTheme.colorScheme
    return if (cs.surface.luminance() > 0.5f) {
        val neutralMuted = lerp(cs.surface, cs.onSurface, 0.055f)
        lerp(neutralMuted, cs.primary, 0.025f)
    } else {
        cs.surface
    }
}
