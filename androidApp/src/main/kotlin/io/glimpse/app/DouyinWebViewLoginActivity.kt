package io.glimpse.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import io.glimpse.core.network.GlimpseHttpClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * Android 端内置抖音网页登录与 Cookie 提取页面：
 * 主动伪装桌面 Chrome UA（与解析器 `DEFAULT_WEB_USER_AGENT` 一致）并拦截非 http(s) 唤端协议，
 * 避免被重定向到移动端白屏引导页；登录后通过 CookieManager.flush() 合并提取完整 Cookie。
 */
class DouyinWebViewLoginActivity : ComponentActivity() {
    private var webViewRef: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        enableHighRefreshRate()

        setContent {
            val isDark = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            var pageTitle by remember { mutableStateOf("登录抖音网页版以提取 Cookie") }
            var syncingUifid by remember { mutableStateOf(false) }
            var hasVisitedMainSite by remember { mutableStateOf(false) }

            MiuixTheme(colors = if (isDark) darkColorScheme() else lightColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                text = "取消",
                                onClick = {
                                    syncingUifid = false
                                    deliverResult(null)
                                    finish()
                                }
                            )
                            Text(
                                text = pageTitle.take(20),
                                maxLines = 1,
                                modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                            )
                            TextButton(
                                text = "刷新",
                                onClick = { webViewRef?.reload() }
                            )
                            TextButton(
                                text = if (syncingUifid) "跳过同步" else "提取 Cookie",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    val merged = extractMergedDouyinCookies()
                                    val hasUifid = merged?.contains("UIFID=") == true ||
                                        merged?.contains("UIFID_TEMP=") == true
                                    if (!merged.isNullOrBlank() && !hasUifid && !hasVisitedMainSite && !syncingUifid) {
                                        syncingUifid = true
                                        hasVisitedMainSite = true
                                        pageTitle = "正在同步抖音主站凭证 (UIFID)..."
                                        webViewRef?.loadUrl("https://www.douyin.com/")
                                    } else {
                                        syncingUifid = false
                                        deliverResult(merged)
                                        finish()
                                    }
                                }
                            )
                        }

                        AndroidView(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    val cookieMgr = CookieManager.getInstance()
                                    cookieMgr.setAcceptCookie(true)
                                    cookieMgr.setAcceptThirdPartyCookies(this, true)

                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.databaseEnabled = true
                                    settings.useWideViewPort = true
                                    settings.loadWithOverviewMode = true
                                    settings.setSupportZoom(true)
                                    settings.builtInZoomControls = true
                                    settings.displayZoomControls = false
                                    settings.javaScriptCanOpenWindowsAutomatically = true
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    settings.userAgentString = GlimpseHttpClient.DEFAULT_WEB_USER_AGENT

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                            // 拦截 snssdk1128://、bytedance://、intent:// 等外部唤端协议，防止跳离或白屏
                                            return scheme != "http" && scheme != "https"
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            if (syncingUifid && url != null && url.contains("www.douyin.com")) {
                                                view?.postDelayed({
                                                    if (!isFinishing && !isDestroyed && syncingUifid) {
                                                        syncingUifid = false
                                                        deliverResult(extractMergedDouyinCookies())
                                                        finish()
                                                    }
                                                }, 2500L)
                                            }
                                        }
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onReceivedTitle(view: WebView?, title: String?) {
                                            if (!title.isNullOrBlank()) pageTitle = title
                                        }
                                    }
                                    loadUrl("https://creator.douyin.com/")
                                    webViewRef = this
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        webViewRef?.destroy()
        webViewRef = null
        pendingCallback = null
        super.onDestroy()
    }

    private fun extractMergedDouyinCookies(): String? {
        val mgr = CookieManager.getInstance()
        mgr.flush()
        val merged = LinkedHashMap<String, String>()
        listOf(
            "https://creator.douyin.com",
            "https://iesdouyin.com",
            "https://m.douyin.com",
            "https://www.douyin.com"
        ).forEach { domainUrl ->
            val raw = mgr.getCookie(domainUrl).orEmpty()
            raw.split(';').forEach { segment ->
                val part = segment.trim()
                val eq = part.indexOf('=')
                if (eq > 0) {
                    val k = part.substring(0, eq).trim()
                    val v = part.substring(eq + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        merged[k] = v
                    }
                }
            }
        }
        return if (merged.isEmpty()) null else merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun deliverResult(cookie: String?) {
        val cb = pendingCallback
        pendingCallback = null
        cb?.invoke(cookie)
    }

    companion object {
        @Volatile
        var pendingCallback: ((String?) -> Unit)? = null
    }
}
