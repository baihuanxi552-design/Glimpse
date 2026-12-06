package io.glimpse.app

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

/**
 * 在支持的设备上显式请求当前物理分辨率下最高刷新率显示模式，
 * 避免高刷手机（如 120Hz / 144Hz）将未声明高刷偏好的 Compose 应用锁定在 60Hz。
 */
internal fun Activity.enableHighRefreshRate() {
    runCatching {
        val displayFromActivity = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { display }.getOrNull()
        } else {
            null
        }
        val displayFromManager = (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        val targetDisplay = displayFromActivity
            ?: displayFromManager
            ?: windowManager.defaultDisplay
            ?: return@runCatching

        val currentMode = targetDisplay.mode ?: return@runCatching
        val bestMode = targetDisplay.supportedModes
            .filter { mode ->
                mode.physicalWidth == currentMode.physicalWidth &&
                    mode.physicalHeight == currentMode.physicalHeight
            }
            .maxByOrNull { it.refreshRate }
            ?: return@runCatching

        val lp = window.attributes
        var changed = false
        if (lp.preferredDisplayModeId != bestMode.modeId) {
            lp.preferredDisplayModeId = bestMode.modeId
            changed = true
        }
        if (lp.preferredRefreshRate != bestMode.refreshRate) {
            lp.preferredRefreshRate = bestMode.refreshRate
            changed = true
        }
        if (changed) {
            window.attributes = lp
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                window.isFrameRatePowerSavingsBalanced = false
            }
        }
    }
}
