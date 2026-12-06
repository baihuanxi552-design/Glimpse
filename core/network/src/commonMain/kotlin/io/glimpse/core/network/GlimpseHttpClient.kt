package io.glimpse.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

/**
 * 共享 HTTP 客户端工厂（双端统一采用 OkHttp 引擎默认直连，保证重定向与请求头一致性）。
 */
object GlimpseHttpClient {
    /** 固定桌面 Chrome UA：后续签名算法与 Ktor 请求头严格共用此常量 */
    const val DEFAULT_WEB_USER_AGENT: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    val sharedJson: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    fun create(): HttpClient = HttpClient(OkHttp) {
        followRedirects = true
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 60_000
            socketTimeoutMillis = 30_000
        }
        install(ContentNegotiation) {
            json(sharedJson)
        }
        engine {
            config {
                retryOnConnectionFailure(true)
            }
        }
    }
}
