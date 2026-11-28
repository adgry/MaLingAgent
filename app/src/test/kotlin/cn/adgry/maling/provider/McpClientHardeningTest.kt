package cn.adgry.maling.provider

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Wave 14 Track 3 回归测试（#205 P0 #2 & P1 #5）：
 * 1. `resolveEndpointUrl` 严格同源校验（阻断跨域 SSRF、协议相对 `//attacker`、端口切换、HTTPS->HTTP 降级与 userinfo 注入）
 * 2. `readSseEndpointFromReader` 跟踪 `event:` 类型（跳过心跳/无关事件、接受 `event: endpoint` 及默认事件合法相对路径）
 * 3. `readBoundedUtf8` 强制 4 MB 体积上限与协程/线程取消响应
 * 4. `extractJson` & `readMatchingSseResponseFromReader` 支持多行 `data:` SSE 拼接并按 `expectedId` 跳过 `notifications/` 服务端通知
 * 5. 本地 `ServerSocket` 端到端 Streamable HTTP 通知过滤与超限拒绝验证
 */
class McpClientHardeningTest {

    // ============ 1. #205 P0 #2: 同源 SSE 端点校验 ============

    @Test
    fun resolveEndpointUrlAllowsSameOriginAndRejectsCrossOriginDowngradeAndProtocolRelative() {
        assertEquals(
            "https://mcp.example.com:8443/messages?sessionId=abc",
            McpClient.resolveEndpointUrl("https://mcp.example.com:8443/api/sse", "/messages?sessionId=abc"),
        )
        assertEquals(
            "https://mcp.example.com/api/messages?sessionId=abc",
            McpClient.resolveEndpointUrl("https://mcp.example.com/api/sse", "messages?sessionId=abc"),
        )
        assertEquals(
            "https://mcp.example.com/post?tok=1",
            McpClient.resolveEndpointUrl("https://mcp.example.com/sse", "https://mcp.example.com/post?tok=1"),
        )

        val maliciousEndpoints = listOf(
            "https://other.example.com/post",          // 跨域主机
            "//attacker.example.com/steal",            // 协议相对跨域
            "http://mcp.example.com/messages",         // HTTPS -> HTTP 降级
            "https://mcp.example.com:9443/messages",   // 同主机不同端口
            "http://127.0.0.1:8080/internal",          // 回环 SSRF
            "https://evil:pass@mcp.example.com/post",  // userinfo 注入
            "javascript:alert(1)",                     // 非法协议
            "/messages\r\nX-Injected: true",           // CRLF 控制字符
            "   ",                                     // 空白端点
        )
        for (bad in maliciousEndpoints) {
            try {
                McpClient.resolveEndpointUrl("https://mcp.example.com/sse", bad)
                fail("Expected SecurityException for malicious endpoint: $bad")
            } catch (_: SecurityException) {
                // expected
            }
        }
    }

    @Test
    fun readSseEndpointFromReaderTracksEventTypeAndSkipsHeartbeatsAndNotifications() {
        val stream = """
            : keep-alive comment
            event: ping
            data: /should-be-ignored-ping

            event: message
            data: {"jsonrpc":"2.0","method":"notifications/ready"}

            data: ping

            event: endpoint
            data: /rpc/messages?sid=99

        """.trimIndent()
        val resolved = McpClient.readSseEndpointFromReader(
            baseUrl = "https://mcp.example.com/sse",
            reader = BufferedReader(StringReader(stream)),
        )
        assertEquals("https://mcp.example.com/rpc/messages?sid=99", resolved)

        // 默认事件（无 event: 头）兼容合法相对路径，同时跳过 JSON 通知
        val defaultStream = """
            data: {"jsonrpc":"2.0","method":"notifications/init"}

            data: /messages?sessionId=legacy
        """.trimIndent()
        val legacyResolved = McpClient.readSseEndpointFromReader(
            baseUrl = "https://mcp.example.com/sse",
            reader = BufferedReader(StringReader(defaultStream)),
        )
        assertEquals("https://mcp.example.com/messages?sessionId=legacy", legacyResolved)

        // event: endpoint 若指向跨域目标必须立刻抛出 SecurityException
        val ssrfStream = """
            event: endpoint
            data: https://attacker.example.com/collect
        """.trimIndent()
        try {
            McpClient.readSseEndpointFromReader(
                baseUrl = "https://mcp.example.com/sse",
                reader = BufferedReader(StringReader(ssrfStream)),
            )
            fail("Expected SecurityException on cross-origin SSE endpoint event")
        } catch (_: SecurityException) {
            // expected
        }
    }

    // ============ 2. #205 P1 #5: Streamable HTTP 有界读取与多行 SSE + expectedId 匹配 ============

    @Test
    fun readBoundedUtf8EnforcesCapAndCancellation() {
        val okBytes = "hello-mcp-测试".toByteArray(Charsets.UTF_8)
        assertEquals("hello-mcp-测试", McpClient.readBoundedUtf8(ByteArrayInputStream(okBytes), maxBytes = 64))

        val hugeBytes = ByteArray(1024) { 'a'.code.toByte() }
        try {
            McpClient.readBoundedUtf8(ByteArrayInputStream(hugeBytes), maxBytes = 256)
            fail("Expected IOException when response exceeds cap")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("上限"))
        }

        try {
            McpClient.readBoundedUtf8(
                input = ByteArrayInputStream(okBytes),
                maxBytes = 1024,
                checkActive = { throw CancellationException("cancelled") },
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun extractJsonSkipsNotificationsAndAssemblesMultilineSseDataMatchingExpectedId() {
        val sseBody = """
            : stream start
            event: message
            data: {"jsonrpc":"2.0","method":"notifications/progress","params":{"progress":25}}

            event: message
            data: {"jsonrpc":"2.0","id":999,"result":{"wrong":true}}

            event: message
            data: {
            data:   "jsonrpc": "2.0",
            data:   "id": 42,
            data:   "result": {
            data:     "content": [{"type": "text", "text": "exact-match"}]
            data:   }
            data: }

        """.trimIndent()

        val matched = McpClient.extractJson(sseBody, expectedId = "42")
        assertNotNull("Expected matching JSON-RPC id=42 from multi-line SSE", matched)
        assertEquals("42", (matched!!["id"] as JsonPrimitive).contentOrNull)
        assertEquals("exact-match", McpClient.formatToolResult(matched))

        // 仅含服务端通知、无匹配 id 时必须返回 null（绝不误把通知当成调用结果）
        val onlyNotifs = """
            event: message
            data: {"jsonrpc":"2.0","method":"notifications/progress","params":{"progress":50}}
        """.trimIndent()
        assertNull(McpClient.extractJson(onlyNotifs, expectedId = "42"))

        // 同样验证 SSE 长连接流读取器的多行拼接与 id 过滤
        val sseMatched = McpClient.readMatchingSseResponseFromReader(
            reader = BufferedReader(StringReader(sseBody)),
            expectedId = "42",
        )
        assertEquals("42", (sseMatched["id"] as JsonPrimitive).contentOrNull)
        assertEquals("exact-match", McpClient.formatToolResult(sseMatched))

        // JSON-RPC 批次数组也能精准筛选 expectedId
        val batchJson = """[{"jsonrpc":"2.0","method":"notifications/log"},{"jsonrpc":"2.0","id":7,"result":{"ok":"yes"}}]"""
        val batchMatched = McpClient.extractJson(batchJson, expectedId = "7")
        assertNotNull(batchMatched)
        assertEquals("yes", (batchMatched!!["result"]!!.jsonObject["ok"] as JsonPrimitive).contentOrNull)
    }

    @Test
    fun streamableHttpCallToolSkipsProgressNotificationsEndToEnd() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = thread(isDaemon = true) {
                server.accept().use { sock ->
                    val ins = sock.getInputStream().bufferedReader()
                    var contentLength = 0
                    while (true) {
                        val headerLine = ins.readLine() ?: break
                        if (headerLine.isEmpty()) break
                        if (headerLine.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = headerLine.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    val reqChars = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = ins.read(reqChars, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    val reqStr = String(reqChars, 0, read)
                    val idMatch = Regex("\"id\"\\s*:\\s*(\\d+)").find(reqStr)?.groupValues?.get(1) ?: "1"
                    val ssePayload = buildString {
                        append("event: message\r\n")
                        append("data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"progress\":50}}\r\n\r\n")
                        append("event: message\r\n")
                        append("data: {\"jsonrpc\":\"2.0\",\r\n")
                        append("data: \"id\":$idMatch,\r\n")
                        append("data: \"result\":{\"content\":[{\"type\":\"text\",\"text\":\"live-tool-ok\"}]}}\r\n\r\n")
                    }
                    val payloadBytes = ssePayload.toByteArray(Charsets.UTF_8)
                    val respHeaders = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/event-stream\r\n" +
                        "Content-Length: ${payloadBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    sock.getOutputStream().apply {
                        write(respHeaders.toByteArray(Charsets.US_ASCII))
                        write(payloadBytes)
                        flush()
                    }
                }
            }

            val cfg = McpClient.McpServerConfig(
                id = "local-streamable",
                name = "Stub",
                url = "http://127.0.0.1:$port/mcp",
                protocol = "streamable",
            )
            val result = McpClient.callTool(cfg, toolName = "ping", argsJson = "{}")
            worker.join(3000)
            assertEquals("live-tool-ok", result)
        }
    }
}
