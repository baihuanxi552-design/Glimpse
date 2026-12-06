package io.glimpse.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Message
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.glimpse.extractor.x.XCookieUtils
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * Android 端内置 X（Twitter）网页登录与 Cookie 提取页面：
 * - 使用单一原生 FrameLayout 同步挂载主 WebView 与 OAuth 弹窗 WebView，确保 `resultMsg.sendToTarget()` 前弹窗已附着到窗口；
 * - 完整保留 `window.opener` 与 `window.close()` 回调，兼容 Google / Apple OAuth；
 * - 内置脱敏 `GlimpseXLogin` 诊断日志（仅打印域名与路径，不记录 query token / Cookie 明文）。
 */
class XWebViewLoginActivity : ComponentActivity() {
    private var hostContainerRef: FrameLayout? = null
    private var webViewRef: WebView? = null
    private var popupWebViewRef: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        enableHighRefreshRate()

        setContent {
            val isDark = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            var pageTitle by remember { mutableStateOf("登录 X (Twitter) 提取 Cookie") }
            var statusHint by remember { mutableStateOf<String?>(null) }
            var loadProgress by remember { mutableIntStateOf(0) }
            var hasPopup by remember { mutableStateOf(false) }
            var canGoBack by remember { mutableStateOf(false) }

            fun closePopupWindow() {
                val activePopup = popupWebViewRef
                popupWebViewRef = null
                hasPopup = false
                activePopup?.let { wv ->
                    Log.d(TAG, "closePopupWindow: destroying popup")
                    runCatching {
                        hostContainerRef?.removeView(wv)
                        wv.stopLoading()
                        wv.destroy()
                    }
                }
                canGoBack = webViewRef?.canGoBack() == true
            }

            BackHandler(enabled = hasPopup || canGoBack) {
                val activePopup = popupWebViewRef
                if (activePopup != null) {
                    if (activePopup.canGoBack()) {
                        activePopup.goBack()
                    } else {
                        closePopupWindow()
                    }
                } else {
                    webViewRef?.goBack()
                }
            }

            MiuixTheme(colors = if (isDark) darkColorScheme() else lightColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .imePadding()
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
                                    closePopupWindow()
                                    deliverResult(null)
                                    finish()
                                }
                            )
                            Text(
                                text = (statusHint ?: pageTitle).take(22),
                                maxLines = 1,
                                modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                            )
                            TextButton(
                                text = "刷新",
                                onClick = { (popupWebViewRef ?: webViewRef)?.reload() }
                            )
                            TextButton(
                                text = "提取 Cookie",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    val merged = extractMergedXCookies()
                                    val authPair = XCookieUtils.extractAuthPair(merged)
                                    if (authPair != null) {
                                        closePopupWindow()
                                        deliverResult(authPair.rawCookie)
                                        finish()
                                    } else {
                                        val missing = XCookieUtils.missingRequiredFields(merged)
                                        statusHint = "尚未完成登录（缺少 ${missing.joinToString("/")}）"
                                    }
                                }
                            )
                        }

                        if (loadProgress in 1..99) {
                            LinearProgressIndicator(
                                progress = loadProgress / 100f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp)
                            )
                        }

                        AndroidView(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            factory = { ctx ->
                                val container = FrameLayout(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                }
                                hostContainerRef = container

                                val mainWebView = WebView(ctx).apply {
                                    configureWebView(this)
                                    webViewClient = buildDiagnosticWebViewClient(
                                        isPopup = false,
                                        onPageDone = { url ->
                                            canGoBack = (popupWebViewRef?.canGoBack() ?: canGoBack())
                                            evaluateJavascript(
                                                "window.dispatchEvent(new Event('resize'));",
                                                null
                                            )
                                            checkAuthCookieStatus(url) { hint -> statusHint = hint }
                                        }
                                    )
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onReceivedTitle(view: WebView?, title: String?) {
                                            if (popupWebViewRef == null && !title.isNullOrBlank()) {
                                                pageTitle = title
                                            }
                                        }

                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            if (popupWebViewRef == null) {
                                                loadProgress = newProgress
                                            }
                                        }

                                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                            if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                                Log.e(
                                                    TAG,
                                                    "[main console] ${consoleMessage.message()} (${sanitizeUrl(consoleMessage.sourceId())}:${consoleMessage.lineNumber()})"
                                                )
                                            }
                                            return super.onConsoleMessage(consoleMessage)
                                        }

                                        override fun onCreateWindow(
                                            view: WebView?,
                                            isDialog: Boolean,
                                            isUserGesture: Boolean,
                                            resultMsg: Message?
                                        ): Boolean {
                                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                            Log.d(TAG, "onCreateWindow: isDialog=$isDialog isUserGesture=$isUserGesture")
                                            closePopupWindow()

                                            val popup = WebView(ctx).apply {
                                                configureWebView(this)
                                                webViewClient = buildDiagnosticWebViewClient(
                                                    isPopup = true,
                                                    onPageDone = { url ->
                                                        canGoBack = true
                                                        checkAuthCookieStatus(url) { hint -> statusHint = hint }
                                                    }
                                                )
                                                webChromeClient = object : WebChromeClient() {
                                                    override fun onReceivedTitle(popupView: WebView?, title: String?) {
                                                        if (!title.isNullOrBlank()) pageTitle = title
                                                    }

                                                    override fun onProgressChanged(popupView: WebView?, newProgress: Int) {
                                                        loadProgress = newProgress
                                                    }

                                                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                                        if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                                            Log.e(
                                                                TAG,
                                                                "[popup console] ${consoleMessage.message()} (${sanitizeUrl(consoleMessage.sourceId())}:${consoleMessage.lineNumber()})"
                                                            )
                                                        }
                                                        return super.onConsoleMessage(consoleMessage)
                                                    }

                                                    override fun onCloseWindow(window: WebView?) {
                                                        Log.d(TAG, "onCloseWindow triggered by web page")
                                                        closePopupWindow()
                                                    }
                                                }
                                            }
                                            popupWebViewRef = popup
                                            hasPopup = true
                                            // 先同步挂载到 FrameLayout，确保 WebView 处于 attached 状态再交由 WebViewTransport 加载
                                            container.addView(
                                                popup,
                                                FrameLayout.LayoutParams(
                                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                                    ViewGroup.LayoutParams.MATCH_PARENT
                                                )
                                            )
                                            transport.webView = popup
                                            resultMsg.sendToTarget()
                                            return true
                                        }
                                    }
                                    loadUrl("https://x.com/login")
                                }

                                webViewRef = mainWebView
                                container.addView(
                                    mainWebView,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                )
                                container
                            }
                        )
                    }
                }
            }
        }
    }

    private fun buildDiagnosticWebViewClient(
        isPopup: Boolean,
        onPageDone: (String?) -> Unit
    ): WebViewClient = object : WebViewClient() {
        private val scopeLabel = if (isPopup) "popup" else "main"

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val scheme = request?.url?.scheme?.lowercase().orEmpty()
            val blocked = scheme != "http" && scheme != "https"
            if (blocked) {
                Log.d(TAG, "[$scopeLabel] blocked non-http scheme: $scheme")
            }
            return blocked
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            Log.d(TAG, "[$scopeLabel] onPageStarted: ${sanitizeUrl(url)}")
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            val rawCookie = extractMergedXCookies()
            val missing = XCookieUtils.missingRequiredFields(rawCookie)
            Log.d(
                TAG,
                "[$scopeLabel] onPageFinished: ${sanitizeUrl(url)} hasAuth=${!missing.contains("auth_token")} hasCt0=${!missing.contains("ct0")}"
            )
            onPageDone(url)
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?
        ) {
            if (request?.isForMainFrame == true) {
                Log.w(
                    TAG,
                    "[$scopeLabel] HTTP ${errorResponse?.statusCode} on mainFrame: ${sanitizeUrl(request.url?.toString())}"
                )
            }
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            if (request?.isForMainFrame == true) {
                Log.e(
                    TAG,
                    "[$scopeLabel] WebError ${error?.errorCode} (${error?.description}) on ${sanitizeUrl(request.url?.toString())}"
                )
            }
        }
    }

    private fun checkAuthCookieStatus(url: String?, onHint: (String) -> Unit) {
        val auth = XCookieUtils.extractAuthPair(extractMergedXCookies())
        if (auth != null && url?.contains("x.com/home") == true) {
            onHint("已登录，点击右上角提取")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(webView: WebView) {
        webView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        val cookieMgr = CookieManager.getInstance()
        cookieMgr.setAcceptCookie(true)
        cookieMgr.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

            val cleanedUa = userAgentString.orEmpty()
                .replace("; wv", "")
                .replace("Version/4.0 ", "")
                .trim()
            userAgentString = if (cleanedUa.contains("Chrome/")) {
                cleanedUa
            } else {
                FALLBACK_MOBILE_CHROME_UA
            }
        }
    }

    override fun onDestroy() {
        popupWebViewRef?.let { wv ->
            runCatching {
                hostContainerRef?.removeView(wv)
                wv.destroy()
            }
        }
        popupWebViewRef = null
        webViewRef?.let { wv ->
            runCatching {
                hostContainerRef?.removeView(wv)
                wv.destroy()
            }
        }
        webViewRef = null
        hostContainerRef = null
        pendingCallback = null
        super.onDestroy()
    }

    private fun sanitizeUrl(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return runCatching {
            val uri = android.net.Uri.parse(raw)
            "${uri.scheme}://${uri.host}${uri.path.orEmpty()}"
        }.getOrDefault("(invalid-url)")
    }

    private fun extractMergedXCookies(): String? {
        val mgr = CookieManager.getInstance()
        mgr.flush()
        val merged = LinkedHashMap<String, String>()
        listOf(
            "https://twitter.com",
            "https://api.x.com",
            "https://x.com"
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
        private const val TAG = "GlimpseXLogin"
        private const val FALLBACK_MOBILE_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        @Volatile
        var pendingCallback: ((String?) -> Unit)? = null
    }
}
