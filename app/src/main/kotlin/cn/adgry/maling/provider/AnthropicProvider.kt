package cn.adgry.maling.provider

import cn.adgry.maling.data.KeyRotator
import cn.adgry.maling.data.ModelTestResult
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.util.describe
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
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

/** Anthropic Messages API */
object AnthropicProvider {

    internal const val MAX_TOOL_RESULT_CHARS = 28_000
    internal const val MAX_OUTPUT_CAP = 64_000
    internal const val MIN_THINKING_BUDGET = 1024

    /** 规范化 Messages 端点，避免 baseUrl 以 /v1 结尾时拼出 /v1/v1/messages */
    internal fun messagesUrl(baseUrl: String): String {
        val ep = baseUrl.trim().trimEnd('/')
        return when {
            ep.endsWith("/v1/messages", ignoreCase = true) -> ep
            ep.endsWith("/v1", ignoreCase = true) -> "$ep/messages"
            else -> "$ep/v1/messages"
        }
    }

    /** 规范化 Models 端点，避免 /v1/v1/models */
    internal fun modelsUrl(baseUrl: String): String {
        val ep = baseUrl.trim().trimEnd('/')
        return when {
            ep.endsWith("/v1/messages", ignoreCase = true) -> ep.dropLast("/messages".length) + "/models?limit=200"
            ep.endsWith("/v1", ignoreCase = true) -> "$ep/models?limit=200"
            else -> "$ep/v1/models?limit=200"
        }
    }

    /**
     * ChatTurn -> Anthropic messages。
     * 1. 相邻同角色消息合并：同一轮的多个 tool_result 必须在同一条 user 消息里。
     * 2. 带工具调用的 assistant 轮先回传 thinking 块（含 signature），否则开启 thinking 时续轮会 400。
     * 3. 空文本块会被 API 拒绝，一律跳过。
     * 4. 首条消息若为 assistant（如角色卡 firstMes），自动前置一条最小 user 消息，避免 HTTP 400。
     */
    internal fun turnsToBlocks(turns: List<ChatTurn>): JsonArray {
        val msgs = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        fun push(role: String, block: JsonObject) {
            val last = msgs.lastOrNull()
            if (last != null && last.first == role) last.second.add(block) else msgs.add(role to mutableListOf(block))
        }
        turns.filter { it.role != "system" }.forEach { t ->
            when {
                t.role == "assistant" -> {
                    if (t.toolCalls.isNotEmpty() && !t.thinking.isNullOrBlank() && !t.thinkingSignature.isNullOrBlank()) {
                        push("assistant", buildJsonObject {
                            put("type", "thinking")
                            put("thinking", t.thinking)
                            put("signature", t.thinkingSignature)
                        })
                    }
                    if (t.toolCalls.isNotEmpty() && t.redactedThinking.isNotEmpty()) {
                        t.redactedThinking.forEach { data ->
                            if (data.isNotBlank()) {
                                push("assistant", buildJsonObject {
                                    put("type", "redacted_thinking")
                                    put("data", data)
                                })
                            }
                        }
                    }
                    if (t.content.isNotBlank()) push("assistant", buildJsonObject { put("type", "text"); put("text", t.content) })
                    t.toolCalls.forEach { tc ->
                        val inputObj = runCatching { LlmJson.parseToJsonElement(tc.argsJson) as? JsonObject }.getOrNull()
                            ?: buildJsonObject {}
                        push("assistant", buildJsonObject {
                            put("type", "tool_use")
                            put("id", tc.id)
                            put("name", tc.name)
                            put("input", inputObj)
                        })
                    }
                }
                t.role == "tool" -> push("user", buildJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", t.toolCallId ?: "")
                    put("content", t.content.take(MAX_TOOL_RESULT_CHARS))
                })
                else -> {
                    t.images.forEach { im ->
                        push("user", buildJsonObject {
                            put("type", "image")
                            put("source", buildJsonObject {
                                put("type", "base64")
                                put("media_type", im.mime)
                                put("data", im.base64)
                            })
                        })
                    }
                    if (t.content.isNotBlank()) push("user", buildJsonObject { put("type", "text"); put("text", t.content) })
                }
            }
        }
        // Anthropic Messages API 强制要求第一条消息 role == "user"（修复角色卡 firstMes 触发 HTTP 400）
        if (msgs.isNotEmpty() && msgs.first().first != "user") {
            msgs.add(0, "user" to mutableListOf(buildJsonObject {
                put("type", "text")
                put("text", "（开始对话）")
            }))
        }
        return buildJsonArray {
            msgs.forEach { (role, blocks) ->
                add(buildJsonObject {
                    put("role", role)
                    put("content", JsonArray(blocks))
                })
            }
        }
    }

    /** thinking 预算映射（封顶防止与 max_tokens <= 64000 冲突） */
    internal fun thinkingBudget(effort: String): Int = when (effort.trim().lowercase()) {
        "minimal", "min" -> MIN_THINKING_BUDGET
        "low" -> 2048
        "medium" -> 8192
        "high" -> 16384
        "xhigh" -> 24576
        "max" -> 32768
        "ultra" -> 48000
        else -> 8192
    }

    /**
     * 计算合法的 (maxTokens, budgetTokens?) 组合，确保 `1024 <= budget < maxTokens <= 64000`。
     * Wave 10：支持显式 `"off"` 关闭思考与 [thinkingBudgetOverride] 自定义预算（钳位 1024..64000）。
     */
    internal fun resolveTokensAndBudget(
        model: String,
        reasoningEffort: String,
        requestedMaxTokens: Int?,
        thinkingBudgetOverride: Int? = null,
    ): Pair<Int, Int?> {
        val userMax = requestedMaxTokens?.takeIf { it > 0 } ?: ModelRegistry.lookup(model).maxOutput?.takeIf { it > 0 }
        val eff = normalizeReasoningEffortLevel(reasoningEffort)
        if (eff == "off") {
            val maxTok = (userMax ?: 8192).coerceIn(1, MAX_OUTPUT_CAP)
            return maxTok to null
        }
        val explicitBudget = thinkingBudgetOverride?.takeIf { it > 0 }
        if (eff.isBlank() && explicitBudget == null) {
            val maxTok = (userMax ?: 8192).coerceIn(1, MAX_OUTPUT_CAP)
            return maxTok to null
        }
        val clampedOverride = explicitBudget?.coerceIn(MIN_THINKING_BUDGET, MAX_OUTPUT_CAP)
        val rawBudget = (clampedOverride ?: thinkingBudget(eff))
            .coerceIn(MIN_THINKING_BUDGET, MAX_OUTPUT_CAP - MIN_THINKING_BUDGET)
        val effectiveMax = if (userMax != null) {
            if (clampedOverride != null) {
                maxOf(userMax, rawBudget + MIN_THINKING_BUDGET).coerceIn(2048, MAX_OUTPUT_CAP)
            } else {
                userMax.coerceIn(2048, MAX_OUTPUT_CAP)
            }
        } else {
            (rawBudget + 8192).coerceAtMost(MAX_OUTPUT_CAP)
        }
        val effectiveBudget = rawBudget
            .coerceAtMost((effectiveMax - MIN_THINKING_BUDGET).coerceAtLeast(MIN_THINKING_BUDGET))
            .takeIf { it < effectiveMax }
        return effectiveMax to effectiveBudget
    }

    fun chatRequest(
        p: ProviderConfig,
        model: String,
        systemPrompt: String,
        turns: List<ChatTurn>,
        tools: List<JsonObject>,
        stream: Boolean,
        reasoningEffort: String = "",
        temperature: Float? = null,
        topP: Float? = null,
        maxTokens: Int? = null,
        thinkingBudgetOverride: Int? = null,
    ): Request {
        val (effectiveMaxTokens, effectiveBudget) = resolveTokensAndBudget(
            model = model,
            reasoningEffort = reasoningEffort,
            requestedMaxTokens = maxTokens,
            thinkingBudgetOverride = thinkingBudgetOverride,
        )
        val body = buildJsonObject {
            put("model", model)
            put("max_tokens", effectiveMaxTokens)
            put("stream", stream)
            if (systemPrompt.isNotBlank()) put("system", systemPrompt)
            if (effectiveBudget != null) {
                put("thinking", buildJsonObject {
                    put("type", "enabled")
                    put("budget_tokens", effectiveBudget)
                })
            } else {
                // Anthropic 在开启 extended thinking 时不允许设置自定义 temperature / top_p
                if (temperature != null) put("temperature", temperature)
                if (topP != null) put("top_p", topP)
            }
            put("messages", turnsToBlocks(turns))
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    tools.forEach { t ->
                        add(buildJsonObject {
                            put("name", t["name"] ?: JsonNull)
                            put("description", t["description"] ?: JsonNull)
                            put("input_schema", t["parameters"] ?: buildJsonObject { put("type", "object") })
                        })
                    }
                })
            }
        }
        val key = KeyRotator.acquire(p)
        return Request.Builder()
            .url(messagesUrl(p.baseUrl))
            .apply { if (key.isNotBlank()) header("x-api-key", key) }
            .header("anthropic-version", "2023-06-01")
            .header("Content-Type", "application/json")
            .applyCustomHeaders(p.customHeaders)
            .post(jsonBody(body))
            .build()
    }

    fun parseSseLine(line: String): List<StreamEvent> {
        val trimmed = line.trim()
        val data = when {
            trimmed.startsWith("data:") -> trimmed.removePrefix("data:").trim()
            trimmed.startsWith("{") -> trimmed
            else -> return emptyList()
        }
        if (data.isBlank() || data == "null") return emptyList()
        val obj = runCatching { LlmJson.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return emptyList()
        return when ((obj["type"] as? JsonPrimitive)?.contentOrNull) {
            "error" -> {
                val errObj = obj["error"] as? JsonObject
                val errType = (errObj?.get("type") as? JsonPrimitive)?.contentOrNull
                val errMsg = (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
                    ?: obj["error"]?.toString()
                    ?: "unknown error"
                val detail = if (!errType.isNullOrBlank()) "$errType: $errMsg" else errMsg
                listOf(StreamEvent.Error(IOException("Anthropic 错误: $detail")))
            }
            "content_block_delta" -> {
                val delta = obj["delta"] as? JsonObject ?: return emptyList()
                when ((delta["type"] as? JsonPrimitive)?.contentOrNull) {
                    "text_delta" -> (delta["text"] as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { listOf(StreamEvent.Delta(it)) } ?: emptyList()
                    "thinking_delta" -> (delta["thinking"] as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { listOf(StreamEvent.Reasoning(it)) } ?: emptyList()
                    "signature_delta" -> (delta["signature"] as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { listOf(StreamEvent.ThinkingSignature(it)) } ?: emptyList()
                    "input_json_delta" -> listOf(
                        StreamEvent.ToolCallDelta(
                            index = (obj["index"] as? JsonPrimitive)?.intOrNull ?: 0,
                            id = null,
                            name = null,
                            argsFragment = (delta["partial_json"] as? JsonPrimitive)?.contentOrNull ?: "",
                        )
                    )
                    else -> emptyList()
                }
            }
            "content_block_start" -> {
                val cb = obj["content_block"] as? JsonObject ?: return emptyList()
                when ((cb["type"] as? JsonPrimitive)?.contentOrNull) {
                    "tool_use" -> {
                        val inlineInput = (cb["input"] as? JsonObject)
                            ?.takeIf { it.isNotEmpty() }
                            ?.toString()
                            ?: ""
                        listOf(
                            StreamEvent.ToolCallDelta(
                                index = (obj["index"] as? JsonPrimitive)?.intOrNull ?: 0,
                                id = (cb["id"] as? JsonPrimitive)?.contentOrNull,
                                name = (cb["name"] as? JsonPrimitive)?.contentOrNull,
                                argsFragment = inlineInput,
                            )
                        )
                    }
                    "redacted_thinking" -> {
                        val redacted = (cb["data"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        if (redacted.isNotEmpty()) listOf(StreamEvent.ThinkingSignature(redacted, isRedacted = true)) else emptyList()
                    }
                    else -> emptyList()
                }
            }
            "message_start" -> {
                val u = (obj["message"] as? JsonObject)?.get("usage") as? JsonObject
                if (u != null) {
                    val uncachedIn = (u["input_tokens"] as? JsonPrimitive)?.longOrNull ?: 0L
                    val cacheRead = (u["cache_read_input_tokens"] as? JsonPrimitive)?.longOrNull ?: 0L
                    val cacheCreation = (u["cache_creation_input_tokens"] as? JsonPrimitive)?.longOrNull ?: 0L
                    listOf(
                        StreamEvent.Usage(
                            inputTokens = uncachedIn + cacheRead + cacheCreation,
                            outputTokens = 0L,
                            cachedTokens = cacheRead,
                        )
                    )
                } else emptyList()
            }
            "message_delta" -> {
                val u = obj["usage"] as? JsonObject
                if (u != null) listOf(
                    StreamEvent.Usage(
                        inputTokens = 0L,
                        outputTokens = (u["output_tokens"] as? JsonPrimitive)?.longOrNull ?: 0L,
                        cachedTokens = 0L,
                    )
                ) else emptyList()
            }
            "message_stop" -> listOf(StreamEvent.Done("stop"))
            else -> emptyList()
        }
    }

    suspend fun listModels(p: ProviderConfig, globalProxyUrl: String = ""): List<String> {
        val key = KeyRotator.acquire(p)
        val req = Request.Builder()
            .url(modelsUrl(p.baseUrl))
            .apply { if (key.isNotBlank()) header("x-api-key", key) }
            .header("anthropic-version", "2023-06-01")
            .applyCustomHeaders(p.customHeaders)
            .get().build()
        testClientFor(p, globalProxyUrl).newCall(req).await().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${readBodyPrefix(resp.body, 200)}")
            val body = resp.body?.string() ?: ""
            val obj = LlmJson.parseToJsonElement(body) as? JsonObject ?: return emptyList()
            return (obj["data"] as? JsonArray)?.mapNotNull { m ->
                (m as? JsonObject)?.get("id")?.let { (it as? JsonPrimitive)?.contentOrNull }
            }?.sorted() ?: emptyList()
        }
    }

    /** 连接测试：使用 Anthropic 真实 /v1/models 端点 + x-api-key + anthropic-version */
    suspend fun testConnection(p: ProviderConfig, globalProxyUrl: String = ""): Result<String> = try {
        val key = KeyRotator.acquire(p)
        val req = Request.Builder()
            .url(modelsUrl(p.baseUrl))
            .apply { if (key.isNotBlank()) header("x-api-key", key) }
            .header("anthropic-version", "2023-06-01")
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

    suspend fun testModel(p: ProviderConfig, model: String, globalProxyUrl: String = ""): ModelTestResult {
        val client = testClientFor(p, globalProxyUrl)
        var result = ModelTestResult()
        try {
            val t0 = System.currentTimeMillis()
            val req = chatRequest(p, model, "", listOf(ChatTurn("user", "ping")), emptyList(), stream = false)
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
            val req = chatRequest(p, model, "", listOf(ChatTurn("user", "say hi")), emptyList(), stream = true)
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
            val testTool = buildJsonObject {
                put("name", "echo_test")
                put("description", "回显文本的测试工具")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject { put("text", buildJsonObject { put("type", "string") }) })
                    put("required", buildJsonArray { add(JsonPrimitive("text")) })
                })
            }
            val req = chatRequest(p, model, "", listOf(ChatTurn("user", "调用 echo_test 工具回显 hello")), listOf(testTool), stream = false)
            client.newCall(req).await().use { resp ->
                val body = resp.body?.string() ?: ""
                if (resp.isSuccessful) {
                    val obj = LlmJson.parseToJsonElement(body) as? JsonObject
                    val hasToolUse = (obj?.get("content") as? JsonArray)?.any {
                        ((it as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull == "tool_use"
                    } == true
                    if (hasToolUse) result = result.copy(toolsOk = true)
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
