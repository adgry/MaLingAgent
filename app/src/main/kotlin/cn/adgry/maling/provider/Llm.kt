package cn.adgry.maling.provider

import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

// ============ LLM 请求/回调统一模型 ============
data class ChatTurn(
    val role: String,
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val name: String? = null,
    /** Anthropic thinking 块原文与签名，开启 thinking 的多轮工具调用必须原样回传 */
    val thinking: String? = null,
    val thinkingSignature: String? = null,
    /** 用户消息携带的图片（base64，不含 data: 前缀） */
    val images: List<ImagePart> = emptyList(),
)

data class ImagePart(val mime: String, val base64: String)

sealed interface StreamEvent {
    data class Usage(val inputTokens: Long, val outputTokens: Long, val cachedTokens: Long) : StreamEvent
    data class Delta(val text: String) : StreamEvent
    data class Reasoning(val text: String) : StreamEvent
    data class ThinkingSignature(val signature: String) : StreamEvent
    data class ToolCallDelta(val index: Int, val id: String?, val name: String?, val argsFragment: String) : StreamEvent
    data class Done(val finishReason: String?) : StreamEvent
    data class Error(val throwable: Throwable) : StreamEvent
}

val LlmJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true }

val LlmClient = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(5, TimeUnit.MINUTES)
    .writeTimeout(60, TimeUnit.SECONDS)
    .build()

/** 测试专用客户端：总超时 90s，避免慢模型/断网把测试挂死（共享 LlmClient 连接池） */
val TestClient = LlmClient.newBuilder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(75, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .callTimeout(90, TimeUnit.SECONDS)
    .build()

/** 长连接 SSE 客户端（如 MCP SSE）：不限制 readTimeout/callTimeout，共享 LlmClient 连接池 */
val SseClient = LlmClient.newBuilder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .callTimeout(0, TimeUnit.SECONDS)
    .build()

// 按 (kind|proxyUrl) 缓存派生 OkHttpClient（基于 newBuilder() 共享连接池与线程池，零池泄漏）
private val proxyClientCache = ConcurrentHashMap<String, OkHttpClient>()
private const val MAX_PROXY_CLIENT_CACHE = 32

private fun cachedClient(kind: String, base: OkHttpClient, proxyUrl: String?): OkHttpClient {
    val norm = proxyUrl?.trim().orEmpty()
    if (norm.isEmpty()) return base
    val key = "$kind|$norm"
    proxyClientCache[key]?.let { return it }
    if (proxyClientCache.size >= MAX_PROXY_CLIENT_CACHE) {
        proxyClientCache.clear()
    }
    return proxyClientCache.computeIfAbsent(key) {
        val builder = base.newBuilder()
        ProxySupport.applyProxy(builder, norm)
        builder.build()
    }
}

fun llmClient(proxyUrl: String? = null): OkHttpClient =
    cachedClient("llm", LlmClient, proxyUrl)

fun llmClientFor(provider: ProviderConfig, globalProxyUrl: String = ""): OkHttpClient =
    llmClient(ProxySupport.resolveProxyUrl(provider.proxyUrl, globalProxyUrl))

fun testClient(proxyUrl: String? = null): OkHttpClient =
    cachedClient("test", TestClient, proxyUrl)

fun testClientFor(provider: ProviderConfig, globalProxyUrl: String = ""): OkHttpClient =
    testClient(ProxySupport.resolveProxyUrl(provider.proxyUrl, globalProxyUrl))

fun sseClient(proxyUrl: String? = null): OkHttpClient =
    cachedClient("sse", SseClient, proxyUrl)

/** 安全追加自定义请求头（过滤空名与换行注入；非法头静默跳过不崩请求） */
internal fun Request.Builder.applyCustomHeaders(headers: Map<String, String>): Request.Builder {
    if (headers.isEmpty()) return this
    headers.forEach { (rawK, rawV) ->
        val k = rawK.trim()
        val v = rawV.trim()
        if (k.isNotEmpty() && !k.contains('\r') && !k.contains('\n') && !v.contains('\r') && !v.contains('\n')) {
            runCatching { header(k, v) }
        }
    }
    return this
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) {
                cont.resume(response) { _, res, _ ->
                    runCatching { res.close() }
                }
            } else {
                runCatching { response.close() }
            }
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

/** POST JSON 并逐行回调（SSE），onLine 收到每行原始文本；取消时立刻关闭流并抛出 CancellationException */
suspend fun streamPost(
    client: OkHttpClient,
    request: Request,
    onLine: (String) -> Unit,
): Response = withContext(Dispatchers.IO) {
    val call = client.newCall(request)
    val response = call.await()
    // 取消响应性：协程一旦被取消（用户点停止）立即取消请求并关闭响应——阻塞中的 readLine 立刻退出
    val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
        if (cause != null) {
            runCatching { call.cancel() }
            runCatching { response.close() }
        }
    }
    try {
        if (!response.isSuccessful) {
            val body = response.body?.string()?.take(500) ?: ""
            throw IOException("HTTP ${response.code}: $body")
        }
        val body = response.body ?: throw IOException("空响应体")
        val reader = BufferedReader(InputStreamReader(body.byteStream()))
        while (true) {
            coroutineContext.ensureActive()
            val line = try {
                reader.readLine()
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                if (call.isCanceled()) throw CancellationException("Stream cancelled", e)
                throw e
            } ?: break
            if (line.isEmpty()) continue
            onLine(line)
        }
        response
    } finally {
        cancelHandle?.dispose()
        // 正常结束或异常（含取消强关导致的 IO 错误）都释放连接，防泄漏
        runCatching { response.close() }
    }
}

fun jsonBody(element: JsonElement): okhttp3.RequestBody =
    element.toString().toRequestBody("application/json; charset=utf-8".toMediaType())

fun jsonBody(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): okhttp3.RequestBody =
    jsonBody(buildJsonObject(block))
