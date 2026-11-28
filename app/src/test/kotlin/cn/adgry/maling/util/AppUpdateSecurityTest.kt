package cn.adgry.maling.util

import cn.adgry.maling.data.AppSettings
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Executors

class AppUpdateSecurityTest {

    @Test
    fun updateClientsDisableSslRedirectsAndResolveGlobalProxyFallback() {
        val defaultClient = OkHttpClient.Builder().followSslRedirects(true).build()
        val secured = AppUpdate.secureClient(defaultClient)
        assertFalse("followSslRedirects must be false to block HTTPS->HTTP downgrade", secured.followSslRedirects)
        assertTrue("Same-scheme HTTPS->HTTPS redirects must stay enabled for GitHub Releases CDN", secured.followRedirects)

        // Update-specific proxy overrides global proxy
        val overrideSettings = AppSettings(
            updateProxyUrl = "socks5://127.0.0.1:1080",
            globalProxyUrl = "http://127.0.0.1:7890",
        )
        val overrideCfg = AppUpdate.configFromSettings(overrideSettings)
        assertEquals("socks5://127.0.0.1:1080", overrideCfg.proxyUrl)
        val overrideClient = AppUpdate.buildClientForConfig(defaultClient, overrideCfg).getOrThrow()
        assertFalse(overrideClient.followSslRedirects)
        assertEquals(Proxy.Type.SOCKS, overrideClient.proxy!!.type())

        // Blank update proxy falls back to global proxy
        val fallbackSettings = AppSettings(
            updateProxyUrl = "",
            globalProxyUrl = "http://127.0.0.1:7890",
        )
        val fallbackCfg = AppUpdate.configFromSettings(fallbackSettings)
        assertEquals("http://127.0.0.1:7890", fallbackCfg.proxyUrl)
        val fallbackClient = AppUpdate.buildClientForConfig(defaultClient, fallbackCfg).getOrThrow()
        assertFalse(fallbackClient.followSslRedirects)
        assertEquals(Proxy.Type.HTTP, fallbackClient.proxy!!.type())

        // Direct buildClientForConfig with UpdateConfig(proxyUrl="", globalProxyUrl="http://...") also applies fallback
        val directFallback = AppUpdate.buildClientForConfig(
            defaultClient,
            AppUpdate.UpdateConfig(proxyUrl = "", globalProxyUrl = "http://127.0.0.1:8888"),
        ).getOrThrow()
        assertEquals(Proxy.Type.HTTP, directFallback.proxy!!.type())
        assertEquals(8888, (directFallback.proxy!!.address() as InetSocketAddress).port)
    }

    @Test
    fun httpsToHttpDowngradeRedirectIsBlocked() = runTest {
        var contactedCleartextTarget = false
        val downgradeInterceptor = Interceptor { chain ->
            val req = chain.request()
            if (req.url.scheme == "http") {
                contactedCleartextTarget = true
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"tag_name":"v9.9.9"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "http://evil.example/downgraded.apk")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
        }
        val client = OkHttpClient.Builder()
            .followSslRedirects(true) // Deliberately true; AppUpdate.secureClient must force false!
            .addInterceptor(downgradeInterceptor)
            .build()

        val checkRes = AppUpdate.checkLatestFromUrl(
            apiUrl = "https://api.github.com/repos/adgry/MaLingAgent/releases/latest",
            currentVersion = "1.2.0",
            client = client,
        )
        assertTrue("Expected downgrade check to fail with Error, got: $checkRes", checkRes is AppUpdate.CheckResult.Error)
        assertFalse("Cleartext downgrade redirect target must never be contacted", contactedCleartextTarget)

        val tmpDir = Files.createTempDirectory("maling_downgrade_test").toFile()
        try {
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.3.0",
                apkUrl = "https://github.com/adgry/MaLingAgent/releases/download/v1.3.0/app.apk",
                apkName = "MaLingAgent-v1.3.0-arm64.apk",
                apkSizeBytes = 1024L,
                sha256Url = null,
                htmlUrl = "",
                notes = "",
            )
            val dlRes = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = File(tmpDir, "updates"),
                info = info,
                candidateSources = listOf(
                    AppUpdateDownloader.DownloadSource(
                        id = "direct",
                        label = "GitHub 直连",
                        apkUrl = info.apkUrl!!,
                    ),
                ),
                client = client,
                onProgress = {},
            )
            assertTrue("Expected download to fail on HTTPS->HTTP downgrade", dlRes.isFailure)
            assertTrue(
                "Expected SecurityException for downgrade redirect, got: ${dlRes.exceptionOrNull()}",
                dlRes.exceptionOrNull() is SecurityException,
            )
            assertFalse("Cleartext downgrade redirect target must never be contacted", contactedCleartextTarget)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun sha256CandidatesPrioritizeOfficialGithubDirectOverActiveMirror() {
        val officialSha = "https://github.com/adgry/MaLingAgent/releases/download/v1.3.0/app.apk.sha256"
        val mirrorASha = "https://gh-proxy.com/$officialSha"
        val mirrorBSha = "https://ghfast.top/$officialSha"

        val ranked = listOf(
            AppUpdateDownloader.RankedSource(
                source = AppUpdateDownloader.DownloadSource("https://gh-proxy.com/", "gh-proxy.com", "https://gh-proxy.com/apk", mirrorASha),
                supportsRange = true,
                totalBytes = 1000L,
                ttfbMs = 10L,
                throughputBytesPerSec = 10_000_000L,
                probeSucceeded = true,
            ),
            AppUpdateDownloader.RankedSource(
                source = AppUpdateDownloader.DownloadSource("https://ghfast.top/", "ghfast.top", "https://ghfast.top/apk", mirrorBSha),
                supportsRange = true,
                totalBytes = 1000L,
                ttfbMs = 20L,
                throughputBytesPerSec = 5_000_000L,
                probeSucceeded = true,
            ),
            AppUpdateDownloader.RankedSource(
                source = AppUpdateDownloader.DownloadSource("direct", "GitHub 直连", "https://github.com/apk", officialSha),
                supportsRange = true,
                totalBytes = 1000L,
                ttfbMs = 200L,
                throughputBytesPerSec = 500_000L,
                probeSucceeded = true,
            ),
        )

        val shaCandidates = AppUpdateDownloader.buildSha256Candidates(
            officialShaUrl = officialSha,
            rankedSources = ranked,
            apkSourceId = "https://gh-proxy.com/",
        )
        assertEquals(listOf(officialSha, mirrorBSha, mirrorASha), shaCandidates)
    }

    @Test
    fun officialSha256DetectsTrojanizedMirrorEvenWhenMirrorForgesItsOwnSha256() = runBlocking {
        val realApk = ByteArray(100 * 1024) { (it % 251).toByte() }
        val trojanApk = ByteArray(100 * 1024) { ((it + 99) % 251).toByte() }
        val realSha = sha256Hex(realApk)
        val forgedSha = sha256Hex(trojanApk)
        val shaRequests = Collections.synchronizedList(mutableListOf<String>())

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/mirror/app.apk") { exchange ->
            exchange.sendResponseHeaders(200, trojanApk.size.toLong())
            exchange.responseBody.use { it.write(trojanApk) }
        }
        server.createContext("/mirror/app.apk.sha256") { exchange ->
            shaRequests.add("mirror")
            val bytes = "$forgedSha  app.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/official/app.apk.sha256") { exchange ->
            shaRequests.add("official")
            val bytes = "$realSha  app.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_sha_official_first").toFile()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.3.0",
                apkUrl = "$base/mirror/app.apk",
                apkName = "MaLingAgent-v1.3.0-arm64.apk",
                apkSizeBytes = trojanApk.size.toLong(),
                sha256Url = "$base/official/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val mirrorSource = AppUpdateDownloader.DownloadSource(
                id = "mirror",
                label = "镜像源",
                apkUrl = "$base/mirror/app.apk",
                sha256Url = "$base/mirror/app.apk.sha256",
            )
            val res = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = File(tmpDir, "updates"),
                info = info,
                candidateSources = listOf(mirrorSource),
                client = OkHttpClient.Builder().build(),
                chunkSize = 256L * 1024L,
                onProgress = {},
            )
            assertTrue("Tampered mirror APK must fail official SHA-256 verification", res.isFailure)
            assertTrue(res.exceptionOrNull() is SecurityException)
            assertEquals(listOf("official"), shaRequests)
            assertNotNull(res.exceptionOrNull()?.message)
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
