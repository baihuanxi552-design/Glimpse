package io.glimpse.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.View
import io.glimpse.core.network.GlimpseHttpClient
import io.glimpse.extractor.douyin.DouyinBrowserDetailFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicReference

/**
 * Android 端离屏 WebView 详情抓取器：
 * 在独立应用上下文 WebView（共享 CookieManager 已登录态）中加载抖音作品页，
 * 通过幂等 `fetch`/`XMLHttpRequest` 钩子截获浏览器安全 SDK 签好名的 `/aweme/v1/web/aweme/detail/` 响应 JSON。
 */
class AndroidDouyinWebViewFetcher(
    private val context: Context
) : DouyinBrowserDetailFetcher {

    private class DetailJsBridge(
        private val onJson: (String) -> Unit
    ) {
        @JavascriptInterface
        fun onDetailJson(json: String) {
            onJson(json)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun fetchDetailJson(
        awemeId: String,
        kindHint: String?,
        cookieHeader: String?
    ): Result<String> = runCatching {
        val resultDeferred = CompletableDeferred<String>()
        var webView: WebView? = null
        // 无论视频还是图文/实况（note/slides），统一访问 /video/{id} 才能触发 Web detail 接口
        val targetUrl = "https://www.douyin.com/video/$awemeId"
        val lastLoadedUrl = AtomicReference(targetUrl)

        try {
            withContext(Dispatchers.Main) {
                val cookieMgr = CookieManager.getInstance()
                cookieMgr.setAcceptCookie(true)
                if (!cookieHeader.isNullOrBlank()) {
                    cookieHeader.split(';').forEach { segment ->
                        val kv = segment.trim()
                        if (kv.contains('=')) {
                            cookieMgr.setCookie("https://www.douyin.com", kv)
                            cookieMgr.setCookie("https://douyin.com", kv)
                        }
                    }
                    cookieMgr.flush()
                }

                val view = WebView(context.applicationContext)
                cookieMgr.setAcceptThirdPartyCookies(view, true)
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    mediaPlaybackRequiresUserGesture = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    userAgentString = GlimpseHttpClient.DEFAULT_WEB_USER_AGENT
                }
                // 赋予离屏 WebView 正常桌面视口尺寸，避免 0x0 尺寸被页面脚本或风控跳过渲染
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
                )
                view.layout(0, 0, 1280, 720)
                view.addJavascriptInterface(
                    DetailJsBridge { rawJson ->
                        if (!resultDeferred.isCompleted &&
                            rawJson.contains("\"aweme_detail\"") &&
                            !rawJson.contains("\"aweme_detail\":null")
                        ) {
                            resultDeferred.complete(rawJson)
                        }
                    },
                    "GlimpseDetailBridge"
                )
                view.webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(v: WebView?, newProgress: Int) {
                        if (newProgress >= 10) {
                            v?.evaluateJavascript(HOOK_SCRIPT, null)
                        }
                    }
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        v: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                        if (!url.isNullOrBlank()) lastLoadedUrl.set(url)
                        v?.evaluateJavascript(HOOK_SCRIPT, null)
                    }

                    override fun onPageFinished(v: WebView?, url: String?) {
                        if (!url.isNullOrBlank()) lastLoadedUrl.set(url)
                        v?.evaluateJavascript(HOOK_SCRIPT, null)
                        val activeScript = buildActiveFetchScript(awemeId)
                        listOf(800L, 2800L, 5500L).forEach { delayMs ->
                            v?.postDelayed({
                                if (!resultDeferred.isCompleted) {
                                    v.evaluateJavascript(activeScript, null)
                                }
                            }, delayMs)
                        }
                    }
                }
                webView = view
                view.loadUrl(targetUrl)
            }

            try {
                withTimeout(20_000L) {
                    resultDeferred.await()
                }
            } catch (t: Throwable) {
                throw IllegalStateException(
                    "内置 WebView 抓取超时或未命中接口（当前页面：${lastLoadedUrl.get() ?: targetUrl}）：${t.message}",
                    t
                )
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                runCatching {
                    CookieManager.getInstance().flush()
                    webView?.stopLoading()
                    webView?.removeJavascriptInterface("GlimpseDetailBridge")
                    webView?.destroy()
                }
            }
        }
    }

    companion object {
        private val HOOK_SCRIPT = """
            (function() {
                if (window.__glimpseDetailHooked) return;
                window.__glimpseDetailHooked = true;
                var bridge = window.GlimpseDetailBridge;
                if (!bridge) return;

                function reportIfDetail(url, text) {
                    try {
                        if (url && url.indexOf('/aweme/v1/web/aweme/detail/') !== -1 &&
                            text && text.indexOf('aweme_detail') !== -1) {
                            bridge.onDetailJson(text);
                        }
                    } catch (e) {}
                }

                if (window.fetch) {
                    var origFetch = window.fetch;
                    window.fetch = function() {
                        var args = arguments;
                        var reqUrl = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                        return origFetch.apply(this, args).then(function(resp) {
                            try {
                                if (reqUrl.indexOf('/aweme/v1/web/aweme/detail/') !== -1) {
                                    resp.clone().text().then(function(txt) {
                                        reportIfDetail(reqUrl, txt);
                                    });
                                }
                            } catch (e) {}
                            return resp;
                        });
                    };
                }

                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__glimpseUrl = url || '';
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    var xhr = this;
                    xhr.addEventListener('load', function() {
                        try {
                            reportIfDetail(xhr.__glimpseUrl || '', xhr.responseText || '');
                        } catch (e) {}
                    });
                    return origSend.apply(this, arguments);
                };
            })();
        """.trimIndent()

        private fun buildActiveFetchScript(awemeId: String): String {
            val escapedId = awemeId
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
            return """
                (function() {
                    var bridge = window.GlimpseDetailBridge;
                    if (!bridge) return;
                    var targetId = "$escapedId";
                    function emitDetailObj(detailObj) {
                        if (!detailObj || typeof detailObj !== 'object') return false;
                        if (detailObj.aweme_id && String(detailObj.aweme_id) !== String(targetId)) return false;
                        bridge.onDetailJson(JSON.stringify({ status_code: 0, aweme_detail: detailObj }));
                        return true;
                    }
                    function findAwemeDetailDeep(node, depth) {
                        if (!node || typeof node !== 'object' || depth > 8) return null;
                        if (node.aweme_detail && typeof node.aweme_detail === 'object') {
                            var d = node.aweme_detail;
                            if (!d.aweme_id || String(d.aweme_id) === String(targetId)) return d;
                        }
                        if (node.aweme_id && String(node.aweme_id) === String(targetId) &&
                            (node.video || node.images || node.desc !== undefined)) {
                            return node;
                        }
                        if (Array.isArray(node)) {
                            for (var i = 0; i < node.length; i++) {
                                var hit = findAwemeDetailDeep(node[i], depth + 1);
                                if (hit) return hit;
                            }
                        } else {
                            var keys = Object.keys(node);
                            for (var j = 0; j < keys.length; j++) {
                                var hit2 = findAwemeDetailDeep(node[keys[j]], depth + 1);
                                if (hit2) return hit2;
                            }
                        }
                        return null;
                    }
                    try {
                        var rdEl = document.getElementById('RENDER_DATA');
                        if (rdEl && rdEl.textContent) {
                            var rdJson = JSON.parse(decodeURIComponent(rdEl.textContent));
                            if (emitDetailObj(findAwemeDetailDeep(rdJson, 0))) return;
                        }
                    } catch (e) {}
                    try {
                        if (window._ROUTER_DATA && emitDetailObj(findAwemeDetailDeep(window._ROUTER_DATA, 0))) return;
                    } catch (e) {}
                    try {
                        if (window.fetch) {
                            var detailUrl = '/aweme/v1/web/aweme/detail/?device_platform=webapp&aid=6383&channel=channel_pc_web&aweme_id=' +
                                encodeURIComponent(targetId) +
                                '&update_version_code=170400&pc_client_type=1&version_code=190500&version_name=19.5.0&cookie_enabled=true&browser_language=zh-CN&browser_platform=Win32&browser_name=Chrome&browser_version=135.0.0.0&browser_online=true';
                            window.fetch(detailUrl, { credentials: 'include' })
                                .then(function(resp) { return resp.text(); })
                                .then(function(txt) {
                                    if (txt && txt.indexOf('aweme_detail') !== -1) {
                                        bridge.onDetailJson(txt);
                                    }
                                })
                                .catch(function() {});
                        }
                    } catch (e) {}
                })();
            """.trimIndent()
        }
    }
}
