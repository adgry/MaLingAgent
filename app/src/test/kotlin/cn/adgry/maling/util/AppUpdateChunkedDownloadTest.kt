package cn.adgry.maling.util

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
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
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AppUpdateChunkedDownloadTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun probeAndRankSourcesPrefersFasterSourceOverSlowPrimary() = runBlocking {
        val payload = ByteArray(256 * 1024) { ((it * 13) % 251).toByte() }
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/slow.apk") { exchange ->
            Thread.sleep(400)
            serveRangeOrFull(exchange, payload)
        }
        server.createContext("/fast.apk") { exchange ->
            Thread.sleep(10)
            serveRangeOrFull(exchange, payload)
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val slowSource = AppUpdateDownloader.DownloadSource(
                id = "slow",
                label = "慢速主源",
                apkUrl = "$base/slow.apk",
            )
            val fastSource = AppUpdateDownloader.DownloadSource(
                id = "fast",
                label = "高速镜像",
                apkUrl = "$base/fast.apk",
            )
            val ranked = AppUpdateDownloader.probeAndRankSources(
                sources = listOf(slowSource, fastSource),
                client = OkHttpClient.Builder().build(),
                probeTimeoutMs = 5000L,
            )
            assertEquals(2, ranked.size)
            assertEquals("fast", ranked[0].source.id)
            assertTrue(ranked[0].probeSucceeded)
            assertTrue(ranked[0].supportsRange)
            assertEquals(payload.size.toLong(), ranked[0].totalBytes)
            assertEquals("slow", ranked[1].source.id)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun chunkedParallelDownloadDownloadsAllChunksAndVerifiesSha256() = runBlocking {
        val payload = ByteArray(1_200 * 1024) { ((it * 31 + 7) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val activeRangeReqs = AtomicInteger(0)
        val maxConcurrentReqs = AtomicInteger(0)
        val rangeReqCount = AtomicInteger(0)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/app.apk") { exchange ->
            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            if (rangeHeader != null && !rangeHeader.startsWith("bytes=0-65535")) {
                rangeReqCount.incrementAndGet()
                val current = activeRangeReqs.incrementAndGet()
                maxConcurrentReqs.accumulateAndGet(current, ::maxOf)
                try {
                    Thread.sleep(60)
                    serveRangeOrFull(exchange, payload)
                } finally {
                    activeRangeReqs.decrementAndGet()
                }
            } else {
                serveRangeOrFull(exchange, payload)
            }
        }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_chunk_ok").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/app.apk",
                apkName = "MaLingAgent-v1.2.0-arm64.apk",
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "https://github.com/adgry/MaLingAgent/releases/tag/v1.2.0",
                notes = "",
            )
            val source = AppUpdateDownloader.DownloadSource(
                id = "local",
                label = "本地高速源",
                apkUrl = "$base/app.apk",
                sha256Url = "$base/app.apk.sha256",
            )
            val progressList = Collections.synchronizedList(mutableListOf<AppUpdate.DownloadProgress>())
            val result = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = 256L * 1024L,
                concurrency = 4,
                onProgress = { progressList.add(it) },
            )
            assertTrue("Chunked download failed: ${result.exceptionOrNull()}", result.isSuccess)
            val file = result.getOrNull()!!
            assertTrue(file.isFile)
            assertArrayEquals(payload, file.readBytes())
            assertTrue("Expected 4-way concurrent Range requests, got max=${maxConcurrentReqs.get()}", maxConcurrentReqs.get() >= 2)
            assertTrue("Expected 5 chunk requests (1.2MB / 256KiB), got ${rangeReqCount.get()}", rangeReqCount.get() >= 5)
            assertTrue(progressList.any { it.concurrency == 4 })
            assertEquals(100, progressList.lastOrNull()?.percent)
            assertFalse(File(updatesDir, "${file.name}.part").exists())
            assertFalse(File(updatesDir, "${file.name}.meta.json").exists())
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun resumeSkipsAlreadyCompletedChunksAfterCancellation() = runBlocking {
        val chunkSize = 256L * 1024L
        val payload = ByteArray(1_200 * 1024) { ((it * 19 + 3) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val requestedChunkRanges = Collections.synchronizedList(mutableListOf<String>())
        val allowTailChunks = CountDownLatch(1)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/app.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range != "bytes=0-65535") {
                requestedChunkRanges.add(range)
                val start = parseRangeStart(range)
                if (start != null && start >= chunkSize * 2L) {
                    allowTailChunks.await(10, TimeUnit.SECONDS)
                }
            }
            runCatching { serveRangeOrFull(exchange, payload) }
        }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_chunk_resume").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/app.apk",
                apkName = "MaLingAgent-v1.2.0-arm64.apk",
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val source = AppUpdateDownloader.DownloadSource("s1", "源1", "$base/app.apk", "$base/app.apk.sha256")
            val partFile = File(updatesDir, "MaLingAgent-v1.2.0-arm64.apk.part")
            val metaFile = File(updatesDir, "MaLingAgent-v1.2.0-arm64.apk.meta.json")

            val job1 = launch(Dispatchers.IO) {
                AppUpdateDownloader.downloadApkWithSources(
                    updatesDir = updatesDir,
                    info = info,
                    candidateSources = listOf(source),
                    client = OkHttpClient.Builder().build(),
                    chunkSize = chunkSize,
                    concurrency = 4,
                    onProgress = {},
                )
            }

            // Wait until chunks 0 and 1 are persisted into .meta.json
            val deadline = System.currentTimeMillis() + 5_000L
            var savedMeta: AppUpdateDownloader.ChunkMeta? = null
            while (System.currentTimeMillis() < deadline) {
                if (metaFile.isFile) {
                    val parsed = runCatching {
                        json.decodeFromString(AppUpdateDownloader.ChunkMeta.serializer(), metaFile.readText())
                    }.getOrNull()
                    if (parsed != null && parsed.completedChunks.containsAll(listOf(0, 1))) {
                        savedMeta = parsed
                        break
                    }
                }
                Thread.sleep(30)
            }
            assertNotNull("Expected chunks 0 and 1 to be persisted in meta.json", savedMeta)

            job1.cancel()
            job1.join()

            assertTrue(".part must be preserved after cancellation", partFile.isFile)
            assertTrue(".meta.json must be preserved after cancellation", metaFile.isFile)

            requestedChunkRanges.clear()
            allowTailChunks.countDown()

            val res2 = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue("Resume download failed: ${res2.exceptionOrNull()}", res2.isSuccess)
            val outFile = res2.getOrNull()!!
            assertArrayEquals(payload, outFile.readBytes())

            // Chunks 0 and 1 must NOT be re-requested on resume
            val chunk0Range = "bytes=0-${chunkSize - 1}"
            val chunk1Range = "bytes=$chunkSize-${chunkSize * 2 - 1}"
            assertFalse("Chunk 0 should not be re-requested: $requestedChunkRanges", chunk0Range in requestedChunkRanges)
            assertFalse("Chunk 1 should not be re-requested: $requestedChunkRanges", chunk1Range in requestedChunkRanges)
            assertTrue("Remaining chunks should be requested", requestedChunkRanges.isNotEmpty())
        } finally {
            allowTailChunks.countDown()
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun lowSpeedCircuitBreakerSwitchesToFasterSourceWithoutLosingChunks() = runBlocking {
        val chunkSize = 256L * 1024L
        val payload = ByteArray(1_200 * 1024) { ((it * 29 + 11) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val fastRequestedRanges = Collections.synchronizedList(mutableListOf<String>())

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/slow.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range == "bytes=0-65535" || range == "bytes=0-${chunkSize - 1}") {
                serveRangeOrFull(exchange, payload)
            } else {
                // Trickle slowly (~5 KB/s) so lowSpeedWindowMs=600L & minSpeedBytesPerSec=500_000L trips reliably
                runCatching {
                    val (start, end) = parseRangeBounds(range, payload.size.toLong())
                    val totalLen = end - start + 1
                    exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
                    exchange.sendResponseHeaders(206, totalLen)
                    var offset = start.toInt()
                    val endIdx = end.toInt()
                    while (offset <= endIdx) {
                        val step = minOf(1024, endIdx - offset + 1)
                        exchange.responseBody.write(payload, offset, step)
                        exchange.responseBody.flush()
                        offset += step
                        Thread.sleep(200)
                    }
                    exchange.responseBody.close()
                }
            }
        }
        server.createContext("/fast.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range == "bytes=0-65535") {
                // Slight probe delay so /slow wins probe initially, then /slow degrades on chunks 1..4
                Thread.sleep(40)
            } else {
                fastRequestedRanges.add(range)
            }
            serveRangeOrFull(exchange, payload)
        }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_failover_test").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/slow.apk",
                apkName = "MaLingAgent-v1.2.0-arm64.apk",
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val sources = listOf(
                AppUpdateDownloader.DownloadSource("slow", "慢源1", "$base/slow.apk", "$base/app.apk.sha256"),
                AppUpdateDownloader.DownloadSource("fast", "快源2", "$base/fast.apk", "$base/app.apk.sha256"),
            )
            val seenLabels = Collections.synchronizedSet(mutableSetOf<String>())
            val result = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = sources,
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                lowSpeedWindowMs = 600L,
                minSpeedBytesPerSec = 500_000L,
                onProgress = { seenLabels.add(it.sourceLabel) },
            )
            assertTrue("Failover download failed: ${result.exceptionOrNull()}", result.isSuccess)
            val outFile = result.getOrNull()!!
            assertArrayEquals(payload, outFile.readBytes())
            assertTrue("Expected switch to fast source '快源2', saw: $seenLabels", "快源2" in seenLabels)
            assertFalse("Already completed chunk 0 must not be re-requested on fast source", "bytes=0-${chunkSize - 1}" in fastRequestedRanges)
            assertTrue("Fast source must download remaining chunks", fastRequestedRanges.isNotEmpty())
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun nonRangeServerFallsBackToSingleStreamDownload() = runBlocking {
        val payload = ByteArray(600 * 1024) { ((it * 17 + 5) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/norange.apk") { exchange ->
            // Ignore Range header and return full 200 OK
            runCatching {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        server.createContext("/norange.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_norange_test").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/norange.apk",
                apkName = "MaLingAgent-v1.2.0-arm64.apk",
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/norange.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val source = AppUpdateDownloader.DownloadSource("norange", "单流源", "$base/norange.apk", "$base/norange.apk.sha256")
            val progressList = Collections.synchronizedList(mutableListOf<AppUpdate.DownloadProgress>())
            val result = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = 256L * 1024L,
                concurrency = 4,
                onProgress = { progressList.add(it) },
            )
            assertTrue("Non-range fallback failed: ${result.exceptionOrNull()}", result.isSuccess)
            val file = result.getOrNull()!!
            assertArrayEquals(payload, file.readBytes())
            assertTrue(progressList.any { it.concurrency == 1 })
            assertEquals(100, progressList.lastOrNull()?.percent)
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun staleResumeCacheResetsWhenTagOrSizeChanges() = runBlocking {
        val chunkSize = 256L * 1024L
        val payload = ByteArray(700 * 1024) { ((it * 23 + 9) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val requestedRanges = Collections.synchronizedList(mutableListOf<String>())

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/app.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range != "bytes=0-65535") requestedRanges.add(range)
            serveRangeOrFull(exchange, payload)
        }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_stale_cache_test").toFile()
        val updatesDir = File(tmpDir, "updates").apply { mkdirs() }
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val safeName = "MaLingAgent-v1.2.0-arm64.apk"
            val partFile = File(updatesDir, "$safeName.part")
            val metaFile = File(updatesDir, "$safeName.meta.json")
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/app.apk",
                apkName = safeName,
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val source = AppUpdateDownloader.DownloadSource("s1", "本地源", "$base/app.apk", "$base/app.apk.sha256")

            // Case 1: Stale tagName in meta.json
            partFile.writeBytes(ByteArray(payload.size) { 0x7F })
            metaFile.writeText(
                json.encodeToString(
                    AppUpdateDownloader.ChunkMeta.serializer(),
                    AppUpdateDownloader.ChunkMeta(
                        tagName = "v1.0.0",
                        apkName = safeName,
                        totalBytes = payload.size.toLong(),
                        chunkSize = chunkSize,
                        completedChunks = setOf(0, 1),
                    ),
                ),
            )
            val res1 = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue("Stale-tag reset download failed: ${res1.exceptionOrNull()}", res1.isSuccess)
            assertArrayEquals(payload, res1.getOrNull()!!.readBytes())
            assertTrue("Chunk 0 must be re-downloaded when tagName changed", "bytes=0-${chunkSize - 1}" in requestedRanges)

            // Case 2: Matching tagName, mismatched totalBytes
            res1.getOrNull()!!.delete()
            requestedRanges.clear()
            partFile.writeBytes(ByteArray(payload.size - 10) { 0x55 })
            metaFile.writeText(
                json.encodeToString(
                    AppUpdateDownloader.ChunkMeta.serializer(),
                    AppUpdateDownloader.ChunkMeta(
                        tagName = "v1.2.0",
                        apkName = safeName,
                        totalBytes = payload.size.toLong() - 10L,
                        chunkSize = chunkSize,
                        completedChunks = setOf(0, 1),
                    ),
                ),
            )
            val res2 = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue("Stale-size reset download failed: ${res2.exceptionOrNull()}", res2.isSuccess)
            assertArrayEquals(payload, res2.getOrNull()!!.readBytes())
            assertTrue("Chunk 0 must be re-downloaded when totalBytes changed", "bytes=0-${chunkSize - 1}" in requestedRanges)
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun validateProxyUrlAndMirrorPrefix() = runTest {
        assertNull(AppUpdate.validateProxyUrl("").getOrThrow())
        assertNull(AppUpdate.validateProxyUrl("   ").getOrThrow())

        val httpProxy = AppUpdate.validateProxyUrl("http://127.0.0.1:7890").getOrThrow()!!
        assertEquals(Proxy.Type.HTTP, httpProxy.type())
        val httpAddr = httpProxy.address() as InetSocketAddress
        assertEquals("127.0.0.1", httpAddr.hostString)
        assertEquals(7890, httpAddr.port)

        val socksProxy = AppUpdate.validateProxyUrl("socks5://127.0.0.1:1080").getOrThrow()!!
        assertEquals(Proxy.Type.SOCKS, socksProxy.type())
        val socksAddr = socksProxy.address() as InetSocketAddress
        assertEquals("127.0.0.1", socksAddr.hostString)
        assertEquals(1080, socksAddr.port)

        assertTrue(AppUpdate.validateProxyUrl("https://127.0.0.1:7890").isFailure)
        assertTrue(AppUpdate.validateProxyUrl("socks4://127.0.0.1:1080").isFailure)
        assertTrue(AppUpdate.validateProxyUrl("127.0.0.1:7890").isFailure)
        assertTrue(AppUpdate.validateProxyUrl("http://127.0.0.1").isFailure)
        assertTrue(AppUpdate.validateProxyUrl("http://127.0.0.1:0").isFailure)
        assertTrue(AppUpdate.validateProxyUrl("http://127.0.0.1:65536").isFailure)
        assertTrue(AppUpdate.validateProxyUrl("http://:7890").isFailure)

        assertNull(AppUpdate.validateMirrorPrefix("").getOrThrow())
        assertEquals("https://gh-proxy.com/", AppUpdate.validateMirrorPrefix("https://gh-proxy.com").getOrThrow())
        assertEquals("https://mirror.example/gh/", AppUpdate.validateMirrorPrefix("https://mirror.example/gh///").getOrThrow())
        assertTrue(AppUpdate.validateMirrorPrefix("http://mirror.example/").isFailure)
        assertTrue(AppUpdate.validateMirrorPrefix("https://").isFailure)
        assertTrue(AppUpdate.validateMirrorPrefix("not-a-url").isFailure)

        val options = AppUpdate.availableSourceOptions("https://custom.mirror.example")
        assertTrue(options.any { it.modeKey == "auto" })
        assertTrue(options.any { it.modeKey == "direct" })
        assertTrue(options.any { it.modeKey == "https://custom.mirror.example/" })
        assertTrue(options.any { it.modeKey == "https://gh-proxy.org/" })

        val badCheck = AppUpdate.checkLatest(
            currentVersion = "1.0.0",
            config = AppUpdate.UpdateConfig(proxyUrl = "invalid://bad"),
        )
        assertTrue(badCheck is AppUpdate.CheckResult.Error)
    }

    @Test
    fun chunkedDownloadDeletesPartAndMetaWhenSha256Fails() = runBlocking {
        val payload = ByteArray(700 * 1024) { ((it * 11 + 2) % 251).toByte() }
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/app.apk") { exchange -> serveRangeOrFull(exchange, payload) }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "${"f".repeat(64)}  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_chunk_bad_sha").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val safeName = "MaLingAgent-v1.2.0-arm64.apk"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/app.apk",
                apkName = safeName,
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val source = AppUpdateDownloader.DownloadSource("s1", "源1", "$base/app.apk", "$base/app.apk.sha256")
            val result = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = 256L * 1024L,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is SecurityException)
            assertFalse(File(updatesDir, safeName).exists())
            assertFalse(File(updatesDir, "$safeName.part").exists())
            assertFalse(File(updatesDir, "$safeName.meta.json").exists())
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun chunkedDownloadFallsBackToSingleStreamWhenChunkReturns200() = runBlocking {
        val payload = ByteArray(700 * 1024) { ((it * 13 + 5) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/quirky.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            if (range == "bytes=0-65535") {
                serveRangeOrFull(exchange, payload)
            } else {
                // Unexpectedly ignore Range on actual chunk requests and return 200 OK
                runCatching {
                    exchange.sendResponseHeaders(200, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                }
            }
        }
        server.createContext("/quirky.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_chunk_200_fallback").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/quirky.apk",
                apkName = "MaLingAgent-v1.2.0-arm64.apk",
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/quirky.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val source = AppUpdateDownloader.DownloadSource("q", "回退源", "$base/quirky.apk", "$base/quirky.apk.sha256")
            val result = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = 256L * 1024L,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue("Expected fallback to single-stream to succeed, got: ${result.exceptionOrNull()}", result.isSuccess)
            assertArrayEquals(payload, result.getOrNull()!!.readBytes())
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun staleOldReleaseFilesOver24HoursAreCleanedWhileActiveCachePreserved() = runBlocking {
        val chunkSize = 256L * 1024L
        val payload = ByteArray(600 * 1024) { ((it * 5 + 1) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/app.apk") { exchange -> serveRangeOrFull(exchange, payload) }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_stale_cleanup").toFile()
        val updatesDir = File(tmpDir, "updates").apply { mkdirs() }
        try {
            val staleOtherPart = File(updatesDir, "MaLingAgent-v1.0.0-arm64.apk.part").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val staleOtherMeta = File(updatesDir, "MaLingAgent-v1.0.0-arm64.apk.meta.json").apply { writeText("{}") }
            val oldTime = System.currentTimeMillis() - 25L * 60L * 60_000L
            staleOtherPart.setLastModified(oldTime)
            staleOtherMeta.setLastModified(oldTime)

            val recentOtherPart = File(updatesDir, "MaLingAgent-v1.1.0-arm64.apk.part").apply { writeBytes(byteArrayOf(4, 5, 6)) }

            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/app.apk",
                apkName = "MaLingAgent-v1.2.0-arm64.apk",
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val source = AppUpdateDownloader.DownloadSource("s1", "源1", "$base/app.apk", "$base/app.apk.sha256")
            val result = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue(result.isSuccess)
            assertFalse("Stale >24h .part from other release should be cleaned", staleOtherPart.exists())
            assertFalse("Stale >24h .meta.json from other release should be cleaned", staleOtherMeta.exists())
            assertTrue("Recent .part from other release (<24h) should not be deleted prematurely", recentOtherPart.exists())
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    private fun serveRangeOrFull(exchange: HttpExchange, payload: ByteArray) {
        val range = exchange.requestHeaders.getFirst("Range")
        if (range != null && range.startsWith("bytes=")) {
            val (start, end) = parseRangeBounds(range, payload.size.toLong())
            val len = (end - start + 1).toInt()
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
            exchange.sendResponseHeaders(206, len.toLong())
            exchange.responseBody.use { it.write(payload, start.toInt(), len) }
        } else {
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
    }

    private fun parseRangeStart(range: String): Long? =
        Regex("""bytes=(\d+)-(\d*)""").matchEntire(range.trim())?.groupValues?.get(1)?.toLongOrNull()

    private fun parseRangeBounds(range: String, totalSize: Long): Pair<Long, Long> {
        val m = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range.trim())
            ?: error("Unsupported Range header: $range")
        val start = m.groupValues[1].toLong()
        val endRaw = m.groupValues[2].toLongOrNull()
        val end = minOf(endRaw ?: (totalSize - 1), totalSize - 1)
        return start to end
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
