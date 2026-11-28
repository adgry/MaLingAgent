package cn.adgry.maling.tools

import cn.adgry.maling.data.SkillRepo
import cn.adgry.maling.plugin.PluginExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class NetworkAndMediaHardeningTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ============ PluginExecutor.readBoundedBody cancellation ============

    @Test
    fun pluginExecutorReadBoundedBodyAbortsImmediatelyWhenCancelled() {
        val chunksRead = AtomicInteger(0)
        val slowBody = object : ResponseBody() {
            override fun contentType() = "text/plain".toMediaType()
            override fun contentLength(): Long = -1L
            override fun source(): BufferedSource = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    chunksRead.incrementAndGet()
                    sink.writeUtf8("chunk-payload-")
                    return 14L
                }

                override fun timeout(): Timeout = Timeout.NONE
                override fun close() = Unit
            }.buffer()
        }

        var cancelled = false
        try {
            PluginExecutor.readBoundedBody(
                body = slowBody,
                maxBytes = 64 * 1024,
                checkActive = {
                    if (chunksRead.get() >= 2) {
                        throw CancellationException("user stopped")
                    }
                },
            )
        } catch (_: CancellationException) {
            cancelled = true
        }

        assertTrue("Expected CancellationException to abort body read immediately", cancelled)
        assertTrue("Read loop should abort right after cancellation, chunks=${chunksRead.get()}", chunksRead.get() <= 3)
    }

    @Test
    fun pluginExecutorReadBoundedBodyEnforcesMaxByteLimitWhenActive() {
        val payload = "A".repeat(4096)
        val body = object : ResponseBody() {
            override fun contentType() = "text/plain".toMediaType()
            override fun contentLength(): Long = payload.length.toLong()
            override fun source(): BufferedSource = Buffer().writeUtf8(payload)
        }

        val (text, truncated) = PluginExecutor.readBoundedBody(body, maxBytes = 1024)
        assertTrue(truncated)
        assertEquals(1024, text.length)
    }

    // ============ ExtraTools browser_render DNS-rebinding subresource block ============

    @Test
    fun extraToolsBrowserSubresourceBlocksDnsRebindingAndCachesHostDecisions() {
        val cache = ConcurrentHashMap<String, Boolean>()
        val lookupCount = AtomicInteger(0)
        val fakeDns: (String) -> Array<InetAddress> = { host ->
            lookupCount.incrementAndGet()
            when (host) {
                "rebind-loopback.example.com" -> arrayOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                "rebind-meta.example.com" -> arrayOf(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())))
                "rebind-lan.example.com" -> arrayOf(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 8)))
                "clash-tun.example.com" -> arrayOf(InetAddress.getByAddress(byteArrayOf(198.toByte(), 18, 0, 42)))
                else -> arrayOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
            }
        }

        // Rebinding hosts -> blocked (403)
        assertTrue(ExtraTools.shouldBlockBrowserSubresource("https://rebind-loopback.example.com/a.js", "", cache, fakeDns))
        assertTrue(ExtraTools.shouldBlockBrowserSubresource("https://rebind-meta.example.com/latest/meta-data", "", cache, fakeDns))
        assertTrue(ExtraTools.shouldBlockBrowserSubresource("https://rebind-lan.example.com/admin", "", cache, fakeDns))
        assertEquals(3, lookupCount.get())

        // Repeat lookup hits cache without extra DNS call
        assertTrue(ExtraTools.shouldBlockBrowserSubresource("https://rebind-loopback.example.com/b.js", "", cache, fakeDns))
        assertEquals(3, lookupCount.get())

        // Public IP and TUN Fake-IP for valid public domains -> allowed
        assertFalse(ExtraTools.shouldBlockBrowserSubresource("https://public.example.com/index.html", "", cache, fakeDns))
        assertFalse(ExtraTools.shouldBlockBrowserSubresource("https://clash-tun.example.com/app.js", "", cache, fakeDns))
        assertEquals(5, lookupCount.get())

        // Literal private IPs & non-HTTP schemes are always blocked even with global proxy
        val proxyLookups = AtomicInteger(0)
        val proxyCache = ConcurrentHashMap<String, Boolean>()
        val countingDns: (String) -> Array<InetAddress> = {
            proxyLookups.incrementAndGet()
            arrayOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        }
        assertTrue(ExtraTools.shouldBlockBrowserSubresource("file:///etc/hosts", "http://127.0.0.1:7890", proxyCache, countingDns))
        assertTrue(ExtraTools.shouldBlockBrowserSubresource("http://127.0.0.1:8080/secret", "http://127.0.0.1:7890", proxyCache, countingDns))
        assertFalse(ExtraTools.shouldBlockBrowserSubresource("https://public.example.com/ok", "http://127.0.0.1:7890", proxyCache, countingDns))
        assertEquals("Global proxy mode must skip local DNS lookup", 0, proxyLookups.get())
    }

    // ============ MediaTools bounded reference image read & cache eviction ============

    @Test
    fun mediaToolsReferenceImageEnforcesPathBoundaryAndTenMbCap() {
        val ws = tmp.newFolder("ws_media")
        val priv = tmp.newFolder("priv_media")

        val validImg = File(ws, "ref.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)) }
        val okRes = MediaTools.readReferenceImageBase64("ref.png", ws, priv)
        assertTrue("Valid workspace image should succeed: $okRes", okRes.isSuccess)
        assertEquals(Base64.getEncoder().encodeToString(validImg.readBytes()), okRes.getOrThrow())

        // Path traversal & private appDataDir blocked
        val secret = File(priv, "token.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(MediaTools.readReferenceImageBase64("../escape.png", ws, priv).isFailure)
        assertTrue(MediaTools.readReferenceImageBase64(secret.absolutePath, ws, priv).isFailure)

        // Cap enforcement (custom small cap & exact 10MB default boundary check)
        val tooBigForCap = File(ws, "big.bin").apply { writeBytes(ByteArray(2048) { 7 }) }
        val capErr = MediaTools.readReferenceImageBase64(tooBigForCap.name, ws, priv, maxBytes = 1024L)
        assertTrue("Oversized image must be rejected", capErr.isFailure)
        assertTrue(capErr.exceptionOrNull()?.message.orEmpty().contains("超过"))
        assertEquals(10L * 1024L * 1024L, MediaTools.MAX_REF_IMAGE_BYTES)
    }

    @Test
    fun mediaToolsPrunesSubmittedAndFinishedCachesByMaxSizeAndTtl() {
        MediaTools.clearTaskCachesForTest()
        try {
            val baseTime = 1_000_000L
            for (i in 0 until 80) {
                MediaTools.recordSubmittedTask("task_$i", nowMs = baseTime + i)
                MediaTools.recordFinishedTask("task_$i", listOf("generated/v$i.mp4"), nowMs = baseTime + i)
            }
            val (subCount, finCount) = MediaTools.trackedCacheSizes()
            assertEquals(MediaTools.MAX_TRACKED_VIDEO_TASKS, subCount)
            assertEquals(MediaTools.MAX_TRACKED_VIDEO_TASKS, finCount)

            // Advancing time past 1h TTL evicts all stale entries
            val afterTtl = baseTime + 80 + MediaTools.VIDEO_TASK_TTL_MS + 1000L
            MediaTools.pruneTaskCaches(nowMs = afterTtl)
            assertEquals(0 to 0, MediaTools.trackedCacheSizes())
        } finally {
            MediaTools.clearTaskCachesForTest()
        }
    }

    // ============ SkillRepo cancellation-aware GitHub import ============

    @Test
    fun skillRepoInstallFromGithubCancellableHonorsCancelledCoroutine() = runBlocking {
        val repo = SkillRepo(tmp.newFolder("skills_cancel"))
        val bad = repo.installFromGithubCancellable("invalid_only_one_segment", proxyUrl = "")
        assertTrue(bad.isFailure)

        val cancelledJob = Job().apply { cancel() }
        var threwCancellation = false
        try {
            withContext(cancelledJob) {
                repo.installFromGithubCancellable("owner/repo", proxyUrl = "")
            }
        } catch (_: CancellationException) {
            threwCancellation = true
        }
        assertTrue("Cancelled coroutine must propagate CancellationException", threwCancellation)
    }
}
