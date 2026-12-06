package io.glimpse.app.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntSize
import top.yukonga.miuix.kmp.anim.DecelerateEasing
import top.yukonga.miuix.kmp.anim.folmeSpring

/**
 * 微澜统一物理动效曲线规范，复用 MiuiX Folme 阻尼弹簧与减速曲线，
 * 覆盖页面切换、容器尺寸变化、面板展开与微交互按压回弹。
 */
object GlimpseMotion {
    private val decelerate = DecelerateEasing()

    /**
     * 用于容器尺寸自适应（animateContentSize）的柔和物理弹簧。
     */
    fun <T> layoutSpring(): SpringSpec<T> = folmeSpring(damping = 0.88f, response = 0.34f)

    /**
     * 用于图标按压、选中态高亮与边框色切换的轻快物理弹簧。
     */
    fun <T> quickSpring(): SpringSpec<T> = folmeSpring(damping = 0.85f, response = 0.24f)

    /**
     * 方向感知的 Tab / 分页切换过渡（±6% 微滑 + 减速淡入淡出）。
     */
    fun pageTransition(forward: Boolean): ContentTransform {
        val dir = if (forward) 1 else -1
        return (slideInHorizontally(
            animationSpec = tween(durationMillis = 260, easing = decelerate),
            initialOffsetX = { (it * 0.06f * dir).toInt() }
        ) + fadeIn(
            animationSpec = tween(durationMillis = 220, easing = decelerate)
        )).togetherWith(
            slideOutHorizontally(
                animationSpec = tween(durationMillis = 200, easing = decelerate),
                targetOffsetX = { -(it * 0.04f * dir).toInt() }
            ) + fadeOut(
                animationSpec = tween(durationMillis = 160, easing = decelerate)
            )
        )
    }

    /**
     * 横幅、进度提示条与卡片面板平滑展开入场。
     */
    fun panelEnter(): EnterTransition =
        expandVertically(
            animationSpec = layoutSpring<IntSize>(),
            expandFrom = Alignment.Top
        ) + fadeIn(
            animationSpec = tween(durationMillis = 210, easing = decelerate)
        ) + scaleIn(
            animationSpec = quickSpring<Float>(),
            initialScale = 0.97f
        )

    /**
     * 横幅、进度提示条与卡片面板平滑收起退场。
     */
    fun panelExit(): ExitTransition =
        shrinkVertically(
            animationSpec = layoutSpring<IntSize>(),
            shrinkTowards = Alignment.Top
        ) + fadeOut(
            animationSpec = tween(durationMillis = 150, easing = decelerate)
        ) + scaleOut(
            animationSpec = tween(durationMillis = 150, easing = decelerate),
            targetScale = 0.97f
        )

    /**
     * 行内动态按钮（「清空」、「清理完成」）水平展开入场。
     */
    fun chipEnter(): EnterTransition =
        expandHorizontally(
            animationSpec = quickSpring<IntSize>(),
            expandFrom = Alignment.CenterHorizontally
        ) + fadeIn(
            animationSpec = tween(durationMillis = 180, easing = decelerate)
        ) + scaleIn(
            animationSpec = quickSpring<Float>(),
            initialScale = 0.90f
        )

    /**
     * 行内动态按钮水平收起退场。
     */
    fun chipExit(): ExitTransition =
        shrinkHorizontally(
            animationSpec = quickSpring<IntSize>(),
            shrinkTowards = Alignment.CenterHorizontally
        ) + fadeOut(
            animationSpec = tween(durationMillis = 140, easing = decelerate)
        ) + scaleOut(
            animationSpec = tween(durationMillis = 140, easing = decelerate),
            targetScale = 0.90f
        )
}
