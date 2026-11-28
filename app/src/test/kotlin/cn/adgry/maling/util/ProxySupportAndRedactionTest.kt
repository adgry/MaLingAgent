package cn.adgry.maling.util

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files
import java.util.Date

class ProxySupportAndRedactionTest {

    @Test
    fun proxySupportParsesValidHttpAndSocks5AndRejectsMalformedSafely() {
        assertNull(ProxySupport.validateProxyUrl(null))
        assertNull(ProxySupport.validateProxyUrl(""))
        assertNull(ProxySupport.validateProxyUrl("   "))
        assertNull(ProxySupport.parseProxy(null))
        assertNull(ProxySupport.parseProxy(""))

        assertNull(ProxySupport.validateProxyUrl("http://127.0.0.1:7890"))
        val httpProxy = ProxySupport.parseProxy("http://127.0.0.1:7890")
        assertNotNull(httpProxy)
        assertEquals(Proxy.Type.HTTP, httpProxy!!.type())
        assertEquals("127.0.0.1", (httpProxy.address() as InetSocketAddress).hostString)
        assertEquals(7890, (httpProxy.address() as InetSocketAddress).port)

        assertNull(ProxySupport.validateProxyUrl("socks5://127.0.0.1:1080"))
        val socksProxy = ProxySupport.parseProxy("socks5://127.0.0.1:1080")
        assertNotNull(socksProxy)
        assertEquals(Proxy.Type.SOCKS, socksProxy!!.type())
        assertEquals(1080, (socksProxy.address() as InetSocketAddress).port)

        // IPv6 host + uppercase scheme + trailing slash
        assertNull(ProxySupport.validateProxyUrl("HTTP://[::1]:8080/"))
        val ipv6Proxy = ProxySupport.parseProxy("HTTP://[::1]:8080/")
        assertNotNull(ipv6Proxy)
        assertEquals("::1", (ipv6Proxy!!.address() as InetSocketAddress).hostString)
        assertEquals(8080, (ipv6Proxy.address() as InetSocketAddress).port)

        // Malformed / disallowed inputs must never throw and must return error string / null
        val invalidInputs = listOf(
            "https://127.0.0.1:7890",
            "socks4://127.0.0.1:1080",
            "127.0.0.1:7890",
            "http://127.0.0.1",
            "http://127.0.0.1:0",
            "http://127.0.0.1:65536",
            "http://127.0.0.1:-1",
            "http://:7890",
            "http://user:pass@127.0.0.1:7890",
            "http://127.0.0.1:7890/subpath",
            "http://127.0.0.1:7890?a=1",
            "http://127.0.0.1:7890#frag",
            "not a valid uri %% :::",
            "http://[broken::ipv6:7890",
        )
        for (bad in invalidInputs) {
            assertNotNull("Expected error for invalid proxy: $bad", ProxySupport.validateProxyUrl(bad))
            assertNull("Expected null proxy for invalid input: $bad", ProxySupport.parseProxy(bad))
        }
    }

    @Test
    fun proxySupportResolvesPrecedenceAndAppliesToOkHttpBuilder() {
        assertEquals(
            "socks5://127.0.0.1:1080",
            ProxySupport.resolveProxyUrl(" socks5://127.0.0.1:1080 ", "http://127.0.0.1:7890"),
        )
        assertEquals(
            "http://127.0.0.1:7890",
            ProxySupport.resolveProxyUrl("   ", " http://127.0.0.1:7890 "),
        )
        assertEquals(
            "http://127.0.0.1:7890",
            ProxySupport.resolveProxyUrl(null, "http://127.0.0.1:7890"),
        )
        assertEquals("", ProxySupport.resolveProxyUrl(null, "  "))

        val withProxy = ProxySupport.applyProxy(OkHttpClient.Builder(), "http://127.0.0.1:7890").build()
        assertNotNull(withProxy.proxy)
        assertEquals(Proxy.Type.HTTP, withProxy.proxy!!.type())

        val withoutProxy = ProxySupport.applyProxy(OkHttpClient.Builder(), "invalid://bad").build()
        assertNull(withoutProxy.proxy)
    }

    @Test
    fun debugLogRedactsAllSecretPatternsBeforeLogcatAndDisk() {
        val googleKey = "AIzaSyA1234567890abcdefghijkLMNOPQRS"
        val ghpToken = "ghp_1234567890abcdefghijklmnopqrstuvwxyz"
        val ghPat = "github_pat_11ABCDEFG_0123456789abcdefghijklm"
        val skToken = "sk-proj-1234567890abcdef1234567890"
        val bearerTok = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.payload.sig"

        val raw = """
            Authorization: Bearer $bearerTok
            gemini=$googleKey
            gh1=$ghpToken
            gh2=$ghPat
            openai=$skToken
            {"api_key":"my_super_secret_key","password":"pw_value_99","token":"tok_abc123","secret":"sec_xyz789"}
            https://api.example.com/v1?api-key=querySecretVal&model=gpt
        """.trimIndent()

        val redacted = DebugLog.redact(raw)
        assertFalse("Google key leaked: $redacted", googleKey in redacted)
        assertFalse("ghp token leaked: $redacted", ghpToken in redacted)
        assertFalse("github_pat leaked: $redacted", ghPat in redacted)
        assertFalse("sk key leaked: $redacted", skToken in redacted)
        assertFalse("Bearer token leaked: $redacted", bearerTok in redacted)
        assertFalse("api_key leaked: $redacted", "my_super_secret_key" in redacted)
        assertFalse("password leaked: $redacted", "pw_value_99" in redacted)
        assertFalse("token leaked: $redacted", "tok_abc123" in redacted)
        assertFalse("secret leaked: $redacted", "sec_xyz789" in redacted)
        assertFalse("query api-key leaked: $redacted", "querySecretVal" in redacted)
        assertTrue("Non-secret query param should remain: $redacted", "&model=gpt" in redacted)
        assertTrue(redacted.contains("Bearer ***"))
        assertTrue(redacted.contains("AIza***"))
        assertTrue(redacted.contains("ghp_***"))
        assertTrue(redacted.contains("github_pat_***"))
        assertTrue(redacted.contains("sk-***"))

        // Payload prepared for BOTH Logcat & file log must redact throwable messages too
        val err = RuntimeException("Auth failed with Bearer $bearerTok and $googleKey")
        val payload = DebugLog.prepareLogPayload("Request failed for $skToken", err)
        assertFalse(skToken in payload)
        assertFalse(bearerTok in payload)
        assertFalse(googleKey in payload)

        // File log writes only redacted content
        val tmpDir = Files.createTempDirectory("maling_debuglog_test").toFile()
        try {
            DebugLog.initForTest(tmpDir)
            DebugLog.e("TestTag", "Leaked $ghpToken password=topsecret", err)
            val logFile = File(tmpDir, "debug.log")
            assertTrue(logFile.isFile)
            val content = logFile.readText(Charsets.UTF_8)
            assertFalse(ghpToken in content)
            assertFalse("topsecret" in content)
            assertFalse(bearerTok in content)
            assertFalse(googleKey in content)
        } finally {
            DebugLog.initForTest(null)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun crashHandlerRedactsSecretsUsesValidTimestampAndHandlesUnwritableDir() {
        val tmpDir = Files.createTempDirectory("maling_crash_test").toFile()
        try {
            val crashDir = File(tmpDir, "crash")
            val secretErr = IllegalStateException("Crash with key sk-test1234567890abcdef and password=myPass123")
            val reportFile = CrashHandler.writeCrashReport(
                dir = crashDir,
                threadName = "worker-1",
                throwable = secretErr,
                versionInfo = "v1.3.0 (5)",
                deviceInfo = "TestDevice",
                now = Date(1700000000123L),
            )
            assertNotNull(reportFile)
            val text = reportFile!!.readText(Charsets.UTF_8)
            assertFalse("Secret sk- key leaked in crash report: $text", "sk-test1234567890abcdef" in text)
            assertFalse("Secret password leaked in crash report: $text", "myPass123" in text)
            // Timestamp must have 3-digit millis (not broken "Sss" pattern)
            assertTrue("Expected valid yyyy-MM-dd HH:mm:ss.SSS header, got:\n$text", Regex("time: \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}").containsMatchIn(text))

            // Retention keeps at most 5 crash files
            for (i in 1..7) {
                CrashHandler.writeCrashReport(
                    dir = crashDir,
                    threadName = "t-$i",
                    throwable = RuntimeException("err $i"),
                    now = Date(1700000000000L + i * 1000L),
                )
            }
            val remaining = crashDir.listFiles { f -> f.isFile && f.name.startsWith("crash_") }?.size ?: 0
            assertEquals(5, remaining)

            // Passing a regular file as crash dir (cannot mkdirs/write as dir) must safely return null without throwing
            val blockingFile = File(tmpDir, "not_a_dir").apply { writeText("x") }
            val result = CrashHandler.writeCrashReport(
                dir = blockingFile,
                threadName = "main",
                throwable = RuntimeException("boom"),
            )
            assertNull(result)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
