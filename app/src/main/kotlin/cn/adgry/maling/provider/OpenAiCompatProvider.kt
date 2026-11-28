package cn.adgry.maling.provider

import cn.adgry.maling.data.KeyRotator
import cn.adgry.maling.data.ModelTestResult
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.util.describe
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.IOException

/** OpenAI 兼容协议（GLM/DeepSeek/Kimi/OpenAI/OpenRouter/Groq 等） */
object OpenAiCompatProvider {

    private val GLM_THINKING_REGEX = Regex("""glm[-_]?(4\.[5-9]|5(?:\b|[-_.])|z1)""", RegexOption.IGNORE_CASE)
    private const val MIN_THINKING_BUDGET = 1024
    private const val MAX_THINKING_BUDGET = 64_000

    internal fun normalizeReasoningEffort(effort: String): String = when (normalizeReasoningEffortLevel(effort)) {
        "minimal" -> "minimal"
        "low" -> "low"
        "medium" -> "medium"
        "high", "xhigh", "max", "ultra" -> "high"
        else -> ""
    }

    /**
     * Wave 10 多协议推理参数解析（纯函数可单测）：
     * - 未显式指定 [effort] 且未指定正数 [thinkingBudgetOverride] 时返回空 Map，不向代理注入多余字段；
     * - Qwen3 / QwQ：输出 `enable_thinking: true|false`（开启且带自定义预算时附带 `thinking_budget`）；
     * - DeepSeek / GLM-4.5+ / GLM-5 / Doubao：输出 `thinking: {"type": "enabled"|"disabled"}`；
     * - OpenAI / GPT-5+ / GPT-6+ / o 系列及通用兼容模型：开启时输出标准 `reasoning_effort`（`"off"` 时省略防代理 400）。
     * 若上游代理不支持思考字段，AgentEngine 既有 HTTP 400 降级重试会清空思考参数并重试。
     */
    fun resolveThinkingPayloadParams(
        modelId: String,
        effort: String,
        thinkingBudgetOverride: Int? = null,
    ): Map<String, JsonElement> {
        val level = normalizeReasoningEffortLevel(effort)
        val explicitBudget = thinkingBudgetOverride?.takeIf { it > 0 }?.coerceIn(MIN_THINKING_BUDGET, MAX_THINKING_BUDGET)
        val isExplicitOff = level == "off"
        val isExplicitOn = !isExplicitOff && (level.isNotEmpty() || explicitBudget != null)
        if (!isExplicitOff && !isExplicitOn) return emptyMap()

        val m = modelId.trim().lowercase()
        val isQwenThinking = m.contains("qwen3") || m.contains("qwen-3") || m.contains("qwq")
        if (isQwenThinking) {
            return buildMap {
                put("enable_thinking", JsonPrimitive(isExplicitOn))
                if (isExplicitOn && explicitBudget != null) {
                    put("thinking_budget", JsonPrimitive(explicitBudget))
                }
            }
        }

        val isThinkingObjectModel = m.contains("deepseek") ||
            m.contains("doubao") ||
            GLM_THINKING_REGEX.containsMatchIn(m)
        if (isThinkingObjectModel) {
            val mode = if (isExplicitOn) "enabled" else "disabled"
            return mapOf(
                "thinking" to buildJsonObject {
                    put("type", mode)
                },
            )
        }

        // OpenAI / GPT-5+ / GPT-6+ / o-series / Claude-via-proxy 等标准 reasoning_effort 协议
        if (isExplicitOff) return emptyMap()
        val openAiEffort = normalizeReasoningEffort(level).ifEmpty {
            if (explicitBudget != null) "medium" else ""
        }
        return if (openAiEffort.isNotEmpty()) {
            mapOf("reasoning_effort" to JsonPrimitive(openAiEffort))
        } else {
            emptyMap()
        }
    }

    fun chatRequest(
        p: ProviderConfig,
        model: String,
        turns: List<ChatTurn>,
        tools: List<JsonObject>,
        stream: Boolean,
        reasoningEffort: String = "",
        temperature: Float? = null,
        topP: Float? = null,
        maxTokens: Int? = null,
        thinkingBudgetOverride: Int? = null,
    ): Request {
        val messages = turns.map { t ->
            buildJsonObject {
                put("role", t.role)
                when {
                    t.role == "assistant" && t.toolCalls.isNotEmpty() -> {
                        put("content", if (t.content.isBlank()) JsonNull else JsonPrimitive(t.content))
                        if (!t.thinking.isNullOrBlank()) {
                            put("reasoning_content", t.thinking)
                        }
                        put("tool_calls", buildJsonArray {
                            t.toolCalls.forEach { tc ->
                                add(buildJsonObject {
                                    put("id", tc.id)
                                    put("type", "function")
                                    put("function", buildJsonObject {
                                        put("name", tc.name)
                                        put("arguments", tc.argsJson)
                                    })
                                })
                            }
                        })
                    }
                    t.role == "tool" -> {
                        put("tool_call_id", t.toolCallId ?: "")
                        put("content", t.content)
                    }
                    else -> if (t.role == "user" && t.images.isNotEmpty()) {
                        put("content", buildJsonArray {
                            if (t.content.isNotBlank()) add(buildJsonObject { put("type", "text"); put("text", t.content) })
                            t.images.forEach { im ->
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject { put("url", "data:${im.mime};base64,${im.base64}") })
                                })
                            }
                        })
                    } else {
                        put("content", t.content)
                    }
                }
            }
        }
        val thinkingParams = resolveThinkingPayloadParams(model, reasoningEffort, thinkingBudgetOverride)
        val body = buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray { messages.forEach { add(it) } })
            put("stream", stream)
            thinkingParams.forEach { (k, v) -> put(k, v) }
            if (temperature != null) put("temperature", temperature)
            if (topP != null) put("top_p", topP)
            if (maxTokens != null && maxTokens > 0) put("max_tokens", maxTokens)
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    tools.forEach { t -> add(buildJsonObject { put("type", "function"); put("function", t) }) }
                })
                put("tool_choice", "auto")
            }
        }
        val key = KeyRotator.acquire(p)
        return Request.Builder()
            .url("${p.endpoint()}/chat/completions")
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
            .header("Content-Type", "application/json")
            .applyCustomHeaders(p.customHeaders)
            .post(jsonBody(body))
            .build()
    }

    /** SSE 行 → 事件流（支持无 choices 的 usage 尾帧、内联 JSON error、跳过空 reasoning） */
    fun parseSseLine(line: String): List<StreamEvent> {
        val trimmed = line.trim()
        val data = when {
            trimmed.startsWith("data:") -> trimmed.removePrefix("data:").trim()
            trimmed.startsWith("{") -> trimmed
            else -> return emptyList()
        }
        if (data == "[DONE]" || data == "null" || data.isBlank()) return emptyList()
        val obj = runCatching { LlmJson.parseToJsonElement(data) }.getOrNull() as? JsonObject
            ?: return emptyList()

        // 优先识别流内联错误（HTTP 200 下网关返回 {"error": {...}}）
        obj["error"]?.let { errEl ->
            if (errEl !is JsonNull) {
                val errMsg = when (errEl) {
                    is JsonObject -> (errEl["message"] as? JsonPrimitive)?.contentOrNull
                        ?: (errEl["error"] as? JsonPrimitive)?.contentOrNull
                        ?: (errEl["code"] as? JsonPrimitive)?.contentOrNull
                        ?: errEl.toString()
                    is JsonPrimitive -> errEl.contentOrNull ?: errEl.toString()
                    else -> errEl.toString()
                }
                return listOf(StreamEvent.Error(IOException("API 错误: $errMsg")))
            }
        }

        val events = mutableListOf<StreamEvent>()
        // usage（部分服务在 choices 为空的最后一个 chunk 才返回，必须保留返回）
        (obj["usage"] as? JsonObject)?.let { u ->
            val it2 = (u["prompt_tokens"] as? JsonPrimitive)?.longOrNull ?: 0L
            val ot = (u["completion_tokens"] as? JsonPrimitive)?.longOrNull ?: 0L
            val ct = ((u["prompt_tokens_details"] as? JsonObject)
                ?.get("cached_tokens") as? JsonPrimitive)?.longOrNull
                ?: (u["cached_tokens"] as? JsonPrimitive)?.longOrNull ?: 0L
            events.add(StreamEvent.Usage(it2, ot, ct))
        }

        val choices = obj["choices"] as? JsonArray ?: return events
        if (choices.isEmpty()) return events
        val choice0 = choices[0] as? JsonObject ?: return events
        val delta = choice0["delta"] as? JsonObject
        if (delta != null) {
            val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
                ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
            if (!reasoning.isNullOrEmpty()) {
                events.add(StreamEvent.Reasoning(reasoning))
            }
            (delta["content"] as? JsonPrimitive)?.contentOrNull?.let {
                if (it.isNotEmpty()) events.add(StreamEvent.Delta(it))
            }
            (delta["tool_calls"] as? JsonArray)?.forEach { tcEl ->
                val tc = tcEl as? JsonObject ?: return@forEach
                val idx = (tc["index"] as? JsonPrimitive)?.intOrNull ?: -1
                val fn = tc["function"] as? JsonObject
                events.add(
                    StreamEvent.ToolCallDelta(
                        index = idx,
                        id = (tc["id"] as? JsonPrimitive)?.contentOrNull,
                        name = (fn?.get("name") as? JsonPrimitive)?.contentOrNull,
                        argsFragment = (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull ?: "",
                    )
                )
            }
        }
        (choice0["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let {
            if (it != "null" && it.isNotEmpty()) events.add(StreamEvent.Done(it))
        }
        return events
    }

    /** 模型自动识别：GET {base}/models */
    suspend fun listModels(p: ProviderConfig, globalProxyUrl: String = ""): List<String> {
        val key = KeyRotator.acquire(p)
        val req = Request.Builder()
            .url("${p.endpoint()}/models")
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
            .applyCustomHeaders(p.customHeaders)
            .get().build()
        testClientFor(p, globalProxyUrl).newCall(req).await().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${readBodyPrefix(resp.body, 200)}")
            val body = resp.body?.string() ?: ""
            val obj = LlmJson.parseToJsonElement(body) as? JsonObject ?: return emptyList()
            val data = obj["data"] as? JsonArray ?: return emptyList()
            return data.mapNotNull { m ->
                (m as? JsonObject)?.get("id")?.let { (it as? JsonPrimitive)?.contentOrNull }
            }.sorted()
        }
    }

    /** 连接测试：GET {base}/models */
    suspend fun testConnection(p: ProviderConfig, globalProxyUrl: String = ""): Result<String> = try {
        val key = KeyRotator.acquire(p)
        val req = Request.Builder()
            .url("${p.endpoint()}/models")
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
            .applyCustomHeaders(p.customHeaders)
            .get().build()
        testClientFor(p, globalProxyUrl).newCall(req).await().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${readBodyPrefix(resp.body, 160)}")
            val body = resp.body?.string() ?: ""
            val count = runCatching {
                ((LlmJson.parseToJsonElement(body) as? JsonObject)?.get("data") as? JsonArray)?.size
            }.getOrNull()
            Result.success(if (count != null) "HTTP ${resp.code}（$count 个模型）" else "HTTP ${resp.code}")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    /** 单模型三项测试：延迟 / 流式 / 工具支持（对标 rikkahub ProviderConnectionTester） */
    suspend fun testModel(p: ProviderConfig, model: String, globalProxyUrl: String = ""): ModelTestResult {
        val client = testClientFor(p, globalProxyUrl)
        var result = ModelTestResult()
        try {
            // 1. 非流式延迟
            val t0 = System.currentTimeMillis()
            val req = chatRequest(p, model, listOf(ChatTurn("user", "ping")), emptyList(), stream = false)
            client.newCall(req).await().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${readBodyPrefix(resp.body, 200)}")
                readBodyPrefix(resp.body, 1024)
            }
            result = result.copy(latencyMs = System.currentTimeMillis() - t0)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return result.copy(error = "非流式失败: ${e.describe()}")
        }
        try {
            // 2. 流式
            val req = chatRequest(p, model, listOf(ChatTurn("user", "say hi")), emptyList(), stream = true)
            var gotDelta = false
            streamPost(client, req) { line ->
                parseSseLine(line).forEach { ev ->
                    if (ev is StreamEvent.Error) throw ev.throwable
                    if (ev is StreamEvent.Delta && ev.text.isNotBlank()) gotDelta = true
                }
            }
            result = result.copy(streamOk = gotDelta)
            if (!gotDelta) result = result.copy(error = "流式无内容输出")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            result = result.copy(error = "流式失败: ${e.describe()}")
        }
        try {
            // 3. 工具调用支持
            val testTool = buildJsonObject {
                put("name", "echo_test")
                put("description", "回显文本的测试工具")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject { put("text", buildJsonObject { put("type", "string") }) })
                    put("required", buildJsonArray { add(JsonPrimitive("text")) })
                })
            }
            val req = chatRequest(p, model, listOf(ChatTurn("user", "调用 echo_test 工具回显 hello")), listOf(testTool), stream = false)
            client.newCall(req).await().use { resp ->
                val body = resp.body?.string() ?: ""
                if (resp.isSuccessful) {
                    val obj = LlmJson.parseToJsonElement(body) as? JsonObject
                    val msg = ((obj?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject)
                        ?.get("message") as? JsonObject
                    if ((msg?.get("tool_calls") as? JsonArray)?.isNotEmpty() == true) {
                        result = result.copy(toolsOk = true)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            result = result.copy(error = result.error?.let { "$it; 工具测试失败: ${e.describe()}" } ?: "工具测试失败: ${e.describe()}")
        }
        return result
    }
}
