package cn.adgry.maling.plugin

import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.data.PluginTool
import cn.adgry.maling.provider.LlmClient
import cn.adgry.maling.provider.await
import cn.adgry.maling.util.JsonArg
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.URLEncoder
import java.util.Locale

/** 插件工具执行器：HTTP 模板 + {{param}} 安全替换 + 数组路径提取 + 全局代理 + 有界响应体读取 */
object PluginExecutor {

    internal const val MAX_RESPONSE_BYTES = 512 * 1024

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val placeholderKeyRegex = Regex("^[A-Za-z0-9_.-]+$")
    private val placeholderRegex = Regex("\\{\\{\\s*([A-Za-z0-9_.-]+)\\s*\\}\\}")
    private val bracketIndexRegex = Regex("\\[(\\d+)\\]")

    @Volatile
    private var cachedProxyClient: Pair<String, OkHttpClient>? = null

    /** 有界读取 HTTP 响应体（默认 512KB 上限），支持协程取消回调，避免超大/慢速响应挂起或 OOM */
    internal fun readBoundedBody(
        body: ResponseBody?,
        maxBytes: Int = MAX_RESPONSE_BYTES,
        checkActive: () -> Unit = {},
    ): Pair<String, Boolean> {
        if (body == null) return "" to false
        val limit = maxBytes.coerceAtLeast(1024)
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        var truncated = false
        body.byteStream().use { input ->
            while (true) {
                checkActive()
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException("cancelled")
                val toRead = minOf(buf.size, (limit - total) + 1)
                val n = input.read(buf, 0, toRead)
                if (n < 0) break
                checkActive()
                if (total + n > limit) {
                    val remain = limit - total
                    if (remain > 0) baos.write(buf, 0, remain)
                    truncated = true
                    break
                }
                baos.write(buf, 0, n)
                total += n
            }
        }
        return baos.toString(Charsets.UTF_8.name()) to truncated
    }

    /** 把插件工具定义转成 ToolDef */
    fun toToolDef(t: PluginTool): ToolDef {
        val schema = runCatching { json.parseToJsonElement(t.parameters) as? JsonObject }
            .getOrNull() ?: buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", buildJsonObject {})
        }
        val method = t.endpoint.method.trim().uppercase(Locale.US)
        val risk = if (method == "GET" || method == "HEAD") ToolDef.Risk.LOW else ToolDef.Risk.MEDIUM
        return ToolDef(
            name = t.name,
            description = t.description.ifBlank { "插件工具 ${t.name}" },
            parameters = schema,
            risk = risk,
        ) { args -> executeTool(t, args) }
    }

    internal fun clientForProxy(proxyUrl: String?): OkHttpClient {
        val resolved = proxyUrl?.trim().orEmpty()
        if (resolved.isEmpty() || ProxySupport.parseProxy(resolved) == null) return LlmClient
        val cached = cachedProxyClient
        if (cached != null && cached.first == resolved) return cached.second
        val created = ProxySupport.applyProxy(LlmClient.newBuilder(), resolved).build()
        cachedProxyClient = resolved to created
        return created
    }

    private suspend fun resolveGlobalProxyUrl(): String = try {
        cn.adgry.maling.MaLingApp.instance.settingsRepo.settings.first().globalProxyUrl
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ""
    }

    /** 执行插件工具 */
    private suspend fun executeTool(t: PluginTool, argsJson: String): String = withContext(Dispatchers.IO) {
        try {
            val req = buildRequest(t, argsJson)
            val client = clientForProxy(resolveGlobalProxyUrl())
            val call = client.newCall(req)
            call.await().use { resp ->
                val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        runCatching { call.cancel() }
                        runCatching { resp.close() }
                    }
                }
                try {
                    val (body, _) = readBoundedBody(resp.body) { coroutineContext.ensureActive() }
                    if (!resp.isSuccessful) return@withContext "HTTP ${resp.code}: ${body.take(500)}"
                    val resolvedPath = t.endpoint.resultPath?.let { substitutePlain(it, parseArgsObj(argsJson)) }
                    extractResult(resolvedPath, body)
                } catch (e: Exception) {
                    coroutineContext.ensureActive()
                    throw e
                } finally {
                    cancelHandle?.dispose()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        }
    }

    internal fun buildRequest(t: PluginTool, argsJson: String): Request {
        val argsObj = parseArgsObj(argsJson)
        val url = substituteUrl(t.endpoint.url, argsObj)
        val builder = Request.Builder().url(url)
        t.endpoint.headers.forEach { (k, v) ->
            val resolvedVal = substituteHeader(v, argsObj)
            builder.addHeader(k, resolvedVal)
        }
        val method = t.endpoint.method.trim().uppercase(Locale.US)
        if (method == "GET" || method == "HEAD" || (method == "DELETE" && t.endpoint.bodyTemplate == null)) {
            builder.method(method, null)
        } else {
            val bodyText = t.endpoint.bodyTemplate?.let { substituteBody(it, argsObj) } ?: argsJson
            val contentType = if (isJsonLike(bodyText)) "application/json; charset=utf-8" else "text/plain; charset=utf-8"
            builder.method(method, bodyText.toRequestBody(contentType.toMediaType()))
        }
        return builder.build()
    }

    private fun parseArgsObj(argsJson: String): JsonObject? =
        runCatching { json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()

    private fun elementToRawString(el: JsonElement?): String = when (el) {
        null, is JsonNull -> ""
        is JsonPrimitive -> el.contentOrNull.orEmpty()
        is JsonObject, is JsonArray -> el.toString()
    }

    private fun urlEncodeComponent(value: String): String {
        if (value.isEmpty()) return ""
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun isJsonLike(text: String): Boolean {
        val trimmed = text.trimStart()
        return trimmed.startsWith("{") || trimmed.startsWith("[")
    }

    /** URL 模板替换：对所有 {{param}} 做百分号 URL 编码，缺省参数清空占位符 */
    internal fun substituteUrl(template: String, argsObj: JsonObject?): String {
        return placeholderRegex.replace(template) { m ->
            val key = m.groupValues[1]
            val raw = elementToRawString(argsObj?.get(key))
            urlEncodeComponent(raw)
        }.replace(" ", "%20")
    }

    /** Header 模板替换：缺省参数清空，剥离 CR/LF 防止 Header 注入 */
    internal fun substituteHeader(template: String, argsObj: JsonObject?): String {
        return placeholderRegex.replace(template) { m ->
            val key = m.groupValues[1]
            elementToRawString(argsObj?.get(key))
        }.replace("\r", "").replace("\n", "")
    }

    /** 简单明文替换（如 resultPath 中的 {{param}}） */
    private fun substitutePlain(template: String, argsObj: JsonObject?): String {
        return placeholderRegex.replace(template) { m ->
            val key = m.groupValues[1]
            elementToRawString(argsObj?.get(key))
        }
    }

    /**
     * Body 模板替换：
     * - 非 JSON 模板直接原样替换并清空缺失占位
     * - JSON 模板中：字符串字面量内的 {{param}} 做 JSON 字符串转义；字符串外的 {{param}} 输出合法 JSON 字面量（null/数字/布尔/对象/数组/加引号字符串）
     */
    internal fun substituteBody(template: String, argsObj: JsonObject?): String {
        if (!isJsonLike(template)) {
            return substitutePlain(template, argsObj)
        }
        val sb = StringBuilder(template.length + 32)
        var inString = false
        var escaped = false
        var i = 0
        while (i < template.length) {
            val ch = template[i]
            if (ch == '{' && i + 1 < template.length && template[i + 1] == '{') {
                val end = template.indexOf("}}", startIndex = i + 2)
                if (end > i + 2) {
                    val key = template.substring(i + 2, end).trim()
                    if (placeholderKeyRegex.matches(key)) {
                        val v = argsObj?.get(key)
                        if (inString) {
                            val raw = elementToRawString(v)
                            sb.append(jsonEscapeContent(raw))
                        } else {
                            when (v) {
                                null, is JsonNull -> sb.append("null")
                                else -> sb.append(v.toString())
                            }
                        }
                        i = end + 2
                        continue
                    }
                }
            }
            sb.append(ch)
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else if (ch == '"') {
                inString = true
            }
            i++
        }
        return sb.toString()
    }

    private fun jsonEscapeContent(raw: String): String =
        JsonPrimitive(raw).toString().removeSurrounding("\"")

    /**
     * 路径提取：支持对象键与数组下标（如 `current_condition.0.temp_C` 或 `data[0].value`），
     * 缺省/无法解析时回退原文截断。
     */
    internal fun extractResult(path: String?, body: String): String {
        val normalized = path
            ?.trim()
            ?.replace(bracketIndexRegex, ".$1")
            ?.trim('.')
            .orEmpty()
        if (normalized.isEmpty()) return body.take(8000)
        return try {
            var el: JsonElement = json.parseToJsonElement(body)
            val segments = normalized.split('.').filter { it.isNotEmpty() }
            if (segments.isEmpty()) return body.take(8000)
            for (seg in segments) {
                el = when (el) {
                    is JsonObject -> el[seg]
                        ?: el.entries.firstOrNull { it.key.equals(seg, ignoreCase = true) }?.value
                        ?: return body.take(8000)
                    is JsonArray -> {
                        val idx = seg.toIntOrNull() ?: return body.take(8000)
                        if (idx !in el.indices) return body.take(8000)
                        el[idx]
                    }
                    else -> return body.take(8000)
                }
            }
            when (el) {
                is JsonNull -> ""
                is JsonPrimitive -> el.contentOrNull.orEmpty().take(8000)
                else -> el.toString().take(8000)
            }
        } catch (_: Exception) {
            body.take(8000)
        }
    }

    /** 内置 http_request 工具的原始执行（支持 headers 为 JSON Object 或 JSON 字符串，并遵循全局代理） */
    suspend fun executeRaw(argsJson: String): String = withContext(Dispatchers.IO) {
        try {
            val url = JsonArg.string(argsJson, "url")?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return@withContext "ERROR: 缺少 url"
            val method = (JsonArg.string(argsJson, "method") ?: "GET").trim().uppercase(Locale.US)
            val builder = Request.Builder().url(url)
            val headersObj = JsonArg.obj(argsJson, "headers")
                ?: JsonArg.string(argsJson, "headers")?.let { h ->
                    runCatching { json.parseToJsonElement(h) as? JsonObject }.getOrNull()
                }
            headersObj?.forEach { (k, v) ->
                if (v is JsonNull) return@forEach
                val hv = elementToRawString(v).replace("\r", "").replace("\n", "")
                builder.addHeader(k, hv)
            }
            val body = JsonArg.string(argsJson, "body")
            if (method == "GET" || method == "HEAD" || (method == "DELETE" && body == null)) {
                builder.method(method, null)
            } else {
                val contentType = if (url.contains("json", ignoreCase = true) || (body != null && isJsonLike(body)))
                    "application/json; charset=utf-8" else "text/plain; charset=utf-8"
                builder.method(method, (body ?: "").toRequestBody(contentType.toMediaType()))
            }
            val client = clientForProxy(resolveGlobalProxyUrl())
            val call = client.newCall(builder.build())
            call.await().use { resp ->
                val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                    if (cause != null) {
                        runCatching { call.cancel() }
                        runCatching { resp.close() }
                    }
                }
                try {
                    val (respBody, truncated) = readBoundedBody(resp.body) { coroutineContext.ensureActive() }
                    if (!resp.isSuccessful) {
                        "HTTP ${resp.code}: ${respBody.take(500)}"
                    } else {
                        val out = respBody.take(20000)
                        if (truncated && respBody.length <= 20000) "$out\n…（响应体超过 ${MAX_RESPONSE_BYTES / 1024} KB，已截断）" else out
                    }
                } catch (e: Exception) {
                    coroutineContext.ensureActive()
                    throw e
                } finally {
                    cancelHandle?.dispose()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "ERROR: ${e.message}"
        }
    }
}
