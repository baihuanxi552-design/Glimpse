package io.glimpse.app.platform

import io.glimpse.core.model.Platform
import io.glimpse.core.model.StoredMediaLocation
import io.glimpse.extractor.douyin.DouyinBrowserDetailFetcher

/**
 * 双端系统交互桥接接口（屏蔽 Android 与 Windows 桌面端差异）。
 */
interface PlatformBridge {
    /** 读取系统剪贴板纯文本 */
    fun readClipboardText(): String?

    /** Android 调用系统相册/播放器打开；Windows 调用资源管理器 /select, 精准定位 */
    fun openOrRevealLocation(location: StoredMediaLocation): Result<String>

    /** 选择自定义保存目录（桌面端弹出目录选择器，Android 返回 null 使用系统相册公共目录） */
    fun pickSaveDirectory(initialPath: String): String?

    /** 从本地文件选择并读取 Netscape cookies.txt 文本 */
    fun pickCookiesTxtContent(): String?

    /** 探测本机可用的 FFmpeg 路径（Android 返回 null） */
    fun detectFfmpegPath(configured: String): String?

    /** 是否支持内置 WebView 网页登录自动提取 Cookie */
    val supportsWebViewLogin: Boolean

    /** 启动平台内置 WebView 登录并回调提取到的 Cookie */
    fun launchWebViewCookieLogin(platform: Platform = Platform.DOUYIN, onResult: (String?) -> Unit)

    /** 创建抖音浏览器内核详情抓取桥接（用于绕过 Argus 动态签名风控） */
    fun createDouyinBrowserFetcher(appDataDirPath: String): DouyinBrowserDetailFetcher? = null
}
