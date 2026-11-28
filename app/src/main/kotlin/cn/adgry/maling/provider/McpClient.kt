package cn.adgry.maling.provider

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.BufferedReader
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** MCP 客户端（Streamable HTTP 2025-03-26 协议 + HTTP/SSE 传输，支持代理与并发安全） */
object McpClient {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val reqIdGen = AtomicLong(1L)

    @kotlinx.serialization.Serializable
    data class McpServerConfig(
        val id: String,
        val name: String,
        val url: String,
        val enabled: Boolean = true,
        val protocol: String = "auto",                  // auto | streamable | sse
        val headers: Map<String, String> = emptyMap(),  // 鉴权/自定义头（如 Authorization: Bearer xxx）
    )

    data class McpToolInfo(
        val serverId: String,
        val serverName: String,
        val name: String,
        val description: String,
        val inputSchema: String,   // JSON Schema 字符串
    )

    private data class HttpResult(
        val code: Int,
        val body: String,
        val sessionId: String?,
    )

    /** SSE 长连接会话：持有 Call、Response、Reader 与已解析的绝对消息端点 URL */
    private class SseSession(
        val call: Call,
        val response: Response,
        val reader: BufferedReader,
        val endpointUrl: String,
        val proxyUrl: String,
    ) {
        fun close() {
            runCatching { call.cancel() }
            runCatching { reader.close() }
            runCatching { response.close() }
        }
    }

    private val stateMutex = Mutex()
    private val sseSessions = mutableMapOf<String, SseSession>()
    private val streamableSessionIds = mutableMapOf<String, String>()
    private val serverLocks = mutableMapOf<String, Mutex>()

    private suspend fun serverLock(serverId: String): Mutex =
        stateMutex.withLock { serverLocks.getOrPut(serverId) { Mutex() } }

    private fun isSseProtocol(cfg: McpServerConfig): Boolean {
        val proto = cfg.protocol.trim().lowercase()
        if (proto == "sse") return true
        if (proto == "streamable") return false
        val pathOnly = cfg.url.trim().substringBefore("?").substringBefore("#").trimEnd('/')
        return pathOnly.endsWith("/sse", ignoreCase = true)
    }

    /** 将 SSE 返回的相对/绝对 endpoint 解析为合法绝对 URL（基于服务器基础 URL） */
    internal fun resolveEndpointUrl(baseUrl: String, endpoint: String): String {
        val ep = endpoint.trim()
        if (ep.startsWith("http://", ignoreCase = true) || ep.startsWith("https://", ignoreCase = true)) {
            return ep
        }
        val base = baseUrl.trim().toHttpUrlOrNull()
        if (base != null) {
            base.resolve(ep)?.let { return it.toString() }
        }
        val fallbackBase = baseUrl.trim().substringBefore("?").substringBefore("/sse").trimEnd('/')
        return fallbackBase + if (ep.startsWith("/")) ep else "/$ep"
    }

    private suspend fun post(
        url: String,
        body: JsonObject,
        extraHeaders: Map<String, String> = emptyMap(),
        proxyUrl: String = "",
    ): HttpResult {
        val req = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .applyCustomHeaders(extraHeaders)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return testClient(proxyUrl).newCall(req).await().use { resp ->
            HttpResult(
                code = resp.code,
                body = resp.body?.string() ?: "",
                sessionId = resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() },
            )
        }
    }

    // ============ SSE transport（专用无限读超时客户端 + 完整 Response 关闭 + Mutex 串行化） ============

    private suspend fun closeSseLocked(serverId: String) {
        val existing = stateMutex.withLock { sseSessions.remove(serverId) }
        existing?.close()
    }

    private const val SSE_ENDPOINT_TIMEOUT_MS = 10_000L
    private const val SSE_RESPONSE_TIMEOUT_MS = 30_000L

    /** 严格匹配 JSON-RPC 响应 id：当请求携带 expectedId 时跳过所有无 id 的服务端通知 */
    internal fun isMatchingJsonRpcResponse(expectedId: String?, obj: JsonObject): Boolean {
        if (expectedId == null) return true
        val respId = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: return false
        return respId == expectedId
    }

    /** 建立或复用 SSE 会话（调用方须已持有 serverLock(cfg.id)） */
    private suspend fun ensureSseLocked(cfg: McpServerConfig, proxyUrl: String): SseSession {
        val existing = stateMutex.withLock { sseSessions[cfg.id] }
        if (existing != null) {
            if (existing.proxyUrl == proxyUrl && !existing.call.isCanceled()) {
                return existing
            }
            closeSseLocked(cfg.id)
        }
        val req = Request.Builder()
            .url(cfg.url)
            .header("Accept", "text/event-stream")
            .applyCustomHeaders(cfg.headers)
            .get().build()
        val call = sseClient(proxyUrl).newCall(req)
        val resp = call.await()
        if (!resp.isSuccessful) {
            val code = resp.code
            runCatching { resp.close() }
            throw IOException("SSE 连接失败 HTTP $code")
        }
        val body = resp.body ?: run {
            runCatching { resp.close() }
            throw IOException("SSE 无响应体")
        }
        val reader = body.byteStream().bufferedReader()
        try {
            val session = withTimeoutOrNull(SSE_ENDPOINT_TIMEOUT_MS) {
                val cancelHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        runCatching { call.cancel() }
                        runCatching { reader.close() }
                        runCatching { resp.close() }
                    }
                }
                try {
                    var established: SseSession? = null
                    while (established == null) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val line = try {
                            reader.readLine()
                        } catch (e: IOException) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            throw e
                        } ?: throw IOException("SSE 流关闭（未收到端点）")
                        val l = line.trim()
                        if (l.startsWith("data:")) {
                            val rawEndpoint = l.removePrefix("data:").trim()
                            if (rawEndpoint.isNotEmpty()) {
                                val absEndpoint = resolveEndpointUrl(cfg.url, rawEndpoint)
                                established = SseSession(call, resp, reader, absEndpoint, proxyUrl)
                            }
                        }
                    }
                    established
                } finally {
                    cancelHandle?.dispose()
                }
            } ?: throw IOException("SSE 等待端点超时")
            stateMutex.withLock { sseSessions[cfg.id] = session }
            return session
        } catch (e: Throwable) {
            runCatching { call.cancel() }
            runCatching { reader.close() }
            runCatching { resp.close() }
            throw e
        }
    }

    /** SSE POST 后从事件流读含精确匹配 id 的 JSON 响应（有界超时 + 取消必关 socket，调用方须已持有 serverLock(cfg.id)） */
    private suspend fun sseRoundTripLocked(
        cfg: McpServerConfig,
        body: JsonObject,
        proxyUrl: String,
    ): JsonObject {
        val session = ensureSseLocked(cfg, proxyUrl)
        try {
            val req = Request.Builder()
                .url(session.endpointUrl)
                .header("Content-Type", "application/json")
                .applyCustomHeaders(cfg.headers)
                .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            testClient(proxyUrl).newCall(req).await().use { resp ->
                if (resp.code !in 200..299) {
                    throw IOException("SSE POST HTTP ${resp.code}")
                }
            }
            val expectedId = (body["id"] as? JsonPrimitive)?.contentOrNull
            val matched = withTimeoutOrNull(SSE_RESPONSE_TIMEOUT_MS) {
                val cancelHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        session.close()
                    }
                }
                try {
                    var found: JsonObject? = null
                    while (found == null) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val line = try {
                            session.reader.readLine()
                        } catch (e: IOException) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            throw e
                        } ?: throw IOException("SSE 流关闭（等待响应）")
                        val l = line.trim()
                        if (l.startsWith("data:")) {
                            val payload = l.removePrefix("data:").trim()
                            if (payload.startsWith("{")) {
                                val obj = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
                                if (obj != null && isMatchingJsonRpcResponse(expectedId, obj)) {
                                    found = obj
                                }
                            }
                        }
                    }
                    found
                } finally {
                    cancelHandle?.dispose()
                }
            }
            return matched ?: throw IOException("SSE 响应超时")
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                closeSseLocked(cfg.id)
            }
            throw e
        }
    }

    private suspend fun sendSseNotificationLocked(
        cfg: McpServerConfig,
        method: String,
        proxyUrl: String,
    ) {
        val session = stateMutex.withLock { sseSessions[cfg.id] } ?: return
        val notif = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
        }
        try {
            val req = Request.Builder()
                .url(session.endpointUrl)
                .header("Content-Type", "application/json")
                .applyCustomHeaders(cfg.headers)
                .post(notif.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            testClient(proxyUrl).newCall(req).await().close()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 通知为尽力发送，不中断主流程
        }
    }

    suspend fun closeSession(serverId: String) {
        serverLock(serverId).withLock {
            closeSseLocked(serverId)
            stateMutex.withLock { streamableSessionIds.remove(serverId) }
        }
    }

    suspend fun closeAll() {
        val toClose = stateMutex.withLock {
            val list = sseSessions.values.toList()
            sseSessions.clear()
            streamableSessionIds.clear()
            list
        }
        toClose.forEach { it.close() }
    }

    /** 从响应提取 JSON（兼容纯 JSON 与 SSE data: 行） */
    private fun extractJson(raw: String): JsonObject? {
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("data:")) {
                val l = trimmed.removePrefix("data:").trim()
                if (l.startsWith("{")) {
                    runCatching { json.parseToJsonElement(l) as? JsonObject }.getOrNull()?.let { return it }
                }
            }
        }
        return runCatching { json.parseToJsonElement(raw.trim()) as? JsonObject }.getOrNull()
    }

    /** 初始化会话（幂等），返回 Mcp-Session-Id（若有） */
    suspend fun initialize(cfg: McpServerConfig, proxyUrl: String = ""): Result<String?> = withContext(Dispatchers.IO) {
        try {
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", reqIdGen.getAndIncrement())
                put("method", "initialize")
                put("params", buildJsonObject {
                    put("protocolVersion", "2025-03-26")
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject {
                        put("name", cn.adgry.maling.util.AppConfig.USER_AGENT_PREFIX)
                        put("version", cn.adgry.maling.BuildConfig.VERSION_NAME)
                    })
                })
            }
            if (isSseProtocol(cfg)) {
                serverLock(cfg.id).withLock {
                    val resp = sseRoundTripLocked(cfg, body, proxyUrl)
                    if (resp["error"] != null) throw IOException("initialize 错误: ${resp["error"]}")
                    sendSseNotificationLocked(cfg, "notifications/initialized", proxyUrl)
                }
                return@withContext Result.success(cfg.id)
            }
            val res = post(cfg.url, body, cfg.headers, proxyUrl)
            if (res.code !in 200..299) throw IOException("initialize HTTP ${res.code}: ${res.body.take(200)}")
            val resp = extractJson(res.body) ?: throw IOException("响应无 JSON")
            if (resp["error"] != null) throw IOException("initialize 错误: ${resp["error"]}")
            val sid = res.sessionId
                ?: ((resp["result"] as? JsonObject)?.get("sessionId") as? JsonPrimitive)?.contentOrNull
            if (!sid.isNullOrBlank()) {
                stateMutex.withLock { streamableSessionIds[cfg.id] = sid }
            }
            // MCP 2025-03-26: 发送 notifications/initialized 通知（携带 Mcp-Session-Id）
            val notifHeaders = buildMap {
                putAll(cfg.headers)
                if (!sid.isNullOrBlank()) put("Mcp-Session-Id", sid)
            }
            try {
                val notif = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("method", "notifications/initialized")
                }
                post(cfg.url, notif, notifHeaders, proxyUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 部分简化实现不接受通知，忽略
            }
            Result.success(sid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** 拉取工具列表 */
    suspend fun listTools(
        cfg: McpServerConfig,
        sessionId: String? = null,
        proxyUrl: String = "",
    ): Result<List<McpToolInfo>> = withContext(Dispatchers.IO) {
        try {
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", reqIdGen.getAndIncrement())
                put("method", "tools/list")
            }
            if (isSseProtocol(cfg)) {
                val resp = serverLock(cfg.id).withLock {
                    sseRoundTripLocked(cfg, body, proxyUrl)
                }
                if (resp["error"] != null) throw IOException("tools/list 错误: ${resp["error"]}")
                return@withContext Result.success(parseTools(cfg, resp))
            }
            val effectiveSid = sessionId?.takeIf { it.isNotBlank() }
                ?: stateMutex.withLock { streamableSessionIds[cfg.id] }
            val headers = buildMap {
                putAll(cfg.headers)
                if (!effectiveSid.isNullOrBlank()) put("Mcp-Session-Id", effectiveSid)
            }
            val res = post(cfg.url, body, headers, proxyUrl)
            if (res.code !in 200..299) throw IOException("tools/list HTTP ${res.code}: ${res.body.take(200)}")
            val resp = extractJson(res.body) ?: throw IOException("响应无 JSON")
            if (resp["error"] != null) throw IOException("tools/list 错误: ${resp["error"]}")
            Result.success(parseTools(cfg, resp))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** 解析 tools/list 响应 */
    private fun parseTools(cfg: McpServerConfig, resp: JsonObject): List<McpToolInfo> {
        val tools = (resp["result"] as? JsonObject)?.get("tools") as? JsonArray
            ?: return emptyList()
        return tools.mapNotNull { t ->
            val obj = t as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val desc = (obj["description"] as? JsonPrimitive)?.contentOrNull ?: ""
            val schema = obj["inputSchema"]?.toString() ?: "{}"
            McpToolInfo(cfg.id, cfg.name, name, desc, schema)
        }
    }

    /** 调用工具 */
    suspend fun callTool(
        cfg: McpServerConfig,
        toolName: String,
        argsJson: String,
        sessionId: String? = null,
        proxyUrl: String = "",
    ): String = withContext(Dispatchers.IO) {
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", runCatching { json.parseToJsonElement(argsJson) }.getOrDefault(buildJsonObject {}))
        }
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", reqIdGen.getAndIncrement())
            put("method", "tools/call")
            put("params", params)
        }
        if (isSseProtocol(cfg)) {
            return@withContext try {
                val resp = serverLock(cfg.id).withLock {
                    sseRoundTripLocked(cfg, body, proxyUrl)
                }
                formatToolResult(resp)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                "ERROR(sse): ${e.message}"
            }
        }
        try {
            val effectiveSid = sessionId?.takeIf { it.isNotBlank() }
                ?: stateMutex.withLock { streamableSessionIds[cfg.id] }
            val headers = buildMap {
                putAll(cfg.headers)
                if (!effectiveSid.isNullOrBlank()) put("Mcp-Session-Id", effectiveSid)
            }
            val res = post(cfg.url, body, headers, proxyUrl)
            if (res.code !in 200..299) return@withContext "ERROR: HTTP ${res.code} ${res.body.take(300)}"
            val resp = extractJson(res.body) ?: return@withContext "ERROR: 响应无 JSON"
            formatToolResult(resp, fallback = res.body.take(2000))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            "ERROR(mcp): ${e.message}"
        }
    }

    /** tools/call 响应 → 文本（优先检查 isError = true，避免失败工具被误标为成功） */
    internal fun formatToolResult(resp: JsonObject, fallback: String = ""): String {
        (resp["error"] as? JsonObject)?.let { return "ERROR: $it" }
        val result = resp["result"] as? JsonObject ?: return fallback
        val content = result["content"] as? JsonArray
        val texts = content?.mapNotNull { c ->
            ((c as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull
        } ?: emptyList()
        val isErr = (result["isError"] as? JsonPrimitive)?.booleanOrNull == true ||
            (result["isError"] as? JsonPrimitive)?.contentOrNull.equals("true", ignoreCase = true)
        val body = when {
            texts.isNotEmpty() -> texts.joinToString("\n").take(10000)
            else -> result.toString().take(5000)
        }
        return if (isErr) {
            if (body.startsWith("ERROR", ignoreCase = true)) body else "ERROR: $body"
        } else {
            body
        }
    }
}
