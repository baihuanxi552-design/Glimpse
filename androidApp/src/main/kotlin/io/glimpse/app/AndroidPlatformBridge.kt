package io.glimpse.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.glimpse.app.platform.PlatformBridge
import io.glimpse.core.model.Platform
import io.glimpse.core.model.StoredMediaLocation
import io.glimpse.extractor.douyin.DouyinBrowserDetailFetcher

/**
 * Android 端平台桥接实现：
 * - 读取系统剪贴板；
 * - 基于 MediaStore ContentUri 唤起系统相册/播放器查看成品（含实况图长按播放）；
 * - 拉起原生 WebView 登录页提取抖音 Cookie。
 */
class AndroidPlatformBridge(
    private val context: Context
) : PlatformBridge {
    override val supportsWebViewLogin: Boolean = true

    override fun readClipboardText(): String? = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = cm?.primaryClip ?: return@runCatching null
        if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString() else null
    }.getOrNull()

    override fun openOrRevealLocation(location: StoredMediaLocation): Result<String> = runCatching {
        when (location) {
            is StoredMediaLocation.ContentUri -> {
                val uri = Uri.parse(location.uri)
                val mime = context.contentResolver.getType(uri) ?: "*/*"
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(intent)
                "已打开系统相册/播放器"
            }
            is StoredMediaLocation.FilePath -> {
                error("Android 分区存储应使用 ContentUri 打开：${location.path}")
            }
        }
    }

    override fun pickSaveDirectory(initialPath: String): String? = null

    override fun pickCookiesTxtContent(): String? = null

    override fun detectFfmpegPath(configured: String): String? = null

    override fun launchWebViewCookieLogin(platform: Platform, onResult: (String?) -> Unit) {
        when (platform) {
            Platform.X -> {
                XWebViewLoginActivity.pendingCallback = onResult
                val intent = Intent(context, XWebViewLoginActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            else -> {
                DouyinWebViewLoginActivity.pendingCallback = onResult
                val intent = Intent(context, DouyinWebViewLoginActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }

    override fun createDouyinBrowserFetcher(appDataDirPath: String): DouyinBrowserDetailFetcher =
        AndroidDouyinWebViewFetcher(context)
}
