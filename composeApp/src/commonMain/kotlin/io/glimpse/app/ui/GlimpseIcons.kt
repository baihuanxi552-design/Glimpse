package io.glimpse.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 应用内自包含的导航栏矢量图标集合，避免依赖版本间存在类名迁移的外部图标库。
 * 统一采用 24dp 画布与圆角描边风格，自动适配 GlassNavigationBar / GlassNavigationRail 着色。
 */
object GlimpseIcons {

    /**
     * 首页解析图标（圆角房屋轮廓）。
     */
    val Home: ImageVector by lazy {
        ImageVector.Builder(
            name = "GlimpseHome",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // 屋顶轮廓
                moveTo(3f, 10.5f)
                lineTo(12f, 3.5f)
                lineTo(21f, 10.5f)
                // 房屋主体
                moveTo(5.5f, 9f)
                lineTo(5.5f, 19.2f)
                quadTo(5.5f, 20.5f, 6.8f, 20.5f)
                lineTo(17.2f, 20.5f)
                quadTo(18.5f, 20.5f, 18.5f, 19.2f)
                lineTo(18.5f, 9f)
                // 中央门框
                moveTo(9.75f, 20.5f)
                lineTo(9.75f, 14.7f)
                quadTo(9.75f, 13.5f, 10.95f, 13.5f)
                lineTo(13.05f, 13.5f)
                quadTo(14.25f, 13.5f, 14.25f, 14.7f)
                lineTo(14.25f, 20.5f)
            }
        }.build()
    }

    /**
     * 下载管理图标（向下箭头与底部托盘）。
     */
    val Downloads: ImageVector by lazy {
        ImageVector.Builder(
            name = "GlimpseDownloads",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // 向下箭杆与箭头
                moveTo(12f, 4f)
                lineTo(12f, 15.2f)
                moveTo(7.5f, 11f)
                lineTo(12f, 15.5f)
                lineTo(16.5f, 11f)
                // 底部托盘
                moveTo(4.5f, 16.2f)
                lineTo(4.5f, 18.5f)
                quadTo(4.5f, 20f, 6f, 20f)
                lineTo(18f, 20f)
                quadTo(19.5f, 20f, 19.5f, 18.5f)
                lineTo(19.5f, 16.2f)
            }
        }.build()
    }

    /**
     * 设置中心图标（对称六齿圆角齿轮与中心孔）。
     */
    val Settings: ImageVector by lazy {
        ImageVector.Builder(
            name = "GlimpseSettings",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // 六齿对称齿轮外框
                moveTo(9.81f, 5.25f)
                lineTo(10.53f, 2.71f)
                lineTo(13.47f, 2.71f)
                lineTo(14.19f, 5.25f)
                lineTo(16.75f, 6.72f)
                lineTo(19.30f, 6.09f)
                lineTo(20.78f, 8.63f)
                lineTo(18.94f, 10.52f)
                lineTo(18.94f, 13.48f)
                lineTo(20.78f, 15.37f)
                lineTo(19.30f, 17.91f)
                lineTo(16.75f, 17.28f)
                lineTo(14.19f, 18.75f)
                lineTo(13.47f, 21.29f)
                lineTo(10.53f, 21.29f)
                lineTo(9.81f, 18.75f)
                lineTo(7.25f, 17.28f)
                lineTo(4.70f, 17.91f)
                lineTo(3.22f, 15.37f)
                lineTo(5.06f, 13.48f)
                lineTo(5.06f, 10.52f)
                lineTo(3.22f, 8.63f)
                lineTo(4.70f, 6.09f)
                lineTo(7.25f, 6.72f)
                close()
                // 齿轮中心圆孔
                moveTo(14.9f, 12f)
                arcTo(
                    horizontalEllipseRadius = 2.9f,
                    verticalEllipseRadius = 2.9f,
                    theta = 0f,
                    isMoreThanHalf = true,
                    isPositiveArc = true,
                    x1 = 9.1f,
                    y1 = 12f
                )
                arcTo(
                    horizontalEllipseRadius = 2.9f,
                    verticalEllipseRadius = 2.9f,
                    theta = 0f,
                    isMoreThanHalf = true,
                    isPositiveArc = true,
                    x1 = 14.9f,
                    y1 = 12f
                )
                close()
            }
        }.build()
    }

    /**
     * 外观调色板图标（顶栏主题快捷入口）。
     */
    val Palette: ImageVector by lazy {
        ImageVector.Builder(
            name = "GlimpsePalette",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3.2f)
                curveTo(7.1f, 3.2f, 3.2f, 7.1f, 3.2f, 12f)
                curveTo(3.2f, 16.9f, 7.1f, 20.8f, 12f, 20.8f)
                curveTo(13.5f, 20.8f, 14.6f, 19.8f, 14.6f, 18.4f)
                curveTo(14.6f, 17.8f, 14.3f, 17.3f, 14.0f, 16.9f)
                curveTo(13.7f, 16.5f, 13.5f, 16.1f, 13.5f, 15.6f)
                curveTo(13.5f, 14.5f, 14.4f, 13.7f, 15.5f, 13.7f)
                lineTo(17.5f, 13.7f)
                curveTo(19.4f, 13.7f, 20.8f, 12.2f, 20.8f, 10.3f)
                curveTo(20.8f, 6.2f, 16.9f, 3.2f, 12f, 3.2f)
                close()
                // 取色孔点缀
                moveTo(8.3f, 10.4f)
                lineTo(8.35f, 10.4f)
                moveTo(11.3f, 7.7f)
                lineTo(11.35f, 7.7f)
                moveTo(15.2f, 8.7f)
                lineTo(15.25f, 8.7f)
            }
        }.build()
    }
}
