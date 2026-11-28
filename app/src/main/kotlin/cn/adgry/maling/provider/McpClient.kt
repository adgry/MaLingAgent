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
import kotlinx.serialization.json.JsonElement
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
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

    internal const val MAX_HTTP_BODY_BYTES = 4 * 1024 * 1024 // 4 MB
    private const val MAX_SSE_HANDSHAKE_LINES = 512

    /**
     * Wave 14 (#205 P0 #2)：将 SSE 返回的相对/绝对 endpoint 解析为合法同源绝对 URL。
     * 严格校验 `scheme`、`host`、`port`（及 userinfo）与服务器基础 URL 完全一致，
     * 阻断跨域 SSRF、协议相对 `//attacker/...` 跳转、凭证外泄与 HTTPS -> HTTP 降级。
     */
    internal fun resolveEndpointUrl(baseUrl: String, endpoint: String): String {
        val base = baseUrl.trim().toHttpUrlOrNull()
            ?: throw IOException("无效的 MCP 服务器地址")
        val ep = endpoint.trim()
        if (ep.isEmpty() || ep.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            throw SecurityException("SSE 返回的端点地址非法")
        }
        val resolved = base.resolve(ep)
            ?: throw SecurityException("SSE 返回的端点地址无法解析")
        val sameOrigin = resolved.scheme.equals(base.scheme, ignoreCase = true) &&
            resolved.host.equals(base.host, ignoreCase = true) &&
            resolved.port == base.port &&
            resolved.username == base.username &&
            resolved.password == base.password
        if (!sameOrigin) {
            throw SecurityException(
                "拒绝跨域或协议降级的 MCP SSE 端点（仅允许同源 ${base.scheme}://${base.host}:${base.port}）",
            )
        }
        return resolved.toString()
    }

    /** Wave 14 (#205 P1 #5)：有界且可中断/可取消的 UTF-8 响应体读取，防止超大响应触发 OOM */
    internal fun readBoundedUtf8(
        input: InputStream,
        maxBytes: Int = MAX_HTTP_BODY_BYTES,
        checkActive: () -> Unit = {},
    ): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            checkActive()
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("MCP 响应读取已中断")
            }
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IOException("MCP 响应体积超过安全上限（最大 ${maxBytes / (1024 * 1024)}MB）")
            }
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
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
        val call = testClient(proxyUrl).newCall(req)
        return call.await().use { resp ->
            val cancelHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    runCatching { call.cancel() }
                    runCatching { resp.close() }
                }
            }
            try {
                val ctx = kotlin.coroutines.coroutineContext
                val bodyText = resp.body?.byteStream()?.use { ins ->
                    readBoundedUtf8(ins, MAX_HTTP_BODY_BYTES) {
                        ctx.ensureActive()
                    }
                } ?: ""
                HttpResult(
                    code = resp.code,
                    body = bodyText,
                    sessionId = resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() },
                )
            } catch (e: IOException) {
                kotlin.coroutines.coroutineContext.ensureActive()
                if (call.isCanceled()) throw CancellationException("MCP 请求已取消", e)
                throw e
            } finally {
                cancelHandle?.dispose()
            }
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

    /** 默认事件（未声明 `event:`）下仅接受非 JSON 的相对路径作为兼容端点，忽略心跳/通知文本 */
    private fun isPlausibleDefaultEndpointPath(raw: String): Boolean {
        if (raw.isEmpty() || raw.any { it.isWhitespace() }) return false
        if (raw.startsWith("{") || raw.startsWith("[")) return false
        if (raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true) ||
            raw.startsWith("//")
        ) {
            return false
        }
        return raw.startsWith("/") || raw.contains("/") || raw.contains("?")
    }

    /**
     * Wave 14 (#205 P0 #2)：从 SSE 初始握手流中按 `event:` 类型读取并同源校验消息端点：
     * - 仅接受 `event: endpoint` 的 `data:`，或在无 `event:` 头（默认事件）时的非 JSON 相对路径；
     * - 自动忽略 `: heartbeat` 注释、`event: ping` / `event: message` 等无关事件；
     * - 空行重置当前 `event:`，防止前序事件类型串扰。
     */
    internal fun readSseEndpointFromReader(
        baseUrl: String,
        reader: BufferedReader,
        checkActive: () -> Unit = {},
    ): String {
        var currentEvent: String? = null
        var linesRead = 0
        while (true) {
            checkActive()
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("SSE 端点握手已中断")
            }
            val rawLine = try {
                reader.readLine()
            } catch (e: IOException) {
                checkActive()
                throw e
            } ?: throw IOException("SSE 流关闭（未收到端点）")
            linesRead++
            if (linesRead > MAX_SSE_HANDSHAKE_LINES) {
                throw IOException("SSE 握手超限（未收到有效 endpoint 事件）")
            }
            val line = rawLine.trimEnd('\r')
            if (line.isEmpty()) {
                currentEvent = null
                continue
            }
            if (line.startsWith(":")) continue
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("event:") -> {
                    currentEvent = trimmed.removePrefix("event:").trim()
                }
                trimmed.startsWith("data:") -> {
                    val rawEndpoint = trimmed.removePrefix("data:").trim()
                    if (rawEndpoint.isEmpty()) continue
                    val accept = when {
                        currentEvent.equals("endpoint", ignoreCase = true) -> true
                        currentEvent == null -> isPlausibleDefaultEndpointPath(rawEndpoint)
                        else -> false
                    }
                    if (accept) {
                        return resolveEndpointUrl(baseUrl, rawEndpoint)
                    }
                }
            }
        }
    }

    /** Wave 14 (#205 P1 #5)：从 SSE 流读取与 [expectedId] 精确匹配的 JSON-RPC 响应（支持多行 `data:` 与 4 MB 上限） */
    internal fun readMatchingSseResponseFromReader(
        reader: BufferedReader,
        expectedId: String?,
        maxEventBytes: Int = MAX_HTTP_BODY_BYTES,
        checkActive: () -> Unit = {},
    ): JsonObject {
        val dataLines = mutableListOf<String>()
        var eventBytes = 0

        fun tryMatchAccumulated(): JsonObject? {
            if (dataLines.isEmpty()) return null
            val combined = dataLines.joinToString("\n").trim()
            if (combined.isEmpty() || combined == "[DONE]") return null
            val parsed = runCatching { json.parseToJsonElement(combined) }.getOrNull()
            if (parsed != null) {
                return matchJsonElement(parsed, expectedId)
            }
            for (single in dataLines) {
                val el = runCatching { json.parseToJsonElement(single.trim()) }.getOrNull() ?: continue
                matchJsonElement(el, expectedId)?.let { return it }
            }
            return null
        }

        while (true) {
            checkActive()
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("SSE 响应读取已中断")
            }
            val rawLine = try {
                reader.readLine()
            } catch (e: IOException) {
                checkActive()
                throw e
            } ?: run {
                tryMatchAccumulated()?.let { return it }
                throw IOException("SSE 流关闭（等待响应）")
            }
            val line = rawLine.trimEnd('\r')
            if (line.isEmpty()) {
                val matched = tryMatchAccumulated()
                dataLines.clear()
                eventBytes = 0
                if (matched != null) return matched
                continue
            }
            if (line.startsWith(":")) continue
            val trimmed = line.trimStart()
            if (trimmed.startsWith("data:")) {
                val afterPrefix = trimmed.removePrefix("data:")
                val value = if (afterPrefix.startsWith(" ")) afterPrefix.substring(1) else afterPrefix
                eventBytes += value.length + 1
                if (eventBytes > maxEventBytes) {
                    throw IOException("SSE 单条事件体积超过安全上限（最大 ${maxEventBytes / (1024 * 1024)}MB）")
                }
                dataLines.add(value)
                // 兼容单行 JSON 响应且服务端未紧跟空行的场景
                if (dataLines.size == 1 && value.trimStart().startsWith("{")) {
                    val el = runCatching { json.parseToJsonElement(value.trim()) }.getOrNull()
                    if (el != null) {
                        val matched = matchJsonElement(el, expectedId)
                        if (matched != null) return matched
                        // 合法 JSON 但属于不匹配的通知，提前清空避免与后续无空行事件粘连
                        dataLines.clear()
                        eventBytes = 0
                    }
                }
            }
        }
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
                    val ctx = kotlin.coroutines.coroutineContext
                    val absEndpoint = readSseEndpointFromReader(cfg.url, reader) {
                        ctx.ensureActive()
                    }
                    SseSession(call, resp, reader, absEndpoint, proxyUrl)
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
                    val ctx = kotlin.coroutines.coroutineContext
                    readMatchingSseResponseFromReader(session.reader, expectedId) {
                        ctx.ensureActive()
                    }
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

    private fun matchJsonElement(el: JsonElement, expectedId: String?): JsonObject? = when (el) {
        is JsonObject -> el.takeIf { isMatchingJsonRpcResponse(expectedId, it) }
        is JsonArray -> el.asSequence()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { isMatchingJsonRpcResponse(expectedId, it) }
        else -> null
    }

    /**
     * Wave 14 (#205 P1 #5)：从 Streamable HTTP 响应提取精确匹配 [expectedId] 的 JSON-RPC 响应。
     * 兼容纯 JSON（对象或批次数组）与多行 `data:` SSE 事件流，自动跳过前置 `notifications/` 服务端通知。
     */
    internal fun extractJson(raw: String, expectedId: String? = null): JsonObject? {
        val trimmedAll = raw.trim()
        if (trimmedAll.isEmpty()) return null

        var sawDataLine = false
        val dataLines = mutableListOf<String>()

        fun tryFlushEvent(): JsonObject? {
            if (dataLines.isEmpty()) return null
            val snapshot = dataLines.toList()
            dataLines.clear()
            val payload = snapshot.joinToString("\n").trim()
            if (payload.isEmpty() || payload == "[DONE]") return null
            val parsed = runCatching { json.parseToJsonElement(payload) }.getOrNull()
            if (parsed != null) {
                return matchJsonElement(parsed, expectedId)
            }
            // 兼容无空行连续单行 data: 事件
            for (single in snapshot) {
                val el = runCatching { json.parseToJsonElement(single.trim()) }.getOrNull() ?: continue
                matchJsonElement(el, expectedId)?.let { return it }
            }
            return null
        }

        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            if (line.isEmpty()) {
                tryFlushEvent()?.let { return it }
                continue
            }
            if (line.startsWith(":")) continue
            val trimmedStart = line.trimStart()
            if (trimmedStart.startsWith("data:")) {
                sawDataLine = true
                val afterPrefix = trimmedStart.removePrefix("data:")
                val value = if (afterPrefix.startsWith(" ")) afterPrefix.substring(1) else afterPrefix
                dataLines.add(value)
            }
        }
        tryFlushEvent()?.let { return it }
        if (sawDataLine) return null

        val el = runCatching { json.parseToJsonElement(trimmedAll) }.getOrNull() ?: return null
        return matchJsonElement(el, expectedId)
    }

    /** 初始化会话（幂等），返回 Mcp-Session-Id（若有） */
    suspend fun initialize(cfg: McpServerConfig, proxyUrl: String = ""): Result<String?> = withContext(Dispatchers.IO) {
        try {
            val reqId = reqIdGen.getAndIncrement()
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", reqId)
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
            val resp = extractJson(res.body, expectedId = reqId.toString()) ?: throw IOException("响应无匹配 JSON")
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
            val reqId = reqIdGen.getAndIncrement()
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", reqId)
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
            val resp = extractJson(res.body, expectedId = reqId.toString()) ?: throw IOException("响应无匹配 JSON")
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
        val reqId = reqIdGen.getAndIncrement()
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", reqId)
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
            val resp = extractJson(res.body, expectedId = reqId.toString()) ?: return@withContext "ERROR: 响应无匹配 JSON"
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
