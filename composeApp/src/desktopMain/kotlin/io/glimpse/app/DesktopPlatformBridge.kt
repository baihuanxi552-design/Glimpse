package io.glimpse.app

import io.glimpse.app.platform.PlatformBridge
import io.glimpse.core.media.DesktopFfmpegDetector
import io.glimpse.core.model.Platform
import io.glimpse.core.model.StoredMediaLocation
import io.glimpse.extractor.douyin.DouyinBrowserDetailFetcher
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.io.File
import javax.swing.JFileChooser
import javax.swing.UIManager
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Windows 桌面端平台桥接实现：
 * - AWT 剪贴板读取；
 * - explorer.exe /select, 精准定位（支持中文与空格路径，文件不存在时回退打开父目录并提示）；
 * - 系统风格目录/文件选择器；
 * - 本机 FFmpeg 探测。
 */
class DesktopPlatformBridge : PlatformBridge {
    override val supportsWebViewLogin: Boolean = false

    override fun readClipboardText(): String? = runCatching {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            clipboard.getData(DataFlavor.stringFlavor) as? String
        } else {
            null
        }
    }.getOrNull()

    override fun openOrRevealLocation(location: StoredMediaLocation): Result<String> = runCatching {
        val rawPath = when (location) {
            is StoredMediaLocation.FilePath -> location.path
            is StoredMediaLocation.ContentUri -> location.uri
        }
        val target = File(rawPath).canonicalFile
        if (target.exists()) {
            ProcessBuilder("explorer.exe", "/select,${target.absolutePath}").start()
            "已在资源管理器中定位：${target.name}"
        } else {
            val existingParent = findFirstExistingParent(target)
                ?: error("目标文件及父目录均不存在：$rawPath")
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(existingParent)
            } else {
                ProcessBuilder("explorer.exe", existingParent.absolutePath).start()
            }
            "原文件已被移动或删除，已打开上级目录：${existingParent.absolutePath}"
        }
    }

    override fun pickSaveDirectory(initialPath: String): String? = runCatching {
        initSystemLaf()
        val chooser = JFileChooser(
            File(initialPath).takeIf { it.isDirectory }
                ?: File(System.getProperty("user.home"), "Pictures")
        ).apply {
            dialogTitle = "选择微澜下载保存根目录"
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isAcceptAllFileFilterUsed = false
        }
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile?.absolutePath
        } else {
            null
        }
    }.getOrNull()

    override fun pickCookiesTxtContent(): String? = runCatching {
        initSystemLaf()
        val chooser = JFileChooser(File(System.getProperty("user.home"))).apply {
            dialogTitle = "选择 Netscape cookies.txt 文件"
            fileSelectionMode = JFileChooser.FILES_ONLY
            fileFilter = FileNameExtensionFilter("Cookie 文本文件 (*.txt)", "txt")
        }
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile?.takeIf { it.isFile }?.readText(Charsets.UTF_8)
        } else {
            null
        }
    }.getOrNull()

    override fun detectFfmpegPath(configured: String): String? =
        DesktopFfmpegDetector.detect(configured)

    override fun launchWebViewCookieLogin(platform: Platform, onResult: (String?) -> Unit) {
        onResult(null)
    }

    override fun createDouyinBrowserFetcher(appDataDirPath: String): DouyinBrowserDetailFetcher =
        DesktopDouyinCdpFetcher(appDataDirPath)

    private fun findFirstExistingParent(file: File): File? {
        var cur: File? = file.parentFile
        while (cur != null) {
            if (cur.exists() && cur.isDirectory) return cur
            cur = cur.parentFile
        }
        return null
    }

    private fun initSystemLaf() {
        runCatching {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
        }
    }
}
