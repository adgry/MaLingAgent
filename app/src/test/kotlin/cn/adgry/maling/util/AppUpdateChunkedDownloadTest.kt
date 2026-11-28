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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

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
        val slowProbeDone = CountDownLatch(1)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/slow.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range == "bytes=0-65535" || range == "bytes=0-${chunkSize - 1}") {
                serveRangeOrFull(exchange, payload)
                if (range == "bytes=0-65535") slowProbeDone.countDown()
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
                // Ensure /slow completes probe first so /slow deterministically ranks ahead of /fast initially
                slowProbeDone.await(5, TimeUnit.SECONDS)
                Thread.sleep(80)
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

    @Test
    fun expiredSameReleaseResumeCacheOver24HoursResetsAndRedownloadsAllChunks() = runBlocking {
        val chunkSize = 256L * 1024L
        val payload = ByteArray(700 * 1024) { ((it * 19 + 4) % 251).toByte() }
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

        val tmpDir = Files.createTempDirectory("maling_active_ttl_expiry").toFile()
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
            val source = AppUpdateDownloader.DownloadSource("s1", "源1", "$base/app.apk", "$base/app.apk.sha256")
            val nowMs = System.currentTimeMillis()

            // Case 1: updatedAtMs in meta.json is older than 24h -> must expire and re-download chunk 0 & 1
            partFile.writeBytes(ByteArray(payload.size) { 0x7F })
            metaFile.writeText(
                json.encodeToString(
                    AppUpdateDownloader.ChunkMeta.serializer(),
                    AppUpdateDownloader.ChunkMeta(
                        tagName = "v1.2.0",
                        apkName = safeName,
                        totalBytes = payload.size.toLong(),
                        chunkSize = chunkSize,
                        completedChunks = setOf(0, 1),
                        updatedAtMs = nowMs - 25L * 60L * 60_000L,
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
                nowMs = nowMs,
                onProgress = {},
            )
            assertTrue("Expired updatedAtMs reset failed: ${res1.exceptionOrNull()}", res1.isSuccess)
            assertArrayEquals(payload, res1.getOrNull()!!.readBytes())
            assertTrue("Chunk 0 must be re-downloaded after 24h expiry", "bytes=0-${chunkSize - 1}" in requestedRanges)
            assertTrue("Chunk 1 must be re-downloaded after 24h expiry", "bytes=$chunkSize-${chunkSize * 2 - 1}" in requestedRanges)

            // Case 2: updatedAtMs == 0L falls back to metaFile.lastModified() older than 24h
            res1.getOrNull()!!.delete()
            requestedRanges.clear()
            partFile.writeBytes(ByteArray(payload.size) { 0x33 })
            metaFile.writeText(
                json.encodeToString(
                    AppUpdateDownloader.ChunkMeta.serializer(),
                    AppUpdateDownloader.ChunkMeta(
                        tagName = "v1.2.0",
                        apkName = safeName,
                        totalBytes = payload.size.toLong(),
                        chunkSize = chunkSize,
                        completedChunks = setOf(0),
                        updatedAtMs = 0L,
                    ),
                ),
            )
            metaFile.setLastModified(nowMs - 25L * 60L * 60_000L)
            val res2 = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(source),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                nowMs = nowMs,
                onProgress = {},
            )
            assertTrue("Expired lastModified fallback reset failed: ${res2.exceptionOrNull()}", res2.isSuccess)
            assertArrayEquals(payload, res2.getOrNull()!!.readBytes())
            assertTrue("Chunk 0 must be re-downloaded when metaFile.lastModified >24h", "bytes=0-${chunkSize - 1}" in requestedRanges)
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun rapidCancelWithoutJoinAndImmediateRestartCompletesChunkedDownloadCleanly() = runBlocking {
        val chunkSize = 256L * 1024L
        val payload = ByteArray(1_200 * 1024) { ((it * 37 + 9) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val allowStalled = CountDownLatch(1)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/slow-switch.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            val start = parseRangeStart(range)
            if (range != "bytes=0-65535" && start != null && start >= chunkSize) {
                allowStalled.await(5, TimeUnit.SECONDS)
            }
            runCatching { serveRangeOrFull(exchange, payload) }
        }
        server.createContext("/fast-switch.apk") { exchange ->
            runCatching { serveRangeOrFull(exchange, payload) }
        }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_rapid_switch_test").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val safeName = "MaLingAgent-v1.2.0-arm64.apk"
            val metaFile = File(updatesDir, "$safeName.meta.json")
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/slow-switch.apk",
                apkName = safeName,
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            val slowSrc = AppUpdateDownloader.DownloadSource("s1", "慢源", "$base/slow-switch.apk", "$base/app.apk.sha256")
            val fastSrc = AppUpdateDownloader.DownloadSource("s2", "快源", "$base/fast-switch.apk", "$base/app.apk.sha256")

            val job1 = launch(Dispatchers.IO) {
                AppUpdateDownloader.downloadApkWithSources(
                    updatesDir = updatesDir,
                    info = info,
                    candidateSources = listOf(slowSrc),
                    client = OkHttpClient.Builder().build(),
                    chunkSize = chunkSize,
                    concurrency = 4,
                    onProgress = {},
                )
            }

            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                if (metaFile.isFile) {
                    val saved = runCatching {
                        json.decodeFromString(AppUpdateDownloader.ChunkMeta.serializer(), metaFile.readText())
                    }.getOrNull()
                    if (saved != null && saved.completedChunks.isNotEmpty()) break
                }
                Thread.sleep(20)
            }

            // Cancel WITHOUT waiting for job1.join() — simulate rapid UI source switch!
            job1.cancel()
            val res2 = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info.copy(apkUrl = "$base/fast-switch.apk"),
                candidateSources = listOf(fastSrc),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = {},
            )
            allowStalled.countDown()
            job1.join()

            assertTrue("Restarted chunked download failed: ${res2.exceptionOrNull()}", res2.isSuccess)
            val finalFile = res2.getOrNull()!!
            assertArrayEquals(payload, finalFile.readBytes())
            assertFalse(File(updatesDir, "$safeName.part").exists())
            assertFalse(metaFile.exists())
        } finally {
            allowStalled.countDown()
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun nonRangeTopSourceDoesNotDisableChunkedModeWhenSecondarySourceSupportsRange() = runBlocking {
        val chunkSize = 256L * 1024L
        val payload = ByteArray(1_200 * 1024) { ((it * 41 + 3) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val rangeRequestsOnBackup = AtomicInteger(0)
        val partialChunkRangesOnBackup = Collections.synchronizedList(mutableListOf<String>())
        val tmpDir = Files.createTempDirectory("maling_mixed_range_test").toFile()
        val updatesDir = File(tmpDir, "updates")
        val safeName = "MaLingAgent-v1.2.0-arm64.apk"
        val metaFile = File(updatesDir, "$safeName.meta.json")
        val primaryProbeDone = AtomicReference(CountDownLatch(1))
        val testFinished = AtomicBoolean(false)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/norange-fast.apk") { exchange ->
            // Always return 200 OK (no Range support) and fast response
            runCatching {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
            primaryProbeDone.get().countDown()
        }
        server.createContext("/range-backup.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range == "bytes=0-65535") {
                primaryProbeDone.get().await(5, TimeUnit.SECONDS)
                Thread.sleep(80)
            } else if (range.startsWith("bytes=")) {
                rangeRequestsOnBackup.incrementAndGet()
                partialChunkRangesOnBackup.add(range)
            }
            serveRangeOrFull(exchange, payload)
        }
        server.createContext("/quirky-first.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range == "bytes=0-65535") {
                serveRangeOrFull(exchange, payload)
                primaryProbeDone.get().countDown()
            } else if (range == "bytes=0-${chunkSize - 1}") {
                serveRangeOrFull(exchange, payload)
            } else {
                // Wait deterministically until Worker 0 persists chunk 0 into metaFile before failing chunk >= 1 with 200 OK
                val deadline = System.currentTimeMillis() + 5_000L
                while (!testFinished.get() && System.currentTimeMillis() < deadline) {
                    val saved = if (metaFile.isFile) {
                        runCatching {
                            json.decodeFromString(AppUpdateDownloader.ChunkMeta.serializer(), metaFile.readText())
                        }.getOrNull()
                    } else {
                        null
                    }
                    if (saved != null && 0 in saved.completedChunks) break
                    Thread.sleep(10)
                }
                // Unexpectedly drops Range support on chunk >= 1
                runCatching {
                    exchange.sendResponseHeaders(200, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                }
            }
        }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/norange-fast.apk",
                apkName = safeName,
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            // Case A: Top source returns 200 non-Range while second source supports 206 Range
            val progressA = Collections.synchronizedList(mutableListOf<AppUpdate.DownloadProgress>())
            val resA = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(
                    AppUpdateDownloader.DownloadSource("s1", "无Range快源", "$base/norange-fast.apk", "$base/app.apk.sha256"),
                    AppUpdateDownloader.DownloadSource("s2", "Range源", "$base/range-backup.apk", "$base/app.apk.sha256"),
                ),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = { progressA.add(it) },
            )
            assertTrue("Mixed non-Range + Range download failed: ${resA.exceptionOrNull()}", resA.isSuccess)
            assertArrayEquals(payload, resA.getOrNull()!!.readBytes())
            assertTrue("Expected 4-way chunked download on Range-capable backup", progressA.any { it.concurrency == 4 })
            assertTrue("Expected >= 5 Range chunk requests on backup source", rangeRequestsOnBackup.get() >= 5)

            // Case B: First Range source completes chunk 0 then returns 200 on chunk 1 -> advances to second Range source preserving chunk 0
            resA.getOrNull()!!.delete()
            partialChunkRangesOnBackup.clear()
            primaryProbeDone.set(CountDownLatch(1))
            val resB = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info.copy(apkUrl = "$base/quirky-first.apk"),
                candidateSources = listOf(
                    AppUpdateDownloader.DownloadSource("q1", "半残Range源", "$base/quirky-first.apk", "$base/app.apk.sha256"),
                    AppUpdateDownloader.DownloadSource("s2", "稳定Range源", "$base/range-backup.apk", "$base/app.apk.sha256"),
                ),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue("Fallback between Range sources failed: ${resB.exceptionOrNull()}", resB.isSuccess)
            assertArrayEquals(payload, resB.getOrNull()!!.readBytes())
            assertFalse("Chunk 0 completed on q1 must not be re-requested on s2", "bytes=0-${chunkSize - 1}" in partialChunkRangesOnBackup)
            assertTrue("Remaining chunks must complete on s2", partialChunkRangesOnBackup.isNotEmpty())
        } finally {
            testFinished.set(true)
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun missingOrMismatchedContentRangeOn206TriggersValidationFailureAndFailover() = runBlocking {
        assertNull(AppUpdateDownloader.parseContentRange("bytes 0-100/0"))
        assertNull(AppUpdateDownloader.parseContentRange("bytes 0-100/100"))
        assertEquals(
            AppUpdateDownloader.ContentRangeInfo(0L, 100L, null),
            AppUpdateDownloader.parseContentRange("bytes 0-100/*"),
        )
        assertEquals(
            AppUpdateDownloader.ContentRangeInfo(0L, 100L, 101L),
            AppUpdateDownloader.parseContentRange("bytes 0-100/101"),
        )

        val chunkSize = 256L * 1024L
        val payload = ByteArray(700 * 1024) { ((it * 43 + 7) % 251).toByte() }
        val expectedSha = sha256Hex(payload)
        val delayGoodProbe = AtomicBoolean(false)
        val badChunkProbeDone = CountDownLatch(1)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        // Probe endpoint returning 206 with missing Content-Range (must NOT mark supportsRange=true)
        server.createContext("/probe-missing-cr.apk") { exchange ->
            exchange.sendResponseHeaders(206, 65536L)
            exchange.responseBody.use { it.write(payload, 0, 65536) }
        }
        // Probe endpoint returning 206 with non-zero start offset (must NOT mark supportsRange=true)
        server.createContext("/probe-bad-start.apk") { exchange ->
            exchange.responseHeaders.add("Content-Range", "bytes 100-65635/${payload.size}")
            exchange.sendResponseHeaders(206, 65536L)
            exchange.responseBody.use { it.write(payload, 100, 65536) }
        }
        // Chunk endpoint returning valid probe 206, then 206 with mismatched total size / missing CR on chunks
        server.createContext("/bad-chunk-cr.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range == "bytes=0-65535") {
                serveRangeOrFull(exchange, payload)
                badChunkProbeDone.countDown()
            } else {
                val (start, end) = parseRangeBounds(range, payload.size.toLong())
                val len = (end - start + 1).toInt()
                // Mismatched total size in Content-Range!
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size + 12345}")
                exchange.sendResponseHeaders(206, len.toLong())
                exchange.responseBody.use { it.write(payload, start.toInt(), len) }
            }
        }
        server.createContext("/missing-chunk-cr.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range == "bytes=0-65535") {
                serveRangeOrFull(exchange, payload)
            } else {
                val (start, end) = parseRangeBounds(range, payload.size.toLong())
                val len = (end - start + 1).toInt()
                // Missing Content-Range header on 206!
                exchange.sendResponseHeaders(206, len.toLong())
                exchange.responseBody.use { it.write(payload, start.toInt(), len) }
            }
        }
        server.createContext("/good.apk") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range").orEmpty()
            if (range == "bytes=0-65535" && delayGoodProbe.get()) {
                badChunkProbeDone.await(5, TimeUnit.SECONDS)
                Thread.sleep(80)
            }
            serveRangeOrFull(exchange, payload)
        }
        server.createContext("/app.apk.sha256") { exchange ->
            val bytes = "$expectedSha  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_cr_validation").toFile()
        val updatesDir = File(tmpDir, "updates")
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val probeRanked = AppUpdateDownloader.probeAndRankSources(
                sources = listOf(
                    AppUpdateDownloader.DownloadSource("missing", "缺CR", "$base/probe-missing-cr.apk"),
                    AppUpdateDownloader.DownloadSource("badstart", "错起点", "$base/probe-bad-start.apk"),
                    AppUpdateDownloader.DownloadSource("good", "正常源", "$base/good.apk"),
                ),
                client = OkHttpClient.Builder().build(),
            )
            assertEquals("good", probeRanked.first().source.id)
            assertFalse(probeRanked.first { it.source.id == "missing" }.supportsRange)
            assertFalse(probeRanked.first { it.source.id == "badstart" }.supportsRange)

            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/bad-chunk-cr.apk",
                apkName = "MaLingAgent-v1.2.0-arm64.apk",
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/app.apk.sha256",
                htmlUrl = "",
                notes = "",
            )
            // Mismatched Content-Range total on chunk must fail over cleanly to good source
            delayGoodProbe.set(true)
            val labelsA = Collections.synchronizedSet(mutableSetOf<String>())
            val resA = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(
                    AppUpdateDownloader.DownloadSource("badtotal", "总长错源", "$base/bad-chunk-cr.apk", "$base/app.apk.sha256"),
                    AppUpdateDownloader.DownloadSource("good", "正常源", "$base/good.apk", "$base/app.apk.sha256"),
                ),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = { labelsA.add(it.sourceLabel) },
            )
            assertTrue("Expected failover on mismatched Content-Range total: ${resA.exceptionOrNull()}", resA.isSuccess)
            assertArrayEquals(payload, resA.getOrNull()!!.readBytes())
            assertTrue("正常源" in labelsA)

            // Missing Content-Range on 206 chunk without fallback must fail cleanly
            resA.getOrNull()!!.delete()
            val resB = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info.copy(apkUrl = "$base/missing-chunk-cr.apk"),
                candidateSources = listOf(
                    AppUpdateDownloader.DownloadSource("missingcr", "缺CR源", "$base/missing-chunk-cr.apk", "$base/app.apk.sha256"),
                ),
                client = OkHttpClient.Builder().build(),
                chunkSize = chunkSize,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue("Expected failure when 206 chunk omits Content-Range", resB.isFailure)
            assertTrue(
                "Expected Content-Range error message, got: ${resB.exceptionOrNull()?.message}",
                resB.exceptionOrNull()?.message?.contains("Content-Range") == true,
            )
        } finally {
            server.stop(0)
            executor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun singleStreamShaFailurePreservesExistingChunkCacheAndMirrorOnlyPrefixesGithubSha() = runBlocking {
        val sources = AppUpdateDownloader.buildCandidateSources(
            apkUrl = "https://github.com/adgry/MaLingAgent/releases/download/v1.2.0/app.apk",
            sha256Url = "https://cdn.example.com/checksums/app.apk.sha256",
            config = AppUpdate.UpdateConfig(customMirrorUrl = "https://custom.mirror.example/"),
        ).getOrThrow()
        val mirrored = sources.first { it.id == "https://custom.mirror.example/" }
        assertEquals(
            "https://custom.mirror.example/https://github.com/adgry/MaLingAgent/releases/download/v1.2.0/app.apk",
            mirrored.apkUrl,
        )
        assertEquals("https://cdn.example.com/checksums/app.apk.sha256", mirrored.sha256Url)

        val payload = ByteArray(100 * 1024) { (it % 251).toByte() }
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/norange.apk") { exchange ->
            runCatching {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        server.createContext("/bad.sha256") { exchange ->
            val bytes = "${"e".repeat(64)}  MaLingAgent-v1.2.0-arm64.apk\n".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val tmpDir = Files.createTempDirectory("maling_single_sha_keep_part").toFile()
        val updatesDir = File(tmpDir, "updates").apply { mkdirs() }
        try {
            val safeName = "MaLingAgent-v1.2.0-arm64.apk"
            val existingPart = File(updatesDir, "$safeName.part").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val existingMeta = File(updatesDir, "$safeName.meta.json").apply { writeText("{}") }
            val base = "http://127.0.0.1:${server.address.port}"
            val info = AppUpdate.ReleaseInfo(
                tagName = "v1.2.0",
                apkUrl = "$base/norange.apk",
                apkName = safeName,
                apkSizeBytes = payload.size.toLong(),
                sha256Url = "$base/bad.sha256",
                htmlUrl = "",
                notes = "",
            )
            val result = AppUpdateDownloader.downloadApkWithSources(
                updatesDir = updatesDir,
                info = info,
                candidateSources = listOf(AppUpdateDownloader.DownloadSource("s1", "单流", "$base/norange.apk", "$base/bad.sha256")),
                client = OkHttpClient.Builder().build(),
                chunkSize = 256L * 1024L,
                concurrency = 4,
                onProgress = {},
            )
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is SecurityException)
            assertTrue("Single-stream SHA mismatch must not delete unrelated chunk .part", existingPart.isFile)
            assertTrue("Single-stream SHA mismatch must not delete unrelated chunk .meta.json", existingMeta.isFile)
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
