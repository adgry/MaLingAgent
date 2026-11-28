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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.IOException
import java.util.UUID

/** Ollama 服务（/api/chat）：支持 tools / tool_calls / thinking / usage / Bearer 鉴权 / 代理与自定义头 */
object OllamaProvider {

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
    ): Request {
        val messages = buildJsonArray {
            turns.forEach { t ->
                add(buildJsonObject {
                    put("role", t.role)
                    put("content", t.content)
                    if (t.images.isNotEmpty()) {
                        put("images", buildJsonArray { t.images.forEach { add(JsonPrimitive(it.base64)) } })
                    }
                    if (t.role == "assistant" && t.toolCalls.isNotEmpty()) {
                        put("tool_calls", buildJsonArray {
                            t.toolCalls.forEach { tc ->
                                val argObj = runCatching { LlmJson.parseToJsonElement(tc.argsJson) as? JsonObject }.getOrNull()
                                    ?: buildJsonObject {}
                                add(buildJsonObject {
                                    put("function", buildJsonObject {
                                        put("name", tc.name)
                                        put("arguments", argObj)
                                    })
                                })
                            }
                        })
                    }
                    if (t.role == "tool" && !t.name.isNullOrBlank()) {
                        put("tool_name", t.name)
                    }
                })
            }
        }
        val body = buildJsonObject {
            put("model", model)
            put("messages", messages)
            put("stream", stream)
            // Wave 11 (#161 P0 #4)：按归一化推理强度精准控制 Ollama think 字段，显式 "off" 发送 false 而非 true
            when (normalizeReasoningEffortLevel(reasoningEffort)) {
                "off" -> put("think", false)
                "" -> Unit
                else -> put("think", true)
            }
            if (temperature != null || topP != null || (maxTokens != null && maxTokens > 0)) {
                put("options", buildJsonObject {
                    if (temperature != null) put("temperature", temperature)
                    if (topP != null) put("top_p", topP)
                    if (maxTokens != null && maxTokens > 0) put("num_predict", maxTokens)
                })
            }
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    tools.forEach { t ->
                        add(buildJsonObject {
                            put("type", "function")
                            put("function", t)
                        })
                    }
                })
            }
        }
        val key = KeyRotator.acquire(p)
        return Request.Builder()
            .url("${p.endpoint()}/api/chat")
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
            .header("Content-Type", "application/json")
            .applyCustomHeaders(p.customHeaders)
            .post(jsonBody(body))
            .build()
    }

    fun parseLine(line: String): List<StreamEvent> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return emptyList()
        val obj = runCatching { LlmJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return emptyList()
        obj["error"]?.let { errEl ->
            if (errEl !is JsonNull) {
                val msg = (errEl as? JsonPrimitive)?.contentOrNull ?: errEl.toString()
                return listOf(StreamEvent.Error(IOException("Ollama 错误: $msg")))
            }
        }
        val events = mutableListOf<StreamEvent>()
        val msg = obj["message"] as? JsonObject
        (msg?.get("thinking") as? JsonPrimitive)?.contentOrNull?.let {
            if (it.isNotEmpty()) events.add(StreamEvent.Reasoning(it))
        }
        (msg?.get("content") as? JsonPrimitive)?.contentOrNull?.let {
            if (it.isNotEmpty()) events.add(StreamEvent.Delta(it))
        }
        (msg?.get("tool_calls") as? JsonArray)?.forEachIndexed { idx, tcEl ->
            val tc = tcEl as? JsonObject ?: return@forEachIndexed
            val fn = tc["function"] as? JsonObject ?: return@forEachIndexed
            val name = (fn["name"] as? JsonPrimitive)?.contentOrNull ?: return@forEachIndexed
            val argsEl = fn["arguments"]
            val argsStr = when (argsEl) {
                is JsonObject -> argsEl.toString()
                is JsonPrimitive -> argsEl.contentOrNull ?: "{}"
                else -> "{}"
            }
            val nonce = UUID.randomUUID().toString().replace("-", "").take(8)
            val id = (tc["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: "ollama_${nonce}_${idx}_$name"
            events.add(StreamEvent.ToolCallDelta(index = -1, id = id, name = name, argsFragment = argsStr))
        }
        val inTok = (obj["prompt_eval_count"] as? JsonPrimitive)?.longOrNull ?: 0L
        val outTok = (obj["eval_count"] as? JsonPrimitive)?.longOrNull ?: 0L
        if (inTok > 0L || outTok > 0L) {
            events.add(StreamEvent.Usage(inTok, outTok, 0L))
        }
        if ((obj["done"] as? JsonPrimitive)?.booleanOrNull == true) {
            events.add(StreamEvent.Done("stop"))
        }
        return events
    }

    suspend fun listModels(p: ProviderConfig, globalProxyUrl: String = ""): List<String> {
        val key = KeyRotator.acquire(p)
        val req = Request.Builder()
            .url("${p.endpoint()}/api/tags")
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
            .applyCustomHeaders(p.customHeaders)
            .get().build()
        testClientFor(p, globalProxyUrl).newCall(req).await().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${readBodyPrefix(resp.body, 200)}")
            val obj = LlmJson.parseToJsonElement(resp.body?.string() ?: "") as? JsonObject ?: return emptyList()
            return (obj["models"] as? JsonArray)?.mapNotNull { m ->
                (m as? JsonObject)?.get("name")?.let { (it as? JsonPrimitive)?.contentOrNull }
            }?.sorted() ?: emptyList()
        }
    }

    /** 连接测试：使用 Ollama 真实 /api/tags 端点 */
    suspend fun testConnection(p: ProviderConfig, globalProxyUrl: String = ""): Result<String> = try {
        val key = KeyRotator.acquire(p)
        val req = Request.Builder()
            .url("${p.endpoint()}/api/tags")
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
            .applyCustomHeaders(p.customHeaders)
            .get().build()
        testClientFor(p, globalProxyUrl).newCall(req).await().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${readBodyPrefix(resp.body, 160)}")
            val body = resp.body?.string() ?: ""
            val count = runCatching {
                ((LlmJson.parseToJsonElement(body) as? JsonObject)?.get("models") as? JsonArray)?.size
            }.getOrNull()
            Result.success(if (count != null) "HTTP ${resp.code}（$count 个本地模型）" else "HTTP ${resp.code}")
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
            val req = chatRequest(p, model, listOf(ChatTurn("user", "ping")), emptyList(), stream = false)
            client.newCall(req).await().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: ${readBodyPrefix(resp.body, 200)}")
                readBodyPrefix(resp.body, 1024)
            }
            result = result.copy(latencyMs = System.currentTimeMillis() - t0, streamOk = true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return result.copy(error = "连接失败: ${e.describe()}")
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
            val req = chatRequest(p, model, listOf(ChatTurn("user", "调用 echo_test 工具回显 hello")), listOf(testTool), stream = false)
            client.newCall(req).await().use { resp ->
                val body = resp.body?.string() ?: ""
                if (resp.isSuccessful) {
                    val obj = LlmJson.parseToJsonElement(body) as? JsonObject
                    val msg = obj?.get("message") as? JsonObject
                    if ((msg?.get("tool_calls") as? JsonArray)?.isNotEmpty() == true) {
                        result = result.copy(toolsOk = true)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 部分本地模型不支持 tools，不覆盖已成功的连接延迟
        }
        return result
    }
}
