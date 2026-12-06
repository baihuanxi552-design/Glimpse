package io.glimpse.app

import io.glimpse.core.network.GlimpseHttpClient
import io.glimpse.extractor.douyin.DouyinBrowserDetailFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient as JdkHttpClient
import java.net.http.HttpRequest as JdkHttpRequest
import java.net.http.HttpResponse as JdkHttpResponse
import java.net.http.WebSocket as JdkWebSocket
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Windows 桌面端无头浏览器 CDP 详情抓取器：
 * 通过本机 Microsoft Edge / Google Chrome 的 `--headless=new` + Chrome DevTools Protocol，
 * 在真实浏览器安全 SDK 环境下加载作品页并截获 `/aweme/v1/web/aweme/detail/` 响应 JSON，
 * 零额外依赖绕过抖音 `ArgusSecurityPlugin` 动态签名校验。
 */
class DesktopDouyinCdpFetcher(
    private val appDataDirPath: String
) : DouyinBrowserDetailFetcher {

    override suspend fun fetchDetailJson(
        awemeId: String,
        kindHint: String?,
        cookieHeader: String?
    ): Result<String> = runCatching {
        withContext(Dispatchers.IO) {
            val browserExe = findLocalBrowserExecutable()
                ?: error("未检测到本机 Microsoft Edge 或 Google Chrome，无法启用浏览器内核绕过抖音风控")

            val port = ServerSocket(0).use { it.localPort }
            val profileDir = File(
                appDataDirPath,
                "cdp_tmp_${System.currentTimeMillis()}_${(1000..9999).random()}"
            ).apply { mkdirs() }

            val process = ProcessBuilder(
                browserExe.absolutePath,
                "--headless=new",
                "--remote-debugging-port=$port",
                "--user-data-dir=${profileDir.absolutePath}",
                "--disable-gpu",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-blink-features=AutomationControlled",
                "--mute-audio",
                "about:blank"
            )
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()

            var webSocket: JdkWebSocket? = null
            try {
                val jdkClient = JdkHttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build()

                val wsUrl = waitForPageWebSocketUrl(jdkClient, port)
                    ?: error("无头浏览器启动超时，未能获取 CDP WebSocket 调试地址")

                val resultDeferred = CompletableDeferred<String>()
                val detailRequestIds = ConcurrentHashMap.newKeySet<String>()
                val bodyCmdIdToReqId = ConcurrentHashMap<Int, String>()
                val cmdSeq = AtomicInteger(1)
                val frameBuffer = StringBuilder()

                fun sendCommand(ws: JdkWebSocket, method: String, params: JsonObject = JsonObject(emptyMap())): Int {
                    val id = cmdSeq.getAndIncrement()
                    val payload = buildJsonObject {
                        put("id", id)
                        put("method", method)
                        put("params", params)
                    }.toString()
                    ws.sendText(payload, true)
                    return id
                }

                val listener = object : JdkWebSocket.Listener {
                    override fun onOpen(ws: JdkWebSocket) {
                        ws.request(1)
                    }

                    override fun onText(ws: JdkWebSocket, data: CharSequence, last: Boolean): CompletionStage<*> {
                        frameBuffer.append(data)
                        if (last) {
                            val rawMessage = frameBuffer.toString()
                            frameBuffer.setLength(0)
                            runCatching {
                                handleCdpMessage(
                                    rawMessage = rawMessage,
                                    ws = ws,
                                    detailRequestIds = detailRequestIds,
                                    bodyCmdIdToReqId = bodyCmdIdToReqId,
                                    resultDeferred = resultDeferred,
                                    sendGetBody = { reqId ->
                                        sendCommand(
                                            ws,
                                            "Network.getResponseBody",
                                            buildJsonObject { put("requestId", reqId) }
                                        )
                                    }
                                )
                            }
                        }
                        ws.request(1)
                        return CompletableFuture.completedFuture(null)
                    }

                    override fun onError(ws: JdkWebSocket, error: Throwable) {
                        if (!resultDeferred.isCompleted) {
                            resultDeferred.completeExceptionally(error)
                        }
                    }

                    override fun onClose(ws: JdkWebSocket, statusCode: Int, reason: String?): CompletionStage<*>? {
                        if (!resultDeferred.isCompleted) {
                            resultDeferred.completeExceptionally(
                                IllegalStateException("CDP WebSocket 已关闭：$statusCode $reason")
                            )
                        }
                        return CompletableFuture.completedFuture(null)
                    }
                }

                webSocket = jdkClient.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(URI.create(wsUrl), listener)
                    .get(6, TimeUnit.SECONDS)

                sendCommand(webSocket, "Network.enable")
                sendCommand(webSocket, "Page.enable")

                val cookieArray = buildCdpCookiesArray(cookieHeader)
                if (cookieArray.isNotEmpty()) {
                    sendCommand(
                        webSocket,
                        "Network.setCookies",
                        buildJsonObject { put("cookies", cookieArray) }
                    )
                }

                // 无论视频还是图文/实况（note/slides），统一访问 /video/{id} 才能触发 Web detail 接口拉取完整媒体与实况流
                val targetUrl = "https://www.douyin.com/video/$awemeId"
                sendCommand(
                    webSocket,
                    "Page.navigate",
                    buildJsonObject { put("url", targetUrl) }
                )

                withTimeout(20_000L) {
                    resultDeferred.await()
                }
            } finally {
                runCatching { webSocket?.abort() }
                runCatching {
                    process.descendants().forEach { child ->
                        runCatching { child.destroyForcibly() }
                    }
                }
                runCatching { process.destroyForcibly() }
                runCatching { process.waitFor(2, TimeUnit.SECONDS) }
                // 延迟清理临时 profile，避免 Windows 文件句柄未释放残留
                repeat(3) {
                    if (runCatching { profileDir.deleteRecursively() }.getOrDefault(false)) {
                        return@repeat
                    }
                    delay(120)
                }
            }
        }
    }

    private suspend fun waitForPageWebSocketUrl(client: JdkHttpClient, port: Int): String? {
        val req = JdkHttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/json/list"))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build()

        repeat(30) {
            val found = runCatching {
                val resp = client.send(req, JdkHttpResponse.BodyHandlers.ofString())
                if (resp.statusCode() == 200) {
                    val tabs = GlimpseHttpClient.sharedJson.parseToJsonElement(resp.body()).jsonArray
                    tabs.firstNotNullOfOrNull { item ->
                        val obj = item.jsonObject
                        val type = obj["type"]?.jsonPrimitive?.content
                        val ws = obj["webSocketDebuggerUrl"]?.jsonPrimitive?.content
                        if (type == "page" && !ws.isNullOrBlank()) ws else null
                    }
                } else {
                    null
                }
            }.getOrNull()
            if (found != null) return found
            delay(200)
        }
        return null
    }

    private fun handleCdpMessage(
        rawMessage: String,
        ws: JdkWebSocket,
        detailRequestIds: MutableSet<String>,
        bodyCmdIdToReqId: ConcurrentHashMap<Int, String>,
        resultDeferred: CompletableDeferred<String>,
        sendGetBody: (String) -> Int
    ) {
        if (resultDeferred.isCompleted) return
        val root = GlimpseHttpClient.sharedJson.parseToJsonElement(rawMessage).jsonObject
        val method = root["method"]?.jsonPrimitive?.content
        if (method == "Network.responseReceived") {
            val params = root["params"]?.jsonObject ?: return
            val response = params["response"]?.jsonObject ?: return
            val url = response["url"]?.jsonPrimitive?.content.orEmpty()
            val status = response["status"]?.jsonPrimitive?.intOrNull ?: 0
            val reqId = params["requestId"]?.jsonPrimitive?.content
            if (!reqId.isNullOrBlank() &&
                url.contains("/aweme/v1/web/aweme/detail/") &&
                status == 200
            ) {
                detailRequestIds.add(reqId)
            }
            return
        }

        if (method == "Network.loadingFinished") {
            val params = root["params"]?.jsonObject ?: return
            val reqId = params["requestId"]?.jsonPrimitive?.content ?: return
            if (detailRequestIds.remove(reqId)) {
                val cmdId = sendGetBody(reqId)
                bodyCmdIdToReqId[cmdId] = reqId
            }
            return
        }

        val msgId = root["id"]?.jsonPrimitive?.intOrNull ?: return
        if (bodyCmdIdToReqId.remove(msgId) != null) {
            val result = root["result"]?.jsonObject ?: return
            val rawBody = result["body"]?.jsonPrimitive?.content ?: return
            val isBase64 = result["base64Encoded"]?.jsonPrimitive?.booleanOrNull == true
            val bodyText = if (isBase64) {
                Base64.getDecoder().decode(rawBody).toString(Charsets.UTF_8)
            } else {
                rawBody
            }
            if (bodyText.contains("\"aweme_detail\"") && !bodyText.contains("\"aweme_detail\":null")) {
                resultDeferred.complete(bodyText)
            }
        }
    }

    private fun buildCdpCookiesArray(cookieHeader: String?): JsonArray {
        val raw = cookieHeader?.trim().orEmpty()
        if (raw.isEmpty()) return JsonArray(emptyList())
        val map = LinkedHashMap<String, String>()
        raw.split(';').forEach { segment ->
            val part = segment.trim()
            val eq = part.indexOf('=')
            if (eq > 0) {
                val name = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) {
                    map[name] = value
                }
            }
        }
        return buildJsonArray {
            map.forEach { (name, value) ->
                add(
                    buildJsonObject {
                        put("name", name)
                        put("value", value)
                        put("domain", ".douyin.com")
                        put("path", "/")
                    }
                )
            }
        }
    }

    private fun findLocalBrowserExecutable(): File? {
        val localAppData = System.getenv("LOCALAPPDATA").orEmpty()
        val candidates = listOf(
            File("""C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"""),
            File("""C:\Program Files\Microsoft\Edge\Application\msedge.exe"""),
            File("""C:\Program Files\Google\Chrome\Application\chrome.exe"""),
            File("""C:\Program Files (x86)\Google\Chrome\Application\chrome.exe"""),
            File(localAppData, """Google\Chrome\Application\chrome.exe""")
        )
        return candidates.firstOrNull { it.isFile }
    }
}
