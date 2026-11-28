package cn.adgry.maling.util

import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.data.PluginEndpoint
import cn.adgry.maling.data.PluginRepo
import cn.adgry.maling.data.PluginTool
import cn.adgry.maling.plugin.PluginExecutor
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class JsonArgAndPluginExecutorTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Test
    fun jsonArgHandlesObjectsArraysNullsAndLongsWithoutThrowing() {
        val args = """
            {
              "url": "https://example.com/api",
              "headers": {"Authorization": "Bearer abc", "X-Test": "1"},
              "tags": ["a", "b"],
              "count": 42,
              "begin_ms": 1764321600000,
              "flag": true,
              "empty": null
            }
        """.trimIndent()

        assertEquals("https://example.com/api", JsonArg.string(args, "url"))
        assertEquals("""{"Authorization":"Bearer abc","X-Test":"1"}""", JsonArg.string(args, "headers"))
        assertEquals("""["a","b"]""", JsonArg.string(args, "tags"))
        assertEquals("42", JsonArg.string(args, "count"))
        assertEquals("true", JsonArg.string(args, "flag"))
        assertNull(JsonArg.string(args, "empty"))
        assertNull(JsonArg.string(args, "missing"))

        assertEquals(42, JsonArg.int(args, "count"))
        assertNull(JsonArg.int(args, "headers"))
        assertNull(JsonArg.int(args, "tags"))
        assertNull(JsonArg.int(args, "empty"))

        assertEquals(1764321600000L, JsonArg.long(args, "begin_ms"))
        assertNull(JsonArg.long(args, "headers"))

        assertEquals(true, JsonArg.bool(args, "flag"))
        assertNull(JsonArg.bool(args, "headers"))
        assertNull(JsonArg.bool(args, "empty"))

        val headersObj = JsonArg.obj(args, "headers")
        assertNotNull(headersObj)
        assertEquals("1", headersObj!!["X-Test"]?.jsonPrimitive?.content)
        assertNull(JsonArg.obj(args, "url"))

        val tagsArr = JsonArg.array(args, "tags")
        assertNotNull(tagsArr)
        assertEquals(2, tagsArr!!.size)
        assertNull(JsonArg.array(args, "headers"))
    }

    @Test
    fun pluginExecutorUrlEncodesParamsEscapesJsonBodiesAndExtractsArrayPaths() {
        val argsObj = json.parseToJsonElement(
            """{"city":"上海 & 测试","q":"a=1&b=2#x","msg":"hi \"world\"\nline2","n":7,"meta":{"k":"v"}}""",
        ).jsonObject

        // URL-encoding for path & query params + clearing missing placeholders
        val encodedWeather = PluginExecutor.substituteUrl("https://wttr.in/{{city}}?format=j1", argsObj)
        assertEquals("https://wttr.in/%E4%B8%8A%E6%B5%B7%20%26%20%E6%B5%8B%E8%AF%95?format=j1", encodedWeather)

        val encodedQuery = PluginExecutor.substituteUrl("https://api.example.com/search?q={{q}}&opt={{missing}}", argsObj)
        assertEquals("https://api.example.com/search?q=a%3D1%26b%3D2%23x&opt=", encodedQuery)

        // Header CR/LF stripping
        val headerArgs = json.parseToJsonElement("""{"tok":"abc\r\nX-Injected: evil"}""").jsonObject
        assertEquals("Bearer abcX-Injected: evil", PluginExecutor.substituteHeader("Bearer {{tok}}", headerArgs))

        // JSON body template escaping (quoted string + unquoted primitives/objects/missing)
        val bodyTemplate = """{"text":"{{msg}}","count":{{n}},"meta":{{meta}},"empty":{{missing}},"optStr":"{{missing}}"}"""
        val renderedBody = PluginExecutor.substituteBody(bodyTemplate, argsObj)
        val parsedBody = json.parseToJsonElement(renderedBody) as JsonObject
        assertEquals("hi \"world\"\nline2", parsedBody["text"]?.jsonPrimitive?.content)
        assertEquals("7", parsedBody["count"]?.jsonPrimitive?.content)
        assertEquals("v", parsedBody["meta"]?.jsonObject?.get("k")?.jsonPrimitive?.content)
        assertEquals("", parsedBody["optStr"]?.jsonPrimitive?.content)

        // resultPath with JsonArray numeric indices & bracket notation
        val sampleJson = """
            {
              "current_condition": [
                {"temp_C": "22", "humidity": "55"}
              ],
              "data": [
                {"value": "first"},
                {"value": "second"}
              ],
              "rates": {"CNY": 7.25, "EUR": 0.92}
            }
        """.trimIndent()
        assertEquals("22", PluginExecutor.extractResult("current_condition.0.temp_C", sampleJson))
        assertEquals("""{"temp_C":"22","humidity":"55"}""", PluginExecutor.extractResult("current_condition.0", sampleJson))
        assertEquals("second", PluginExecutor.extractResult("data.1.value", sampleJson))
        assertEquals("first", PluginExecutor.extractResult("data[0].value", sampleJson))
        assertEquals("7.25", PluginExecutor.extractResult("rates.cny", sampleJson))
        // Out of bounds gracefully falls back to body
        assertEquals(sampleJson, PluginExecutor.extractResult("data.99.value", sampleJson))

        // Risk classification: GET=LOW, POST=MEDIUM
        val getTool = PluginTool("t_get", "get", "{}", PluginEndpoint("GET", "https://example.com"))
        val postTool = PluginTool("t_post", "post", "{}", PluginEndpoint("POST", "https://example.com"))
        assertEquals(ToolDef.Risk.LOW, PluginExecutor.toToolDef(getTool).risk)
        assertEquals(ToolDef.Risk.MEDIUM, PluginExecutor.toToolDef(postTool).risk)

        // Proxy client honors ProxySupport
        val proxied = PluginExecutor.clientForProxy("http://127.0.0.1:7890")
        assertNotNull(proxied.proxy)
        assertEquals(Proxy.Type.HTTP, proxied.proxy!!.type())
    }

    @Test
    fun executeRawAcceptsJsonObjectHeadersWithoutCrashing() = runBlocking {
        var receivedHeader: String? = null
        var receivedBody: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/echo") { exchange ->
            receivedHeader = exchange.requestHeaders.getFirst("X-Custom-Token")
            receivedBody = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
            val out = """{"ok":true}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, out.size.toLong())
            exchange.responseBody.use { it.write(out) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/echo"
            val args = """
                {
                  "url": "$url",
                  "method": "POST",
                  "headers": {"X-Custom-Token": "hello-123"},
                  "body": {"msg": "ping"}
                }
            """.trimIndent()
            val result = PluginExecutor.executeRaw(args)
            assertEquals("""{"ok":true}""", result)
            assertEquals("hello-123", receivedHeader)
            assertEquals("""{"msg":"ping"}""", receivedBody)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun builtinPluginManifestsValidateAndWorkWithPluginExecutor() {
        val pluginDir = listOf(File("src/main/assets/plugins"), File("app/src/main/assets/plugins"))
            .firstOrNull { it.isDirectory }
            ?: error("Unable to locate assets/plugins directory")

        val ipManifest = PluginRepo.parseAndValidate(File(pluginDir, "builtin_ip.json").readText())
        val ipTool = ipManifest.tools.first { it.name == "ip_lookup" }
        val ipReqEmpty = PluginExecutor.buildRequest(ipTool, "{}")
        assertFalse("Omitted {{ip}} placeholder must not remain literal: ${ipReqEmpty.url}", ipReqEmpty.url.toString().contains("{{"))
        assertTrue(ipReqEmpty.url.toString().startsWith("http://ip-api.com/json/?"))

        val ipReqSpecific = PluginExecutor.buildRequest(ipTool, """{"ip":"8.8.8.8"}""")
        assertTrue(ipReqSpecific.url.toString().startsWith("http://ip-api.com/json/8.8.8.8?"))

        val weatherManifest = PluginRepo.parseAndValidate(File(pluginDir, "builtin_weather.json").readText())
        val weatherTool = weatherManifest.tools.first { it.name == "weather_query" }
        val weatherReq = PluginExecutor.buildRequest(weatherTool, """{"city":"上海"}""")
        assertTrue(weatherReq.url.encodedPath.contains("%E4%B8%8A%E6%B5%B7"))
        val weatherOut = PluginExecutor.extractResult(
            weatherTool.endpoint.resultPath,
            """{"current_condition":[{"temp_C":"25","weatherDesc":[{"value":"Sunny"}]}],"weather":[{}]}""",
        )
        assertTrue(weatherOut.contains("\"temp_C\":\"25\""))
        assertFalse(weatherOut.contains("\"weather\""))

        val exchangeManifest = PluginRepo.parseAndValidate(File(pluginDir, "builtin_exchange.json").readText())
        val exchangeTool = exchangeManifest.tools.first { it.name == "exchange_rate" }
        val exchangeReq = PluginExecutor.buildRequest(exchangeTool, """{"from":"USD","to":"CNY"}""")
        assertEquals("https://open.er-api.com/v6/latest/USD", exchangeReq.url.toString())
        // Test POST body rendering sanity
        val postTool = PluginTool(
            name = "demo_post",
            parameters = "{}",
            endpoint = PluginEndpoint(
                method = "POST",
                url = "https://example.com/items/{{id}}",
                bodyTemplate = """{"note":"{{note}}"}""",
            ),
        )
        val postReq = PluginExecutor.buildRequest(postTool, """{"id":"a/b","note":"x\"y"}""")
        val buf = Buffer()
        postReq.body!!.writeTo(buf)
        assertEquals("""{"note":"x\"y"}""", buf.readUtf8())
        assertTrue(postReq.url.encodedPath.endsWith("/a%2Fb"))
    }

    @Test
    fun pluginExecutorBoundsOversizedResponsesAndPropagatesCancellation() = runBlocking {
        // Direct bounded reader check
        val bigBody = "Z".repeat(20_000).toResponseBody("text/plain".toMediaType())
        val (boundedText, truncated) = PluginExecutor.readBoundedBody(bigBody, maxBytes = 2048)
        assertTrue("Expected oversized response to be flagged truncated", truncated)
        assertEquals(2048, boundedText.length)

        val releaseSlow = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/huge") { exchange ->
            val payload = ByteArray(700 * 1024) { 'X'.code.toByte() }
            exchange.sendResponseHeaders(200, payload.size.toLong())
            runCatching { exchange.responseBody.use { it.write(payload) } }
        }
        server.createContext("/slow") { exchange ->
            releaseSlow.await(5, TimeUnit.SECONDS)
            runCatching {
                val out = "ok".toByteArray()
                exchange.sendResponseHeaders(200, out.size.toLong())
                exchange.responseBody.use { it.write(out) }
            }
        }
        server.start()
        try {
            val hugeUrl = "http://127.0.0.1:${server.address.port}/huge"
            val hugeRes = PluginExecutor.executeRaw("""{"url":"$hugeUrl","method":"GET"}""")
            assertTrue("executeRaw should return bounded content", hugeRes.length == 20000 && hugeRes.all { it == 'X' })

            val slowUrl = "http://127.0.0.1:${server.address.port}/slow"
            val t0 = System.currentTimeMillis()
            val deferred = async(Dispatchers.IO) {
                PluginExecutor.executeRaw("""{"url":"$slowUrl","method":"GET"}""")
            }
            delay(120)
            deferred.cancel()
            var cancelled = false
            try {
                deferred.await()
            } catch (_: CancellationException) {
                cancelled = true
            }
            val elapsed = System.currentTimeMillis() - t0
            assertTrue("executeRaw must rethrow CancellationException instead of returning ERROR", cancelled)
            assertTrue("executeRaw cancellation should complete promptly (<2500ms), took ${elapsed}ms", elapsed < 2500L)
        } finally {
            releaseSlow.countDown()
            server.stop(0)
        }
    }
}
