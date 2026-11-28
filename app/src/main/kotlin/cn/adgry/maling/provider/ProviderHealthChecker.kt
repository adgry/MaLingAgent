package cn.adgry.maling.provider

import cn.adgry.maling.data.KeyRotator
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.DebugLog
import cn.adgry.maling.util.ProxySupport
import cn.adgry.maling.util.describe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** 提供商健康探测状态 */
enum class ProviderHealthStatus {
    OK,
    SLOW,
    AUTH_ERROR,
    UNREACHABLE,
    DISABLED,
}

/** 单提供商健康检查结果（绝不包含原始 API Key） */
data class ProviderHealthResult(
    val providerId: String,
    val status: ProviderHealthStatus,
    val latencyMs: Long? = null,
    val httpCode: Int? = null,
    val detail: String = "",
)

/**
 * 提供商批量健康巡检引擎（零计费轻量探活 + 有界并发 + 共享 LlmClient 连接池）：
 * - OpenAI 兼容：`GET {base}/models`
 * - Anthropic：`GET {base}/v1/models?limit=200`（带 `x-api-key` + `anthropic-version`）
 * - Ollama：`GET {base}/api/tags`
 * - 统一复用 `ProxySupport` 全局/独立代理、`customHeaders` 及 `KeyRotator`（只读挑非冷却 Key，不消耗 RPM 配额）
 * - 严格脱敏：任何错误详情与日志绝不泄漏 API 密钥原文
 */
object ProviderHealthChecker {

    const val PROBE_TIMEOUT_MS: Long = 8_000L
    const val SLOW_THRESHOLD_MS: Long = 2_500L
    const val MAX_CONCURRENCY: Int = 4

    private const val MAX_PROXY_CACHE = 32
    private const val MAX_DETAIL_LEN = 140

    private val probeBaseClient: OkHttpClient = LlmClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val probeClientCache = ConcurrentHashMap<String, OkHttpClient>()

    internal fun probeClientFor(provider: ProviderConfig, globalProxyUrl: String = ""): OkHttpClient {
        val resolved = ProxySupport.resolveProxyUrl(provider.proxyUrl, globalProxyUrl)
        if (resolved.isEmpty()) return probeBaseClient
        probeClientCache[resolved]?.let { return it }
        if (probeClientCache.size >= MAX_PROXY_CACHE) {
            probeClientCache.clear()
        }
        return probeClientCache.computeIfAbsent(resolved) { proxyUrl ->
            val builder = probeBaseClient.newBuilder()
            ProxySupport.applyProxy(builder, proxyUrl)
            builder.build()
        }
    }

    /** 并行探测全部提供商（有界并发 + 互不传染失败 + 保留原始顺序） */
    suspend fun checkAll(
        providers: List<ProviderConfig>,
        globalProxyUrl: String = "",
        concurrency: Int = MAX_CONCURRENCY,
        timeoutMs: Long = PROBE_TIMEOUT_MS,
    ): Map<String, ProviderHealthResult> = checkAllWithClient(
        providers = providers,
        clientFactory = { p -> probeClientFor(p, globalProxyUrl) },
        timeoutMs = timeoutMs,
        concurrency = concurrency,
    )

    /** 探测单个提供商的非计费连通性与延迟 */
    suspend fun checkSingle(
        provider: ProviderConfig,
        globalProxyUrl: String = "",
        timeoutMs: Long = PROBE_TIMEOUT_MS,
    ): ProviderHealthResult = checkSingleWithClient(
        provider = provider,
        client = probeClientFor(provider, globalProxyUrl),
        timeoutMs = timeoutMs,
    )

    internal suspend fun checkAllWithClient(
        providers: List<ProviderConfig>,
        clientFactory: (ProviderConfig) -> OkHttpClient,
        timeoutMs: Long = PROBE_TIMEOUT_MS,
        concurrency: Int = MAX_CONCURRENCY,
    ): Map<String, ProviderHealthResult> {
        if (providers.isEmpty()) return emptyMap()
        val gate = Semaphore(concurrency.coerceAtLeast(1))
        val results = supervisorScope {
            providers.map { provider ->
                async(Dispatchers.IO) {
                    if (!provider.enabled) {
                        ProviderHealthResult(
                            providerId = provider.id,
                            status = ProviderHealthStatus.DISABLED,
                            detail = "已停用",
                        )
                    } else {
                        gate.withPermit {
                            checkSingleWithClient(provider, clientFactory(provider), timeoutMs)
                        }
                    }
                }
            }.awaitAll()
        }
        val ordered = LinkedHashMap<String, ProviderHealthResult>(results.size)
        for (r in results) {
            ordered[r.providerId] = r
        }
        return ordered
    }

    internal suspend fun checkSingleWithClient(
        provider: ProviderConfig,
        client: OkHttpClient,
        timeoutMs: Long = PROBE_TIMEOUT_MS,
    ): ProviderHealthResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        if (!provider.enabled) {
            return@withContext ProviderHealthResult(
                providerId = provider.id,
                status = ProviderHealthStatus.DISABLED,
                detail = "已停用",
            )
        }
        val probeUrl = probeUrlFor(provider)
        val parsedUrl = probeUrl.toHttpUrlOrNull()
        if (provider.baseUrl.isBlank() || parsedUrl == null ||
            (parsedUrl.scheme != "http" && parsedUrl.scheme != "https")
        ) {
            return@withContext ProviderHealthResult(
                providerId = provider.id,
                status = ProviderHealthStatus.UNREACHABLE,
                detail = if (provider.baseUrl.isBlank()) "未配置 Base URL" else "Base URL 格式无效",
            )
        }

        val req = buildProbeRequest(provider, probeUrl)
        val startNs = System.nanoTime()
        try {
            withTimeout(timeoutMs.coerceAtLeast(100L)) {
                client.newCall(req).await().use { resp ->
                    val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    if (resp.isRedirect && req.isHttps) {
                        val loc = resp.header("Location")?.trim().orEmpty()
                        if (loc.startsWith("http://", ignoreCase = true)) {
                            return@withTimeout ProviderHealthResult(
                                providerId = provider.id,
                                status = ProviderHealthStatus.UNREACHABLE,
                                latencyMs = elapsedMs,
                                httpCode = resp.code,
                                detail = "已拦截不安全的 HTTPS→HTTP 降级重定向",
                            )
                        }
                    }
                    val (status, detail) = classifyProbeOutcome(
                        httpCode = resp.code,
                        latencyMs = elapsedMs,
                        errorMessage = null,
                    )
                    ProviderHealthResult(
                        providerId = provider.id,
                        status = status,
                        latencyMs = elapsedMs,
                        httpCode = resp.code,
                        detail = redactProviderSecrets(detail, provider),
                    )
                }
            }
        } catch (_: TimeoutCancellationException) {
            coroutineContext.ensureActive()
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            val secLabel = if (timeoutMs >= 1000L) "${timeoutMs / 1000L}s" else "${timeoutMs}ms"
            val (status, detail) = classifyProbeOutcome(
                httpCode = null,
                latencyMs = elapsedMs,
                errorMessage = "请求超时（>$secLabel）",
            )
            ProviderHealthResult(
                providerId = provider.id,
                status = status,
                latencyMs = elapsedMs,
                httpCode = null,
                detail = redactProviderSecrets(detail, provider),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            coroutineContext.ensureActive()
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            val safeErr = redactProviderSecrets(e.describe(), provider)
            val (status, detail) = classifyProbeOutcome(
                httpCode = null,
                latencyMs = elapsedMs,
                errorMessage = safeErr,
            )
            DebugLog.w("HealthCheck", "probe failed provider=${provider.name} detail=$detail")
            ProviderHealthResult(
                providerId = provider.id,
                status = status,
                latencyMs = elapsedMs,
                httpCode = null,
                detail = redactProviderSecrets(detail, provider),
            )
        }
    }

    /**
     * 纯函数分类探活结果（零副作用，供单元测试与 UI 展示复用）：
     * - `401`/`403` -> `AUTH_ERROR`
     * - `2xx`/`404`/`405` -> `< 2500ms` 为 `OK`，`>= 2500ms` 为 `SLOW`
     * - `3xx` -> `UNREACHABLE`（禁止自动重定向以防凭证跨主机转发）
     * - 其余 HTTP 状态码或网络错误/超时 -> `UNREACHABLE`
     */
    fun classifyProbeOutcome(
        httpCode: Int?,
        latencyMs: Long,
        errorMessage: String?,
    ): Pair<ProviderHealthStatus, String> {
        val safeLatency = latencyMs.coerceAtLeast(0L)
        val rawDetail = when {
            httpCode == 401 || httpCode == 403 ->
                return ProviderHealthStatus.AUTH_ERROR to "鉴权失败（HTTP $httpCode）"
            httpCode != null && (httpCode in 200..299 || httpCode == 404 || httpCode == 405) -> {
                if (safeLatency >= SLOW_THRESHOLD_MS) {
                    return ProviderHealthStatus.SLOW to "延迟较高（${safeLatency}ms · HTTP $httpCode）"
                }
                return ProviderHealthStatus.OK to "正常（${safeLatency}ms · HTTP $httpCode）"
            }
            httpCode != null && httpCode in 300..399 ->
                "发生重定向（HTTP $httpCode，已拒绝转发凭证）"
            httpCode == 429 ->
                "触发限流（HTTP 429 · ${safeLatency}ms）"
            httpCode != null && httpCode in 500..599 ->
                "服务端异常（HTTP $httpCode）"
            httpCode != null ->
                "异常响应（HTTP $httpCode）"
            else ->
                errorMessage?.trim()?.takeIf { it.isNotEmpty() } ?: "网络不可达"
        }
        val safeDetail = DebugLog.redact(rawDetail).take(MAX_DETAIL_LEN)
        return ProviderHealthStatus.UNREACHABLE to safeDetail
    }

    /** 协议感知探活 URL（均为非计费只读端点） */
    internal fun probeUrlFor(provider: ProviderConfig): String {
        val ep = provider.endpoint().trim()
        if (ep.isEmpty()) return ""
        return when (provider.type) {
            ProviderType.OPENAI_COMPAT -> when {
                ep.endsWith("/chat/completions", ignoreCase = true) ->
                    ep.dropLast("/chat/completions".length) + "/models"
                ep.endsWith("/models", ignoreCase = true) -> ep
                else -> "$ep/models"
            }
            ProviderType.ANTHROPIC -> AnthropicProvider.modelsUrl(ep)
            ProviderType.OLLAMA -> when {
                ep.endsWith("/api/chat", ignoreCase = true) ->
                    ep.dropLast("/api/chat".length) + "/api/tags"
                ep.endsWith("/api/tags", ignoreCase = true) -> ep
                else -> "$ep/api/tags"
            }
        }
    }

    /** 从 KeyRotator 池中挑选一个非冷却 Key（只读 snapshot，绝不消耗聊天 RPM 配额） */
    internal fun resolveProbeApiKey(provider: ProviderConfig): String {
        val pool = runCatching { KeyRotator.snapshot(provider) }.getOrDefault(emptyList())
        val active = pool.firstOrNull { (_, status) -> !status.startsWith("冷却") }?.first?.key
        if (!active.isNullOrBlank()) return active.trim()
        val anyFromPool = pool.firstOrNull()?.first?.key
        if (!anyFromPool.isNullOrBlank()) return anyFromPool.trim()
        return provider.apiKey.trim()
    }

    internal fun buildProbeRequest(provider: ProviderConfig, probeUrl: String = probeUrlFor(provider)): Request {
        val key = resolveProbeApiKey(provider)
        val builder = Request.Builder()
            .url(probeUrl)
            .header("User-Agent", AppConfig.USER_AGENT_PREFIX)
            .header("Accept", "application/json")
        when (provider.type) {
            ProviderType.OPENAI_COMPAT, ProviderType.OLLAMA -> {
                if (key.isNotBlank()) builder.header("Authorization", "Bearer $key")
            }
            ProviderType.ANTHROPIC -> {
                if (key.isNotBlank()) builder.header("x-api-key", key)
                builder.header("anthropic-version", "2023-06-01")
            }
        }
        return builder
            .applyCustomHeaders(provider.customHeaders)
            .get()
            .build()
    }

    internal fun redactProviderSecrets(text: String, provider: ProviderConfig): String {
        var out = DebugLog.redact(text)
        val secrets = buildList {
            if (provider.apiKey.isNotBlank()) add(provider.apiKey.trim())
            provider.apiKeys.forEach { ke ->
                if (ke.key.isNotBlank()) add(ke.key.trim())
            }
            provider.customHeaders.forEach { (k, v) ->
                val lower = k.lowercase()
                if (v.isNotBlank() && (lower.contains("auth") || lower.contains("key") || lower.contains("token") || lower.contains("secret"))) {
                    add(v.trim())
                }
            }
        }.filter { it.length >= 4 }.sortedByDescending { it.length }
        for (secret in secrets) {
            if (out.contains(secret)) {
                out = out.replace(secret, "***")
            }
        }
        return out.take(MAX_DETAIL_LEN)
    }
}
