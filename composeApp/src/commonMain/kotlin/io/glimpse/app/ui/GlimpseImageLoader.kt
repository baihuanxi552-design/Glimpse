package io.glimpse.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.crossfade
import io.glimpse.app.di.AppContainer
import io.glimpse.core.network.GlimpseHttpClient
import io.ktor.http.Url
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 在根部注册共享 Coil 3 ImageLoader，绑定底层 Ktor3 HttpClient，确保防盗链与跨平台图片请求顺畅执行。
 */
@Composable
fun ConfigureGlimpseImageLoader(container: AppContainer) {
    val context = LocalPlatformContext.current

    setSingletonImageLoaderFactory { _ ->
        ImageLoader.Builder(context)
            .components {
                add(
                    KtorNetworkFetcherFactory(
                        httpClient = { container.getHttpClient() }
                    )
                )
            }
            .crossfade(220)
            .build()
    }
}

private val DOUYIN_IMAGE_HOSTS = listOf(
    "douyinpic.com",
    "douyin.com",
    "iesdouyin.com",
    "bytedance.com",
    "byteimg.com",
    "snssdk.com"
)

private fun isDouyinCdnUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val host = runCatching { Url(url).host.lowercase() }.getOrDefault("")
    return DOUYIN_IMAGE_HOSTS.any { host == it || host.endsWith(".$it") }
}

/**
 * 跨平台异步图片组件：
 * - 按资产自带请求头动态注入，仅在命中抖音 CDN 且未指定 Referer 时补充抖音防盗链头；
 * - 绝不向 X (`pbs.twimg.com` / `video.twimg.com`) 等其它平台发送抖音 Referer；
 * - 支持多候选链接自动回退。
 */
@Composable
fun GlimpseAsyncImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    headers: Map<String, String> = emptyMap(),
    fallbackUrls: List<String> = emptyList()
) {
    val context = LocalPlatformContext.current
    val candidates = remember(url, fallbackUrls) {
        buildList {
            if (!url.isNullOrBlank()) add(url)
            fallbackUrls.filter { it.isNotBlank() && it != url }.forEach { add(it) }
        }
    }
    var attemptIndex by remember(candidates) { mutableIntStateOf(0) }
    val activeUrl = candidates.getOrNull(attemptIndex)

    val request = remember(activeUrl, headers, context) {
        val networkHeaders = NetworkHeaders.Builder().apply {
            val hasUa = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
            val hasReferer = headers.keys.any { it.equals("Referer", ignoreCase = true) }
            if (!hasUa) {
                set("User-Agent", GlimpseHttpClient.DEFAULT_WEB_USER_AGENT)
            }
            if (!hasReferer && isDouyinCdnUrl(activeUrl)) {
                set("Referer", "https://www.douyin.com/")
            }
            headers.forEach { (k, v) -> set(k, v) }
        }.build()
        ImageRequest.Builder(context)
            .data(activeUrl)
            .httpHeaders(networkHeaders)
            .crossfade(220)
            .build()
    }

    Box(modifier = modifier.background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))) {
        if (activeUrl != null) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                modifier = Modifier.matchParentSize(),
                contentScale = contentScale,
                onError = {
                    if (attemptIndex + 1 < candidates.size) {
                        attemptIndex++
                    }
                }
            )
        }
    }
}
