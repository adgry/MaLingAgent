package cn.adgry.maling.util

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AppUpdateHardeningTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ============ 1. Mandatory APK Package & Signing-Cert Verification (#408 P0 #1) ============

    @Test
    fun verifyApkIdentityAcceptsMatchingPackageAndCertAndRejectsTamperedOrRogue() {
        val goodCert = "a".repeat(64)
        val rogueCert = "b".repeat(64)

        assertTrue(
            AppUpdate.verifyApkIdentity(
                archivePackageName = "cn.adgry.maling",
                archiveCertSha256s = setOf(goodCert.uppercase()),
                expectedPackageName = "cn.adgry.maling",
                expectedCertSha256s = setOf(goodCert),
            ).isSuccess,
        )

        // Wrong package name (e.g. trojanized APK from compromised mirror with its own .sha256)
        val wrongPkg = AppUpdate.verifyApkIdentity(
            archivePackageName = "com.evil.trojan",
            archiveCertSha256s = setOf(goodCert),
            expectedPackageName = "cn.adgry.maling",
            expectedCertSha256s = setOf(goodCert),
        )
        assertTrue(wrongPkg.isFailure)
        assertTrue(wrongPkg.exceptionOrNull() is SecurityException)
        assertTrue(wrongPkg.exceptionOrNull()?.message.orEmpty().contains("包名不匹配"))

        // Rogue signing certificate
        val wrongCert = AppUpdate.verifyApkIdentity(
            archivePackageName = "cn.adgry.maling",
            archiveCertSha256s = setOf(rogueCert),
            expectedPackageName = "cn.adgry.maling",
            expectedCertSha256s = setOf(goodCert),
        )
        assertTrue(wrongCert.isFailure)
        assertTrue(wrongCert.exceptionOrNull() is SecurityException)
        assertTrue(wrongCert.exceptionOrNull()?.message.orEmpty().contains("签名证书"))

        // Corrupt / unsigned archive
        assertTrue(
            AppUpdate.verifyApkIdentity(null, emptySet(), "cn.adgry.maling", setOf(goodCert)).isFailure,
        )
        assertTrue(
            AppUpdate.verifyApkIdentity("cn.adgry.maling", emptySet(), "cn.adgry.maling", setOf(goodCert)).isFailure,
        )
    }

    @Test
    fun downloadApkWithSourcesDeletesTamperedApkWhenSignatureVerifierRejectsEvenWithoutSha256() = runBlocking {
        val payload = ByteArray(16 * 1024) { (it % 251).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/rogue.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val updatesDir = tmp.newFolder("updates_sig_reject")
            val info = AppUpdate.ReleaseInfo(
                tagName = "v9.9.9",
                apkUrl = "http://127.0.0.1:${server.address.port}/rogue.apk",
                apkName = "MaLingAgent-v9.9.9-arm64.apk",
                apkSizeBytes = payload.size.toLong(),
                sha256Url = null, // No .sha256 asset at all!
                htmlUrl = "",
                notes = "",
            )
            val src = AppUpdateDownloader.DownloadSource("m1", "镜像1", info.apkUrl!!, null)
            val result = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(src),
                client = OkHttpClient.Builder().build(),
                apkSignatureVerifier = {
                    Result.failure(SecurityException("安装包签名证书与当前应用不一致，已拦截并删除"))
                },
                onProgress = {},
            )
            assertTrue("Tampered APK must be rejected", result.isFailure)
            assertTrue(result.exceptionOrNull() is SecurityException)
            assertTrue(
                "No committed APK or leftover .part file should remain",
                updatesDir.listFiles().orEmpty().none { it.name.endsWith(".apk") || it.name.endsWith(".part") },
            )
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    // ============ 2. HTML Error-Page Probe Rejection, Size Mismatch & MAX_APK_BYTES Guard (#408 P1 #4) ============

    @Test
    fun probeRejectsHtmlErrorPageAndSizeMismatchAndEnforcesMaxApkBytes() = runBlocking {
        val realApk = ByteArray(128 * 1024) { ((it * 17) % 251).toByte() }
        val htmlErr = "<html><body>502 Bad Gateway</body></html>".toByteArray(Charsets.UTF_8)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/html-error.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, htmlErr.size.toLong())
            ex.responseBody.use { it.write(htmlErr) }
        }
        server.createContext("/bogus-size.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.responseHeaders.add("Content-Range", "bytes 0-65535/${AppUpdateDownloader.MAX_APK_BYTES + 1024L}")
            ex.sendResponseHeaders(206, 65536L)
            ex.responseBody.use { it.write(realApk, 0, 65536) }
        }
        server.createContext("/good.apk") { ex ->
            Thread.sleep(40)
            ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
            ex.responseHeaders.add("Content-Range", "bytes 0-65535/${realApk.size}")
            ex.sendResponseHeaders(206, 65536L)
            ex.responseBody.use { it.write(realApk, 0, 65536) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val ranked = AppUpdateDownloader.probeAndRankSources(
                sources = listOf(
                    AppUpdateDownloader.DownloadSource("html", "错误页镜像", "$base/html-error.apk"),
                    AppUpdateDownloader.DownloadSource("bogus", "伪造超大源", "$base/bogus-size.apk"),
                    AppUpdateDownloader.DownloadSource("good", "正常镜像", "$base/good.apk"),
                ),
                client = OkHttpClient.Builder().build(),
                fallbackTotalBytes = realApk.size.toLong(),
                probeTimeoutMs = 3000L,
            )
            assertEquals("good", ranked[0].source.id)
            assertTrue(ranked[0].probeSucceeded)
            assertFalse(ranked.first { it.source.id == "html" }.probeSucceeded)
            assertFalse(ranked.first { it.source.id == "bogus" }.probeSucceeded)

            // Direct helper checks
            assertTrue(AppUpdateDownloader.isRejectedProbeContentType("text/html; charset=utf-8", 0L))
            assertTrue(AppUpdateDownloader.isRejectedProbeContentType("text/plain", 1024L))
            assertFalse(AppUpdateDownloader.isRejectedProbeContentType("application/octet-stream", 1024L))
            assertFalse(AppUpdateDownloader.validateProbeTotalBytes(AppUpdateDownloader.MAX_APK_BYTES + 1L, 0L))
            assertFalse(AppUpdateDownloader.validateProbeTotalBytes(999L, 1024L))
            assertTrue(AppUpdateDownloader.validateProbeTotalBytes(1024L, 1024L))

            // Hard MAX_APK_BYTES ceiling rejects oversized release before allocating disk space
            val oversizedDir = tmp.newFolder("updates_oversized")
            val hugeInfo = AppUpdate.ReleaseInfo(
                tagName = "v9.9.9",
                apkUrl = "$base/good.apk",
                apkName = "huge.apk",
                apkSizeBytes = AppUpdateDownloader.MAX_APK_BYTES + 10_000L,
                sha256Url = null,
                htmlUrl = "",
                notes = "",
            )
            val oversizedRes = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = oversizedDir,
                info = hugeInfo,
                candidateSources = listOf(AppUpdateDownloader.DownloadSource("s", "s", "$base/good.apk")),
                client = OkHttpClient.Builder().build(),
                onProgress = {},
            )
            assertTrue(oversizedRes.isFailure)
            assertTrue(oversizedRes.exceptionOrNull() is SecurityException)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    // ============ 3. Early-Return Probe Racing (Does NOT Wait for Blackholed Source!) ============

    @Test
    fun probeAndRankSourcesReturnsEarlyWithoutWaitingForBlackholedSource() = runBlocking {
        val realApk = ByteArray(128 * 1024) { (it % 251).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/blackhole.apk") { ex ->
            try {
                Thread.sleep(6_000)
            } catch (_: InterruptedException) {
            }
            runCatching { ex.close() }
        }
        server.createContext("/fast.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.responseHeaders.add("Content-Range", "bytes 0-65535/${realApk.size}")
            ex.sendResponseHeaders(206, 65536L)
            ex.responseBody.use { it.write(realApk, 0, 65536) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val t0 = System.currentTimeMillis()
            val ranked = AppUpdateDownloader.probeAndRankSources(
                sources = listOf(
                    AppUpdateDownloader.DownloadSource("blackhole", "黑洞直连", "$base/blackhole.apk"),
                    AppUpdateDownloader.DownloadSource("fast", "极速镜像", "$base/fast.apk"),
                ),
                client = OkHttpClient.Builder().build(),
                fallbackTotalBytes = realApk.size.toLong(),
                probeTimeoutMs = 5_000L,
                graceWindowMs = 300L,
            )
            val elapsedMs = System.currentTimeMillis() - t0
            assertEquals(2, ranked.size)
            assertEquals("fast", ranked[0].source.id)
            assertTrue(ranked[0].probeSucceeded)
            assertEquals("blackhole", ranked[1].source.id)
            assertFalse(ranked[1].probeSucceeded)
            assertTrue("Early-return racing should finish well under 2.5s, took ${elapsedMs}ms", elapsedMs < 2_500L)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    // ============ 4. Mirror-Fallback Release HTML / Atom Parsers (#406 #3) ============

    @Test
    fun mirrorFallbackParsesReleaseTagAtomAndExpandedAssetsHtml() {
        assertEquals(
            "v1.4.0",
            AppUpdate.parseReleaseTagFromUrlOrHtml(
                finalUrl = "https://gh-proxy.com/https://github.com/adgry/MaLingAgent/releases/tag/v1.4.0",
                locationHeader = null,
                htmlBody = null,
            ),
        )
        assertEquals(
            "v1.4.1-beta.2",
            AppUpdate.parseReleaseTagFromUrlOrHtml(
                finalUrl = null,
                locationHeader = "/adgry/MaLingAgent/releases/tag/v1.4.1-beta.2",
                htmlBody = null,
            ),
        )
        assertNull(AppUpdate.parseReleaseTagFromUrlOrHtml("https://example.com/nope", null, "<html></html>"))

        val atomXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <link rel="alternate" type="text/html" href="https://github.com/adgry/MaLingAgent/releases/tag/v1.5.0"/>
                <content type="html">&lt;p&gt;支持离线 Office 阅读器 &amp;amp; 极速更新&lt;/p&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        val atomParsed = AppUpdate.parseReleasesAtomLatest(atomXml)
        assertNotNull(atomParsed)
        assertEquals("v1.5.0", atomParsed!!.first)
        assertTrue(atomParsed.second.contains("支持离线 Office 阅读器"))

        val expandedHtml = """
            <ul>
              <li><a href="/adgry/MaLingAgent/releases/download/v1.5.0/MaLingAgent-v1.5.0-universal.apk">universal</a></li>
              <li><a href="/adgry/MaLingAgent/releases/download/v1.5.0/MaLingAgent-v1.5.0-arm64-v8a.apk">arm64</a></li>
              <li><a href="/adgry/MaLingAgent/releases/download/v1.5.0/MaLingAgent-v1.5.0-arm64-v8a.apk.sha256">sha256</a></li>
            </ul>
        """.trimIndent()
        val release = AppUpdate.parseExpandedAssetsRelease(
            html = expandedHtml,
            owner = "adgry",
            repo = "MaLingAgent",
            tagName = "v1.5.0",
            notes = atomParsed.second,
        )
        assertEquals("v1.5.0", release.tagName)
        assertEquals("MaLingAgent-v1.5.0-arm64-v8a.apk", release.apkName)
        assertEquals(
            "https://github.com/adgry/MaLingAgent/releases/download/v1.5.0/MaLingAgent-v1.5.0-arm64-v8a.apk",
            release.apkUrl,
        )
        assertEquals(
            "https://github.com/adgry/MaLingAgent/releases/download/v1.5.0/MaLingAgent-v1.5.0-arm64-v8a.apk.sha256",
            release.sha256Url,
        )
    }

    // ============ 5. EMA Smoothed Speed, ETA & SourceProbeStat Reporting (#406 #3) ============

    @Test
    fun emaSmoothedSpeedAndEtaCalculatesStableRemainingSecondsAndEmitsProbeStats() = runBlocking {
        // Pure EMA math checks
        val (ema1, eta1) = AppUpdateDownloader.computeSmoothedSpeedAndEta(
            previousEmaBytesPerSec = 0.0,
            instantBytesPerSec = 1_000_000L,
            downloadedBytes = 2_000_000L,
            totalBytes = 10_000_000L,
        )
        assertEquals(1_000_000.0, ema1, 0.01)
        assertEquals(8L, eta1)

        // Sudden spike is smoothed by alpha=0.3 -> 0.3*2M + 0.7*1M = 1.3M -> ceil(8M / 1.3M) = 7s
        val (ema2, eta2) = AppUpdateDownloader.computeSmoothedSpeedAndEta(
            previousEmaBytesPerSec = ema1,
            instantBytesPerSec = 2_000_000L,
            downloadedBytes = 2_000_000L,
            totalBytes = 10_000_000L,
        )
        assertEquals(1_300_000.0, ema2, 0.01)
        assertEquals(7L, eta2)

        // Unknown total or zero speed returns -1L; completed returns 0L
        assertEquals(-1L, AppUpdateDownloader.computeSmoothedSpeedAndEta(0.0, 0L, 0L, 1000L).second)
        assertEquals(-1L, AppUpdateDownloader.computeSmoothedSpeedAndEta(1000.0, 1000L, 0L, 0L).second)
        assertEquals(0L, AppUpdateDownloader.computeSmoothedSpeedAndEta(1000.0, 1000L, 1000L, 1000L).second)

        // Verify DownloadProgress carries probeStats end-to-end
        val payload = ByteArray(128 * 1024) { ((it * 11) % 251).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/app.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val updatesDir = tmp.newFolder("updates_stats")
            val url = "http://127.0.0.1:${server.address.port}/app.apk"
            val info = AppUpdate.ReleaseInfo("v1.6.0", url, "app.apk", payload.size.toLong(), null, "", "")
            val events = Collections.synchronizedList(mutableListOf<AppUpdate.DownloadProgress>())
            val res = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(
                    AppUpdateDownloader.DownloadSource("s1", "高速线路1", url),
                    AppUpdateDownloader.DownloadSource("s2", "高速线路2", url),
                ),
                client = OkHttpClient.Builder().build(),
                onProgress = { events.add(it) },
            )
            assertTrue("Download should succeed: $res", res.isSuccess)
            val done = events.last()
            assertEquals(100, done.percent)
            assertEquals(0L, done.etaSeconds)
            assertEquals(2, done.probeStats.size)
            assertTrue(done.probeStats.any { it.ok && it.bytesPerSec > 0L && it.ttfbMs >= 0L })
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    // ============ 6. Wave 28 (#423 P1 #1): Tag-only mirror does not preempt sibling with APK ============

    @Test
    fun checkLatestViaMirrorsDoesNotLetTagOnlyMirrorPreemptSiblingWithApkUrl() = runBlocking {
        val apkMirrorUrl = "https://github.com/adgry/MaLingAgent/releases/download/v2.0.0/MaLingAgent-v2.0.0-arm64.apk"
        val res = AppUpdate.checkLatestViaMirrors(
            mirrorPrefixes = listOf("https://mirror-tag-only.example/", "https://mirror-full.example/"),
            owner = "adgry",
            repo = "MaLingAgent",
            currentVersion = "1.3.0",
            client = OkHttpClient.Builder().build(),
            mirrorFetcher = { prefix ->
                if (prefix.contains("mirror-tag-only")) {
                    delay(10)
                    AppUpdate.ReleaseInfo("v2.0.0", null, null, 0L, null, "https://github.com/adgry/MaLingAgent/releases/tag/v2.0.0", "notes")
                } else {
                    delay(80)
                    AppUpdate.ReleaseInfo("v2.0.0", apkMirrorUrl, "MaLingAgent-v2.0.0-arm64.apk", 0L, "$apkMirrorUrl.sha256", "https://github.com/adgry/MaLingAgent/releases/tag/v2.0.0", "notes")
                }
            },
        )
        assertTrue("Expected Available, got: $res", res is AppUpdate.CheckResult.Available)
        val avail = res as AppUpdate.CheckResult.Available
        assertEquals("v2.0.0", avail.info.tagName)
        assertEquals(apkMirrorUrl, avail.info.apkUrl)

        // When ALL mirrors return tag-only, still falls back to tag-only ReleaseInfo cleanly
        val fallbackOnly = AppUpdate.checkLatestViaMirrors(
            mirrorPrefixes = listOf("https://m1.example/", "https://m2.example/"),
            owner = "adgry",
            repo = "MaLingAgent",
            currentVersion = "1.3.0",
            client = OkHttpClient.Builder().build(),
            mirrorFetcher = {
                AppUpdate.ReleaseInfo("v2.0.0", null, null, 0L, null, "https://github.com/adgry/MaLingAgent/releases/tag/v2.0.0", "tag-only")
            },
        )
        assertTrue(fallbackOnly is AppUpdate.CheckResult.Available)
        assertNull((fallbackOnly as AppUpdate.CheckResult.Available).info.apkUrl)
    }

    // ============ 7. Wave 28 (#423 P1 #2): Grace-cancelled unprobed mirror stays eligible for chunked failover ============

    @Test
    fun graceCancelledUnprobedMirrorRemainsEligibleForChunkedTailFailover() = runBlocking {
        val payload = ByteArray(256 * 1024) { ((it * 29 + 3) % 251).toByte() }
        val chunkSize = 64L * 1024L
        val fastServeCount = AtomicInteger(0)
        val slowProbeDelayed = AtomicBoolean(false)
        val slowChunkStarts = Collections.synchronizedList(mutableListOf<Long>())

        fun parseRangeStartEnd(header: String?): Pair<Long, Long>? {
            if (header == null || !header.startsWith("bytes=")) return null
            val parts = header.removePrefix("bytes=").split("-")
            if (parts.size != 2) return null
            val s = parts[0].toLongOrNull() ?: return null
            val e = parts[1].toLongOrNull() ?: (payload.size - 1L)
            return s to minOf(e, payload.size - 1L)
        }

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/fast.apk") { ex ->
            val range = parseRangeStartEnd(ex.requestHeaders.getFirst("Range"))
            if (range != null) {
                val (s, e) = range
                // Allow initial probe (0..65535) and first chunk, then fail chunks starting >= 64 KiB
                if (s >= chunkSize && fastServeCount.incrementAndGet() >= 1) {
                    ex.sendResponseHeaders(500, -1)
                    ex.close()
                } else {
                    val len = (e - s + 1L).toInt()
                    ex.responseHeaders.add("Content-Type", "application/octet-stream")
                    ex.responseHeaders.add("Content-Range", "bytes $s-$e/${payload.size}")
                    ex.sendResponseHeaders(206, len.toLong())
                    ex.responseBody.use { it.write(payload, s.toInt(), len) }
                }
            } else {
                ex.sendResponseHeaders(500, -1)
                ex.close()
            }
        }
        server.createContext("/slow-tail.apk") { ex ->
            val range = parseRangeStartEnd(ex.requestHeaders.getFirst("Range"))
            if (range != null && range.first == 0L && slowProbeDelayed.compareAndSet(false, true)) {
                // Stall first probe past grace window so it becomes unprobed=true
                try {
                    Thread.sleep(2_000)
                } catch (_: InterruptedException) {
                }
                runCatching { ex.close() }
                return@createContext
            }
            if (range != null) {
                val (s, e) = range
                slowChunkStarts.add(s)
                val len = (e - s + 1L).toInt()
                ex.responseHeaders.add("Content-Type", "application/octet-stream")
                ex.responseHeaders.add("Content-Range", "bytes $s-$e/${payload.size}")
                ex.sendResponseHeaders(206, len.toLong())
                ex.responseBody.use { it.write(payload, s.toInt(), len) }
            } else {
                ex.sendResponseHeaders(500, -1)
                ex.close()
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val fastSrc = AppUpdateDownloader.DownloadSource("fast", "快源", "$base/fast.apk")
            val slowSrc = AppUpdateDownloader.DownloadSource("slow", "尾备源", "$base/slow-tail.apk")

            // Direct probe check: slowSrc gets unprobed=true when grace-cancelled
            val ranked = AppUpdateDownloader.probeAndRankSources(
                sources = listOf(fastSrc, slowSrc),
                client = OkHttpClient.Builder().build(),
                fallbackTotalBytes = payload.size.toLong(),
                probeTimeoutMs = 3_000L,
                graceWindowMs = 200L,
            )
            assertEquals("fast", ranked[0].source.id)
            assertTrue(ranked[0].probeSucceeded)
            assertEquals("slow", ranked[1].source.id)
            assertTrue("Grace-cancelled mirror must be marked unprobed=true", ranked[1].unprobed)

            // End-to-end chunked failover preserves chunk 0 and lets unprobed slowSrc finish remaining chunks via Range
            slowProbeDelayed.set(false)
            slowChunkStarts.clear()
            fastServeCount.set(0)
            val updatesDir = tmp.newFolder("updates_tail_failover")
            val info = AppUpdate.ReleaseInfo("v2.0.1", "$base/fast.apk", "tail.apk", payload.size.toLong(), null, "", "")
            val res = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(fastSrc, slowSrc),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 1,
                maxConsecutiveChunkFailures = 1,
                probeTimeoutMs = 3_000L,
                onProgress = {},
            )
            assertTrue("Chunked tail failover should succeed: $res", res.isSuccess)
            assertArrayEquals(payload, res.getOrThrow().readBytes())
            assertTrue("Unprobed tail mirror should serve remaining chunks", slowChunkStarts.isNotEmpty())
            assertTrue(
                "Chunk 0 already completed by fastSrc must NOT be re-downloaded by slowSrc: $slowChunkStarts",
                slowChunkStarts.all { it >= chunkSize },
            )
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    // ============ 8. Wave 28 (#423 P1 #3): Reject json/plain/xml & tiny < 1024B when expectedSize == 0 ============

    @Test
    fun probeRejectsJsonPlainTextAndTinyResponsesWhenExpectedSizeIsZero() = runBlocking {
        assertTrue(AppUpdateDownloader.isRejectedProbeContentType("application/json; charset=utf-8", 0L))
        assertTrue(AppUpdateDownloader.isRejectedProbeContentType("text/plain", 0L))
        assertTrue(AppUpdateDownloader.isRejectedProbeContentType("application/xml", 0L))
        assertTrue(AppUpdateDownloader.isRejectedProbeContentType("text/html", 0L))
        assertFalse(AppUpdateDownloader.isRejectedProbeContentType("application/octet-stream", 0L))
        assertFalse(AppUpdateDownloader.validateProbeTotalBytes(512L, 0L))
        assertTrue(AppUpdateDownloader.validateProbeTotalBytes(4096L, 0L))

        val jsonErr = """{"error":"rate limited"}""".toByteArray(Charsets.UTF_8)
        val plainErr = "forbidden".toByteArray(Charsets.UTF_8)
        val tinyBin = ByteArray(256) { 1 }
        val validBin = ByteArray(4096) { (it % 251).toByte() }

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/json.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, jsonErr.size.toLong())
            ex.responseBody.use { it.write(jsonErr) }
        }
        server.createContext("/plain.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            ex.sendResponseHeaders(200, plainErr.size.toLong())
            ex.responseBody.use { it.write(plainErr) }
        }
        server.createContext("/tiny.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, tinyBin.size.toLong())
            ex.responseBody.use { it.write(tinyBin) }
        }
        server.createContext("/valid.apk") { ex ->
            Thread.sleep(30)
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, validBin.size.toLong())
            ex.responseBody.use { it.write(validBin) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val ranked = AppUpdateDownloader.probeAndRankSources(
                sources = listOf(
                    AppUpdateDownloader.DownloadSource("json", "JSON错", "$base/json.apk"),
                    AppUpdateDownloader.DownloadSource("plain", "文本错", "$base/plain.apk"),
                    AppUpdateDownloader.DownloadSource("tiny", "极小错", "$base/tiny.apk"),
                    AppUpdateDownloader.DownloadSource("valid", "正常包", "$base/valid.apk"),
                ),
                client = OkHttpClient.Builder().build(),
                fallbackTotalBytes = 0L,
                probeTimeoutMs = 3_000L,
            )
            assertEquals("valid", ranked[0].source.id)
            assertTrue(ranked[0].probeSucceeded)
            assertFalse(ranked.first { it.source.id == "json" }.probeSucceeded)
            assertFalse(ranked.first { it.source.id == "plain" }.probeSucceeded)
            assertFalse(ranked.first { it.source.id == "tiny" }.probeSucceeded)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
