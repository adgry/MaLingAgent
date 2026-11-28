package cn.adgry.maling.provider

import cn.adgry.maling.data.KeyEntry
import cn.adgry.maling.data.KeyRotator
import cn.adgry.maling.data.ProviderConfig
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class McpRegistryAndKeyRotatorTest {

    @After
    fun tearDown() {
        ModelRegistry.setOverrides(emptyMap())
        KeyRotator.clock = { System.currentTimeMillis() }
        KeyRotator.clear()
    }

    // ============ McpClient ============

    @Test
    fun mcpResolveEndpointUrlHandlesRelativeRootRelativeAndAbsolute() {
        assertEquals(
            "https://mcp.example.com:8443/messages?sessionId=abc",
            McpClient.resolveEndpointUrl("https://mcp.example.com:8443/api/sse", "/messages?sessionId=abc"),
        )
        assertEquals(
            "https://mcp.example.com/api/messages?sessionId=abc",
            McpClient.resolveEndpointUrl("https://mcp.example.com/api/sse", "messages?sessionId=abc"),
        )
        assertEquals(
            "https://mcp.example.com/post",
            McpClient.resolveEndpointUrl("https://mcp.example.com/sse", "https://mcp.example.com/post"),
        )
        // Wave 14 (#205 P0 #2)：同源策略必须拒绝跨域绝对端点，防止 SSRF 与鉴权头外泄
        try {
            McpClient.resolveEndpointUrl("https://mcp.example.com/sse", "https://other.example.com/post")
            fail("Cross-origin SSE endpoint must throw SecurityException")
        } catch (_: SecurityException) {
            // expected
        }
    }

    @Test
    fun mcpFormatToolResultHonorsIsErrorEvenWithTextContent() {
        val errResp = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 3)
            put("result", buildJsonObject {
                put("isError", true)
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", "Permission denied on /etc/shadow")
                    })
                })
            })
        }
        val formattedErr = McpClient.formatToolResult(errResp)
        assertTrue("isError=true must prefix ERROR:, got: $formattedErr", formattedErr.startsWith("ERROR:"))
        assertTrue(formattedErr.contains("Permission denied"))

        val okResp = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 4)
            put("result", buildJsonObject {
                put("isError", false)
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", "all good")
                    })
                })
            })
        }
        assertEquals("all good", McpClient.formatToolResult(okResp))
    }

    @Test
    fun mcpIsMatchingJsonRpcResponseSkipsServerNotificationsWhenExpectedIdPresent() {
        val notification = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", "notifications/progress")
            put("params", buildJsonObject { put("progress", 50) })
        }
        val nullIdObj = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", JsonNull)
            put("result", buildJsonObject {})
        }
        val otherIdObj = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 6)
            put("result", buildJsonObject {})
        }
        val matchingNumId = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 7)
            put("result", buildJsonObject {})
        }
        val matchingStrId = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", "7")
            put("result", buildJsonObject {})
        }

        assertFalse("Server notification without id must be skipped", McpClient.isMatchingJsonRpcResponse("7", notification))
        assertFalse("Null id must be skipped when expectedId is present", McpClient.isMatchingJsonRpcResponse("7", nullIdObj))
        assertFalse("Mismatched id must be skipped", McpClient.isMatchingJsonRpcResponse("7", otherIdObj))
        assertTrue(McpClient.isMatchingJsonRpcResponse("7", matchingNumId))
        assertTrue(McpClient.isMatchingJsonRpcResponse("7", matchingStrId))
        assertTrue(McpClient.isMatchingJsonRpcResponse(null, notification))
    }

    // ============ ModelRegistry ============

    @Test
    fun modelRegistryOverridesAreCaseInsensitiveAndLookupDefaultIsPure() {
        ModelRegistry.setOverrides(
            mapOf(
                "Qwen/Qwen2.5-72B-Instruct" to ModelRegistry.ModelCapsOverride(
                    tools = false,
                    vision = true,
                    contextLength = 256_000,
                    maxOutput = 16_384,
                )
            )
        )
        val overridden = ModelRegistry.lookup("qwen/qwen2.5-72b-instruct")
        assertEquals(false, overridden.tools)
        assertTrue(overridden.vision)
        assertEquals(256_000, overridden.contextLength)
        assertEquals(16_384, overridden.maxOutput)

        // lookupDefault 不受全局覆盖影响，也不修改全局覆盖
        val builtIn = ModelRegistry.lookupDefault("Qwen/Qwen2.5-72B-Instruct")
        assertEquals(true, builtIn.tools)
        assertEquals(false, ModelRegistry.lookup("QWEN/QWEN2.5-72B-INSTRUCT").tools)
    }

    @Test
    fun modelRegistryClassifiesNonChatModelsAsOtherAndLlama2Correctly() {
        val nonChat = listOf(
            "text-embedding-3-large",
            "Qwen/Qwen3-Embedding-8B",
            "openai/whisper-large-v3",
            "gpt-4o-mini-tts",
            "BAAI/bge-reranker-v2-m3",
            "omni-moderation-latest",
        )
        nonChat.forEach { id ->
            assertEquals("$id should be ModelKind.OTHER", ModelKind.OTHER, ModelRegistry.kindOf(id))
            assertFalse("$id must not be chat model", ModelRegistry.isChatModel(id))
        }
        assertEquals(ModelKind.IMAGE, ModelRegistry.kindOf("gpt-image-1"))
        assertEquals(ModelKind.VIDEO, ModelRegistry.kindOf("veo-2"))
        assertTrue(ModelRegistry.isChatModel("claude-4-sonnet"))
        assertFalse("llama-2 must not be shadowed by llama rule", ModelRegistry.supportsTools("meta-llama/Llama-2-70b-chat"))
        assertTrue(ModelRegistry.supportsTools("meta-llama/Llama-3.1-70b-Instruct"))
    }

    // ============ KeyRotator ============

    @Test
    fun keyRotatorIncludesPrimaryKeyRotatesOnLimitAndResetsStaleSnapshotWindow() {
        var now = 1_000_000L
        KeyRotator.clock = { now }
        val p = ProviderConfig(
            id = "prov-rot",
            apiKey = "sk-primary",
            apiKeys = listOf(
                KeyEntry("sk-pool-1", rpm = 2),
                KeyEntry("sk-pool-2", rpm = 2),
            ),
        )
        val poolKeys = KeyRotator.effectivePool(p).map { it.key }
        assertEquals(listOf("sk-primary", "sk-pool-1", "sk-pool-2"), poolKeys)

        val k1 = KeyRotator.acquire(p)
        KeyRotator.reportLimit(p, k1, coolMs = 60_000L)
        val k2 = KeyRotator.acquire(p)
        assertNotEquals("Rate-limited key must be skipped on next acquire", k1, k2)

        // 模拟 61 秒后窗口过期：snapshot 不应再显示过期 RPM 计数
        now += 61_000L
        val snap = KeyRotator.snapshot(p).toMap()
        val pool1Status = snap.entries.first { it.key.key == "sk-pool-1" }.value
        assertTrue("Expired window should report 0/2, got: $pool1Status", pool1Status.contains("0/2") || pool1Status == "空闲")
    }

    @Test
    fun keyRotatorIsThreadSafeUnderConcurrentAcquire() {
        val p = ProviderConfig(
            id = "prov-conc",
            apiKey = "",
            apiKeys = listOf(
                KeyEntry("k1", rpm = 50),
                KeyEntry("k2", rpm = 50),
                KeyEntry("k3", rpm = 50),
            ),
        )
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = (1..120).map { Callable { KeyRotator.acquire(p) } }
            val results = pool.invokeAll(tasks).map { it.get() }
            assertEquals(120, results.size)
            val counts = results.groupingBy { it }.eachCount()
            // 负载均衡：每个 key 应均匀分配到 40 次
            assertEquals(40, counts["k1"])
            assertEquals(40, counts["k2"])
            assertEquals(40, counts["k3"])
        } finally {
            pool.shutdownNow()
        }
    }
}
