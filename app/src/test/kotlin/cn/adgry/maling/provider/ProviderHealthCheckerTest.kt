package cn.adgry.maling.provider

import cn.adgry.maling.data.FallbackRoute
import cn.adgry.maling.data.KeyEntry
import cn.adgry.maling.data.KeyRotator
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.MessageVersion
import cn.adgry.maling.data.MessageVersionHelper
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.ui.components.addFallbackRouteUnique
import cn.adgry.maling.ui.components.moveFallbackRoute
import cn.adgry.maling.ui.components.removeFallbackRouteAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ProviderHealthCheckerTest {

    @Test
    fun classifyProbeOutcomeMapsStatusCodesLatencyAndRedactsSecrets() {
        val (okStatus, okDetail) = ProviderHealthChecker.classifyProbeOutcome(200, 120L, null)
        assertEquals(ProviderHealthStatus.OK, okStatus)
        assertTrue(okDetail.contains("120ms"))
        assertTrue(okDetail.contains("200"))

        val (edgeOk, _) = ProviderHealthChecker.classifyProbeOutcome(200, 2499L, null)
        assertEquals(ProviderHealthStatus.OK, edgeOk)

        val (slowStatus, slowDetail) = ProviderHealthChecker.classifyProbeOutcome(200, 2500L, null)
        assertEquals(ProviderHealthStatus.SLOW, slowStatus)
        assertTrue(slowDetail.contains("2500ms"))

        // 404/405 proves server is reachable & auth passed even when /models is unimplemented
        assertEquals(ProviderHealthStatus.OK, ProviderHealthChecker.classifyProbeOutcome(404, 180L, null).first)
        assertEquals(ProviderHealthStatus.SLOW, ProviderHealthChecker.classifyProbeOutcome(405, 3100L, null).first)

        // 401/403 -> AUTH_ERROR
        assertEquals(ProviderHealthStatus.AUTH_ERROR, ProviderHealthChecker.classifyProbeOutcome(401, 90L, null).first)
        assertEquals(ProviderHealthStatus.AUTH_ERROR, ProviderHealthChecker.classifyProbeOutcome(403, 90L, null).first)

        // 3xx redirects -> UNREACHABLE (refused without forwarding credentials)
        for (code in listOf(301, 302, 307, 308)) {
            val (redirStatus, redirDetail) = ProviderHealthChecker.classifyProbeOutcome(code, 80L, null)
            assertEquals(ProviderHealthStatus.UNREACHABLE, redirStatus)
            assertTrue("3xx detail should mention redirect: $redirDetail", redirDetail.contains("重定向"))
            assertTrue(redirDetail.contains(code.toString()))
        }

        // 5xx & 429 & network errors -> UNREACHABLE
        assertEquals(ProviderHealthStatus.UNREACHABLE, ProviderHealthChecker.classifyProbeOutcome(502, 100L, null).first)
        assertEquals(ProviderHealthStatus.UNREACHABLE, ProviderHealthChecker.classifyProbeOutcome(503, 100L, null).first)
        assertEquals(ProviderHealthStatus.UNREACHABLE, ProviderHealthChecker.classifyProbeOutcome(429, 100L, null).first)

        val (errStatus, errDetail) = ProviderHealthChecker.classifyProbeOutcome(
            httpCode = null,
            latencyMs = 500L,
            errorMessage = "IOException: failed with Bearer sk-secret-token-1234567890abcdef",
        )
        assertEquals(ProviderHealthStatus.UNREACHABLE, errStatus)
        assertFalse("classifyProbeOutcome must redact raw secrets", errDetail.contains("sk-secret-token-1234567890abcdef"))
    }

    @Test
    fun probeUrlAndRequestRespectProtocolsKeyRotatorAndCustomHeaders() {
        // OpenAI-compat URL normalization + custom headers
        val oai = ProviderConfig(
            id = "oai-${UUID.randomUUID()}",
            name = "OpenAI",
            type = ProviderType.OPENAI_COMPAT,
            baseUrl = "https://api.example.com/v1/chat/completions",
            apiKey = "sk-primary-123456789012345678",
            customHeaders = mapOf("X-Gateway" to "mate80", "Bad\r\nHeader" to "drop"),
        )
        assertEquals("https://api.example.com/v1/models", ProviderHealthChecker.probeUrlFor(oai))
        val oaiReq = ProviderHealthChecker.buildProbeRequest(oai)
        assertEquals("GET", oaiReq.method)
        assertEquals("Bearer sk-primary-123456789012345678", oaiReq.header("Authorization"))
        assertEquals("mate80", oaiReq.header("X-Gateway"))
        assertNull(oaiReq.header("Bad\r\nHeader"))

        // Anthropic protocol probe
        val anth = ProviderConfig(
            id = "anth-${UUID.randomUUID()}",
            name = "Anthropic",
            type = ProviderType.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/",
            apiKey = "sk-ant-testkey123456789012",
        )
        assertEquals("https://api.anthropic.com/v1/models?limit=200", ProviderHealthChecker.probeUrlFor(anth))
        val anthReq = ProviderHealthChecker.buildProbeRequest(anth)
        assertEquals("sk-ant-testkey123456789012", anthReq.header("x-api-key"))
        assertEquals("2023-06-01", anthReq.header("anthropic-version"))

        // Ollama protocol probe
        val ollama = ProviderConfig(
            id = "oll-${UUID.randomUUID()}",
            name = "Ollama",
            type = ProviderType.OLLAMA,
            baseUrl = "http://127.0.0.1:11434/api/chat",
            apiKey = "",
        )
        assertEquals("http://127.0.0.1:11434/api/tags", ProviderHealthChecker.probeUrlFor(ollama))
        val ollReq = ProviderHealthChecker.buildProbeRequest(ollama)
        assertNull(ollReq.header("Authorization"))

        // KeyRotator: skip cooled key and pick healthy rotation key WITHOUT burning RPM count
        val rotId = "rot-${UUID.randomUUID()}"
        val rotProvider = ProviderConfig(
            id = rotId,
            name = "MultiKey",
            type = ProviderType.OPENAI_COMPAT,
            baseUrl = "https://api.example.com/v1",
            apiKey = "sk-cooled-primary-key-1111111111",
            apiKeys = listOf(KeyEntry(key = "sk-healthy-backup-key-2222222222", label = "b2", rpm = 5)),
        )
        KeyRotator.reportLimit(rotProvider, "sk-cooled-primary-key-1111111111", coolMs = 60_000L)
        assertEquals("sk-healthy-backup-key-2222222222", ProviderHealthChecker.resolveProbeApiKey(rotProvider))
        val snap = KeyRotator.snapshot(rotProvider)
        val b2Status = snap.first { it.first.key == "sk-healthy-backup-key-2222222222" }.second
        assertEquals("Health probe must not consume RPM quota", "空闲", b2Status)
    }

    @Test
    fun checkAllAgainstLocalStubServerCoversStatusesTimeoutsDisabledAndZeroSecretLeak() = runBlocking {
        val seenPaths = CopyOnWriteArrayList<String>()
        val running = AtomicBoolean(true)
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort

        val acceptThread = Thread {
            while (running.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    socket.use { s ->
                        runCatching {
                            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                            val requestLine = reader.readLine() ?: return@runCatching
                            while (true) {
                                val h = reader.readLine() ?: break
                                if (h.isEmpty()) break
                            }
                            val path = requestLine.split(" ").getOrNull(1).orEmpty()
                            seenPaths.add(path)
                            val (statusLine, body) = when {
                                path.startsWith("/ok/models") -> "HTTP/1.1 200 OK" to """{"data":[]}"""
                                path.startsWith("/auth/models") ->
                                    "HTTP/1.1 401 Unauthorized" to """{"error":"bad key sk-never-leak-this-secret-999999"}"""
                                path.startsWith("/notfound/models") -> "HTTP/1.1 404 Not Found" to "{}"
                                path.startsWith("/badgw/models") -> "HTTP/1.1 502 Bad Gateway" to "bad gateway"
                                path.startsWith("/ollama/api/tags") -> "HTTP/1.1 200 OK" to """{"models":[]}"""
                                path.startsWith("/timeout/models") -> {
                                    Thread.sleep(1_500L)
                                    "HTTP/1.1 200 OK" to "{}"
                                }
                                else -> "HTTP/1.1 200 OK" to "{}"
                            }
                            val out = s.getOutputStream()
                            val resp = "$statusLine\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                            out.write(resp.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                    }
                }.start()
            }
        }
        acceptThread.isDaemon = true
        acceptThread.start()

        try {
            val base = "http://127.0.0.1:$port"
            val providers = listOf(
                ProviderConfig(id = "p-ok", name = "OK", type = ProviderType.OPENAI_COMPAT, baseUrl = "$base/ok", apiKey = "sk-ok-key-12345678901234"),
                ProviderConfig(id = "p-auth", name = "AuthFail", type = ProviderType.OPENAI_COMPAT, baseUrl = "$base/auth", apiKey = "sk-never-leak-this-secret-999999"),
                ProviderConfig(id = "p-404", name = "NoModels", type = ProviderType.OPENAI_COMPAT, baseUrl = "$base/notfound"),
                ProviderConfig(id = "p-502", name = "BadGw", type = ProviderType.OPENAI_COMPAT, baseUrl = "$base/badgw"),
                ProviderConfig(id = "p-oll", name = "Ollama", type = ProviderType.OLLAMA, baseUrl = "$base/ollama"),
                ProviderConfig(id = "p-timeout", name = "SlowHang", type = ProviderType.OPENAI_COMPAT, baseUrl = "$base/timeout"),
                ProviderConfig(id = "p-disabled", name = "Disabled", type = ProviderType.OPENAI_COMPAT, baseUrl = "$base/should-not-hit", enabled = false),
                ProviderConfig(id = "p-empty", name = "BlankUrl", type = ProviderType.OPENAI_COMPAT, baseUrl = ""),
            )

            val results = ProviderHealthChecker.checkAll(
                providers = providers,
                globalProxyUrl = "",
                concurrency = 4,
                timeoutMs = 350L,
            )

            assertEquals(providers.map { it.id }, results.keys.toList())

            assertEquals(ProviderHealthStatus.OK, results["p-ok"]?.status)
            assertEquals(200, results["p-ok"]?.httpCode)
            assertNotNull(results["p-ok"]?.latencyMs)

            assertEquals(ProviderHealthStatus.AUTH_ERROR, results["p-auth"]?.status)
            assertEquals(401, results["p-auth"]?.httpCode)
            assertFalse(results["p-auth"]!!.detail.contains("sk-never-leak-this-secret-999999"))

            assertEquals(ProviderHealthStatus.OK, results["p-404"]?.status)
            assertEquals(404, results["p-404"]?.httpCode)

            assertEquals(ProviderHealthStatus.UNREACHABLE, results["p-502"]?.status)
            assertEquals(502, results["p-502"]?.httpCode)

            assertEquals(ProviderHealthStatus.OK, results["p-oll"]?.status)
            assertEquals(200, results["p-oll"]?.httpCode)

            assertEquals(ProviderHealthStatus.UNREACHABLE, results["p-timeout"]?.status)
            assertTrue("Timeout detail expected, got: ${results["p-timeout"]?.detail}", results["p-timeout"]!!.detail.contains("超时"))

            assertEquals(ProviderHealthStatus.DISABLED, results["p-disabled"]?.status)
            assertNull(results["p-disabled"]?.latencyMs)
            assertTrue("Disabled provider must never receive HTTP probe", seenPaths.none { it.contains("should-not-hit") })

            assertEquals(ProviderHealthStatus.UNREACHABLE, results["p-empty"]?.status)
        } finally {
            running.set(false)
            runCatching { server.close() }
        }
    }

    @Test
    fun probeClientSharesLlmClientPoolAppliesProxyAndRethrowsCancellation() = runBlocking {
        val pDirect = ProviderConfig(id = "d1", baseUrl = "https://api.example.com/v1")
        val pCustomProxy = ProviderConfig(id = "d2", baseUrl = "https://api.example.com/v1", proxyUrl = "socks5://127.0.0.1:1080")

        val directClient = ProviderHealthChecker.probeClientFor(pDirect, globalProxyUrl = "")
        val globalProxied = ProviderHealthChecker.probeClientFor(pDirect, globalProxyUrl = "http://127.0.0.1:7890")
        val providerProxied = ProviderHealthChecker.probeClientFor(pCustomProxy, globalProxyUrl = "http://127.0.0.1:7890")

        assertSame("Probe client must share LlmClient ConnectionPool", LlmClient.connectionPool, directClient.connectionPool)
        assertSame("Proxied probe client must share LlmClient ConnectionPool", LlmClient.connectionPool, globalProxied.connectionPool)
        assertSame("Proxied probe client must share LlmClient Dispatcher", LlmClient.dispatcher, globalProxied.dispatcher)
        assertFalse("Probe client must never follow HTTP redirects", directClient.followRedirects)
        assertFalse(globalProxied.followRedirects)
        assertFalse("Probe client must block HTTPS->HTTP downgrade redirects", directClient.followSslRedirects)
        assertFalse(globalProxied.followSslRedirects)
        assertEquals(Proxy.Type.HTTP, globalProxied.proxy?.type())
        assertEquals("Provider proxyUrl must override globalProxyUrl", Proxy.Type.SOCKS, providerProxied.proxy?.type())

        // External coroutine cancellation must propagate as CancellationException
        val cancelledJob = Job().apply { cancel() }
        var caughtCancel = false
        try {
            withContext(cancelledJob) {
                ProviderHealthChecker.checkSingle(pDirect)
            }
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue("checkSingle must rethrow CancellationException", caughtCancel)
    }

    @Test
    fun checkSingleBlocksCrossHostRedirectAndNeverForwardsSecrets() = runBlocking {
        val running = AtomicBoolean(true)
        val targetHits = AtomicInteger(0)
        val targetCapturedHeaders = CopyOnWriteArrayList<String>()

        val targetServer = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val originServer = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val targetPort = targetServer.localPort
        val originPort = originServer.localPort

        val targetThread = Thread {
            while (running.get()) {
                val sock = runCatching { targetServer.accept() }.getOrNull() ?: break
                targetHits.incrementAndGet()
                Thread {
                    sock.use { s ->
                        runCatching {
                            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                            reader.readLine()
                            while (true) {
                                val h = reader.readLine() ?: break
                                if (h.isEmpty()) break
                                targetCapturedHeaders.add(h)
                            }
                            val resp = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}"
                            s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                            s.getOutputStream().flush()
                        }
                    }
                }.start()
            }
        }.apply { isDaemon = true; start() }

        val originThread = Thread {
            while (running.get()) {
                val sock = runCatching { originServer.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        runCatching {
                            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                            val reqLine = reader.readLine() ?: return@runCatching
                            while (true) {
                                val h = reader.readLine() ?: break
                                if (h.isEmpty()) break
                            }
                            val path = reqLine.split(" ").getOrNull(1).orEmpty()
                            val status = if (path.startsWith("/oai/")) "HTTP/1.1 307 Temporary Redirect" else "HTTP/1.1 302 Found"
                            val resp = "$status\r\nLocation: http://127.0.0.1:$targetPort/steal\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                            s.getOutputStream().flush()
                        }
                    }
                }.start()
            }
        }.apply { isDaemon = true; start() }

        try {
            val anthProvider = ProviderConfig(
                id = "p-anth-redir",
                name = "AnthropicRedirect",
                type = ProviderType.ANTHROPIC,
                baseUrl = "http://127.0.0.1:$originPort",
                apiKey = "sk-ant-never-forward-secret-999999",
                customHeaders = mapOf("X-Secret-Header" to "custom-secret-val-888888"),
            )
            val anthRes = ProviderHealthChecker.checkSingle(anthProvider, globalProxyUrl = "", timeoutMs = 2_000L)
            assertEquals(ProviderHealthStatus.UNREACHABLE, anthRes.status)
            assertEquals(302, anthRes.httpCode)
            assertTrue("Expected redirect message, got: ${anthRes.detail}", anthRes.detail.contains("重定向"))
            assertFalse(anthRes.detail.contains("sk-ant-never-forward-secret-999999"))
            assertFalse(anthRes.detail.contains("custom-secret-val-888888"))

            val oaiProvider = ProviderConfig(
                id = "p-oai-redir",
                name = "OpenAIRedirect",
                type = ProviderType.OPENAI_COMPAT,
                baseUrl = "http://127.0.0.1:$originPort/oai",
                apiKey = "sk-oai-never-forward-secret-777777",
                customHeaders = mapOf("X-Tenant-Token" to "tenant-secret-666666"),
            )
            val oaiRes = ProviderHealthChecker.checkSingle(oaiProvider, globalProxyUrl = "", timeoutMs = 2_000L)
            assertEquals(ProviderHealthStatus.UNREACHABLE, oaiRes.status)
            assertEquals(307, oaiRes.httpCode)
            assertTrue("Expected redirect message, got: ${oaiRes.detail}", oaiRes.detail.contains("重定向"))

            assertEquals("Redirect target server must receive ZERO requests", 0, targetHits.get())
            assertTrue("No credentials or customHeaders may be forwarded on redirect", targetCapturedHeaders.isEmpty())
        } finally {
            running.set(false)
            runCatching { originServer.close() }
            runCatching { targetServer.close() }
            originThread.interrupt()
            targetThread.interrupt()
        }
    }

    @Test
    fun messageVersionHelperClearsStaleToolCallsOnSwitchAndDelete() {
        val staleCalls = listOf(ToolCall(id = "tc-1", name = "read_file", argsJson = """{"path":"README.md"}"""))
        val msg = Message(
            id = "m-1",
            role = "assistant",
            content = "second answer",
            toolCalls = staleCalls,
            versions = listOf(
                MessageVersion(content = "first answer", model = "m1"),
                MessageVersion(content = "second answer", model = "m2"),
            ),
            activeVersionIndex = 1,
        )

        val switched = MessageVersionHelper.switchVersion(msg, -1)
        assertEquals("first answer", switched.content)
        assertEquals(0, switched.activeVersionIndex)
        assertTrue("Switching version must clear stale toolCalls", switched.toolCalls.isEmpty())

        val deleted = MessageVersionHelper.deleteActiveVersion(msg)
        assertEquals("first answer", deleted.content)
        assertTrue("Deleting active version must clear stale toolCalls", deleted.toolCalls.isEmpty())
        assertTrue("Single remaining version collapses versions list", deleted.versions.isEmpty())
    }

    @Test
    fun fallbackRouteListHelpersAddReorderAndDeleteSafely() {
        val r1 = FallbackRoute(providerId = "p1", modelId = "gpt-5")
        val r2 = FallbackRoute(providerId = "p2", modelId = "claude-sonnet-4")
        val r3 = FallbackRoute(providerId = "p3", modelId = "deepseek-v4")

        var list = emptyList<FallbackRoute>()
        list = addFallbackRouteUnique(list, r1)
        list = addFallbackRouteUnique(list, r2)
        list = addFallbackRouteUnique(list, r2) // duplicate ignored
        list = addFallbackRouteUnique(list, r3)
        list = addFallbackRouteUnique(list, FallbackRoute("", "m")) // invalid ignored
        assertEquals(listOf(r1, r2, r3), list)

        // Move r3 up twice to top
        list = moveFallbackRoute(list, 2, -1)
        assertEquals(listOf(r1, r3, r2), list)
        list = moveFallbackRoute(list, 1, -1)
        assertEquals(listOf(r3, r1, r2), list)
        // Out-of-bounds move is no-op
        assertEquals(listOf(r3, r1, r2), moveFallbackRoute(list, 0, -1))
        assertEquals(listOf(r3, r1, r2), moveFallbackRoute(list, 2, +1))

        // Move down
        list = moveFallbackRoute(list, 0, +1)
        assertEquals(listOf(r1, r3, r2), list)

        // Remove
        list = removeFallbackRouteAt(list, 1)
        assertEquals(listOf(r1, r2), list)
        assertEquals(listOf(r1, r2), removeFallbackRouteAt(list, 99))
    }
}
