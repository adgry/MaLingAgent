package cn.adgry.maling.provider

import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.util.ModelPricing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmProvidersTest {

    private fun readBodyJson(req: okhttp3.Request): JsonObject {
        val buf = Buffer()
        req.body!!.writeTo(buf)
        return LlmJson.parseToJsonElement(buf.readUtf8()).jsonObject
    }

    // ============ OpenAiCompatProvider ============

    @Test
    fun openAiParsesUsageEvenWhenChoicesEmptyAndSurfacesInlineErrors() {
        val usageEvents = OpenAiCompatProvider.parseSseLine(
            """data: {"id":"1","choices":[],"usage":{"prompt_tokens":120,"completion_tokens":45,"prompt_tokens_details":{"cached_tokens":30}}}""",
        )
        assertEquals(1, usageEvents.size)
        val u = usageEvents.first() as StreamEvent.Usage
        assertEquals(120L, u.inputTokens)
        assertEquals(45L, u.outputTokens)
        assertEquals(30L, u.cachedTokens)

        val errEvents = OpenAiCompatProvider.parseSseLine(
            """data: {"error":{"message":"rate limit exceeded","code":"429"}}""",
        )
        assertEquals(1, errEvents.size)
        val err = errEvents.first() as StreamEvent.Error
        assertTrue(err.throwable.message!!.contains("rate limit exceeded"))

        val rawErrEvents = OpenAiCompatProvider.parseSseLine(
            """{"error":{"message":"gateway down"}}""",
        )
        assertEquals(1, rawErrEvents.size)
        assertTrue((rawErrEvents.first() as StreamEvent.Error).throwable.message!!.contains("gateway down"))
    }

    @Test
    fun openAiSkipsEmptyReasoningAndSupportsReasoningAlias() {
        val emptyReasoning = OpenAiCompatProvider.parseSseLine(
            """data: {"choices":[{"delta":{"reasoning_content":"","content":"hi"}}]}""",
        )
        assertEquals(1, emptyReasoning.size)
        assertEquals(StreamEvent.Delta("hi"), emptyReasoning.first())

        val aliasReasoning = OpenAiCompatProvider.parseSseLine(
            """data: {"choices":[{"delta":{"reasoning":"thinking..."}}]}""",
        )
        assertEquals(listOf(StreamEvent.Reasoning("thinking...")), aliasReasoning)
    }

    @Test
    fun openAiRequestIncludesSamplingParamsCustomHeadersAndNormalizedEffort() {
        val p = ProviderConfig(
            id = "oai",
            type = ProviderType.OPENAI_COMPAT,
            baseUrl = "https://api.example.com/v1/",
            apiKey = "sk-test",
            customHeaders = mapOf("X-Custom-Trace" to "abc-123"),
        )
        val req = OpenAiCompatProvider.chatRequest(
            p = p,
            model = "gpt-5",
            turns = listOf(ChatTurn("user", "hello")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "ultra",
            temperature = 0.7f,
            topP = 0.9f,
            maxTokens = 2048,
        )
        assertEquals("https://api.example.com/v1/chat/completions", req.url.toString())
        assertEquals("Bearer sk-test", req.header("Authorization"))
        assertEquals("abc-123", req.header("X-Custom-Trace"))
        val body = readBodyJson(req)
        assertEquals("high", (body["reasoning_effort"] as JsonPrimitive).contentOrNull)
        assertEquals(0.7f, (body["temperature"] as JsonPrimitive).floatOrNull!!, 0.001f)
        assertEquals(0.9f, (body["top_p"] as JsonPrimitive).floatOrNull!!, 0.001f)
        assertEquals(2048, (body["max_tokens"] as JsonPrimitive).intOrNull)
    }

    @Test
    fun openAiEchoesReasoningContentOnAssistantToolCallTurns() {
        val p = ProviderConfig(
            id = "ds",
            type = ProviderType.OPENAI_COMPAT,
            baseUrl = "https://api.deepseek.com/v1",
            apiKey = "sk-ds",
        )
        val req = OpenAiCompatProvider.chatRequest(
            p = p,
            model = "deepseek-reasoner",
            turns = listOf(
                ChatTurn("user", "read a.txt"),
                ChatTurn(
                    role = "assistant",
                    content = "",
                    toolCalls = listOf(ToolCall("c1", "fs_read", """{"path":"a.txt"}""")),
                    thinking = "Need to inspect a.txt first",
                ),
                ChatTurn("tool", "hello", toolCallId = "c1", name = "fs_read"),
                ChatTurn(
                    role = "assistant",
                    content = "",
                    toolCalls = listOf(ToolCall("c2", "fs_list", """{}""")),
                    thinking = null,
                ),
            ),
            tools = emptyList(),
            stream = true,
        )
        val messages = readBodyJson(req)["messages"]!!.jsonArray
        val asstWithThink = messages[1].jsonObject
        assertEquals("Need to inspect a.txt first", (asstWithThink["reasoning_content"] as JsonPrimitive).contentOrNull)
        val asstWithoutThink = messages[3].jsonObject
        assertNull(asstWithoutThink["reasoning_content"])
    }

    // ============ AnthropicProvider ============

    @Test
    fun anthropicDeduplicatesV1UrlAndHandlesAssistantFirstAndLargeToolResult() {
        assertEquals("https://api.anthropic.com/v1/messages", AnthropicProvider.messagesUrl("https://api.anthropic.com"))
        assertEquals("https://api.anthropic.com/v1/messages", AnthropicProvider.messagesUrl("https://api.anthropic.com/v1"))
        assertEquals("https://api.anthropic.com/v1/messages", AnthropicProvider.messagesUrl("https://api.anthropic.com/v1/"))
        assertEquals("https://api.anthropic.com/v1/models?limit=200", AnthropicProvider.modelsUrl("https://api.anthropic.com/v1"))

        val largeOutput = "X".repeat(20_000)
        val blocks = AnthropicProvider.turnsToBlocks(
            listOf(
                ChatTurn("assistant", "Hello traveler!"),
                ChatTurn("user", "read file"),
                ChatTurn("assistant", "", listOf(ToolCall("t1", "fs_read", """{"path":"a.txt"}"""))),
                ChatTurn("tool", largeOutput, toolCallId = "t1", name = "fs_read"),
            )
        )
        // 首条自动补齐 user，避免角色卡 firstMes 导致 HTTP 400
        assertEquals("user", (blocks[0].jsonObject["role"] as JsonPrimitive).contentOrNull)
        assertEquals("assistant", (blocks[1].jsonObject["role"] as JsonPrimitive).contentOrNull)
        // 工具输出 20KB 完整保留（远高于旧 4KB 截断上限）
        val lastContent = blocks.last().jsonObject["content"]!!.jsonArray
        val toolRes = lastContent.first().jsonObject
        assertEquals("tool_result", (toolRes["type"] as JsonPrimitive).contentOrNull)
        assertEquals(20_000, (toolRes["content"] as JsonPrimitive).contentOrNull!!.length)
    }

    @Test
    fun anthropicClampsThinkingBudgetAndMaxTokensAndParsesSseError() {
        val p = ProviderConfig(
            id = "ant",
            type = ProviderType.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/v1",
            apiKey = "sk-ant-test",
            customHeaders = mapOf("X-Team" to "maling"),
        )
        val reqThinking = AnthropicProvider.chatRequest(
            p = p,
            model = "claude-4-sonnet",
            systemPrompt = "sys",
            turns = listOf(ChatTurn("user", "hi")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "ultra",
            temperature = 0.5f,
            maxTokens = 100_000,
        )
        assertEquals("https://api.anthropic.com/v1/messages", reqThinking.url.toString())
        assertEquals("maling", reqThinking.header("X-Team"))
        val bodyThink = readBodyJson(reqThinking)
        val maxTok = (bodyThink["max_tokens"] as JsonPrimitive).intOrNull!!
        val budget = (bodyThink["thinking"]!!.jsonObject["budget_tokens"] as JsonPrimitive).intOrNull!!
        assertTrue("max_tokens must be <= 64000, got $maxTok", maxTok <= 64_000)
        assertTrue("budget_tokens ($budget) must be < max_tokens ($maxTok)", budget < maxTok)
        assertNull("temperature must not be sent when thinking is enabled", bodyThink["temperature"])

        // 不开启思考时透传 temperature / top_p
        val reqNormal = AnthropicProvider.chatRequest(
            p = p,
            model = "claude-4-sonnet",
            systemPrompt = "sys",
            turns = listOf(ChatTurn("user", "hi")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "",
            temperature = 0.6f,
            topP = 0.85f,
            maxTokens = 4096,
        )
        val bodyNormal = readBodyJson(reqNormal)
        assertEquals(4096, (bodyNormal["max_tokens"] as JsonPrimitive).intOrNull)
        assertEquals(0.6f, (bodyNormal["temperature"] as JsonPrimitive).floatOrNull!!, 0.001f)
        assertEquals(0.85f, (bodyNormal["top_p"] as JsonPrimitive).floatOrNull!!, 0.001f)

        val errEvents = AnthropicProvider.parseSseLine(
            """data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""",
        )
        assertEquals(1, errEvents.size)
        assertTrue((errEvents.first() as StreamEvent.Error).throwable.message!!.contains("overloaded_error"))
    }

    @Test
    fun anthropicMessageStartSumsUncachedCacheReadAndCacheCreationTokens() {
        val events = AnthropicProvider.parseSseLine(
            """data: {"type":"message_start","message":{"id":"msg_1","usage":{"input_tokens":100,"cache_read_input_tokens":8000,"cache_creation_input_tokens":500,"output_tokens":1}}}""",
        )
        assertEquals(1, events.size)
        val u = events.first() as StreamEvent.Usage
        assertEquals(8600L, u.inputTokens)
        assertEquals(0L, u.outputTokens)
        assertEquals(8000L, u.cachedTokens)

        // 与 ModelPricing 契约对齐：inputTokens 包含 cachedTokens，不发生百倍低估
        val expectedUsd = (600 / 1_000_000.0) * 3.0 + (8000 / 1_000_000.0) * 0.30 + (200 / 1_000_000.0) * 15.0
        val actualUsd = ModelPricing.estimateCostUsd("claude-4-sonnet", u.inputTokens, u.cachedTokens, 200L)
        assertEquals(expectedUsd, actualUsd, 1e-9)
    }

    // ============ OllamaProvider ============

    @Test
    fun ollamaSupportsToolsToolCallsThinkingUsageAuthAndSamplingOptions() {
        val p = ProviderConfig(
            id = "oll",
            type = ProviderType.OLLAMA,
            baseUrl = "http://127.0.0.1:11434",
            apiKey = "ollama-secret",
            customHeaders = mapOf("X-Ollama-Client" to "maling"),
        )
        val toolSchema = buildJsonObject {
            put("name", "fs_read")
            put("description", "read file")
            put("parameters", buildJsonObject { put("type", "object") })
        }
        val req = OllamaProvider.chatRequest(
            p = p,
            model = "qwen3:8b",
            turns = listOf(
                ChatTurn("user", "read a.txt"),
                ChatTurn("assistant", "", listOf(ToolCall("c1", "fs_read", """{"path":"a.txt"}"""))),
                ChatTurn("tool", "hello", toolCallId = "c1", name = "fs_read"),
            ),
            tools = listOf(toolSchema),
            stream = true,
            reasoningEffort = "high",
            temperature = 0.4f,
            topP = 0.95f,
            maxTokens = 1024,
        )
        assertEquals("Bearer ollama-secret", req.header("Authorization"))
        assertEquals("maling", req.header("X-Ollama-Client"))
        val body = readBodyJson(req)
        assertNotNull(body["tools"] as? JsonArray)
        assertEquals(1, body["tools"]!!.jsonArray.size)
        assertEquals(0.4f, (body["options"]!!.jsonObject["temperature"] as JsonPrimitive).floatOrNull!!, 0.001f)
        assertEquals(1024, (body["options"]!!.jsonObject["num_predict"] as JsonPrimitive).intOrNull)

        // 空 apiKey 时不带 Authorization
        val noAuthReq = OllamaProvider.chatRequest(
            p = p.copy(apiKey = ""),
            model = "qwen3:8b",
            turns = listOf(ChatTurn("user", "hi")),
            tools = emptyList(),
            stream = false,
        )
        assertNull(noAuthReq.header("Authorization"))

        // 流式解析：thinking + content + tool_calls + usage + done
        val evs = OllamaProvider.parseLine(
            """{"message":{"role":"assistant","thinking":"let me check","content":"ok","tool_calls":[{"function":{"name":"fs_read","arguments":{"path":"a.txt"}}}]},"prompt_eval_count":50,"eval_count":20,"done":true}""",
        )
        assertTrue(evs.any { it == StreamEvent.Reasoning("let me check") })
        assertTrue(evs.any { it == StreamEvent.Delta("ok") })
        assertTrue(evs.any { it is StreamEvent.ToolCallDelta && it.name == "fs_read" && it.argsFragment.contains("a.txt") })
        assertTrue(evs.any { it == StreamEvent.Usage(50L, 20L, 0L) })
        assertTrue(evs.any { it == StreamEvent.Done("stop") })

        val emptyThink = OllamaProvider.parseLine("""{"message":{"role":"assistant","thinking":"","content":"x"}}""")
        assertFalse(emptyThink.any { it is StreamEvent.Reasoning })
    }
}
