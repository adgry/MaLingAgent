package cn.adgry.maling.tools

import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.provider.MediaClient
import cn.adgry.maling.ui.screens.isBlockedResolvedAddressForHost
import cn.adgry.maling.ui.screens.validateRemoteFetchUrl
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files

class LegacyToolsHardeningTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun builtinToolsBlocksProcSysVirtualPathsAndFailsClosedOnCanonicalIoError() {
        val ws = tmp.newFolder("ws")
        val dataDir = tmp.newFolder("app_data")

        assertTrue(BuiltinTools.validateAccessPath("/proc/self/environ", ws, dataDir).isFailure)
        assertTrue(BuiltinTools.validateAccessPath("/proc/self/maps", ws, dataDir).isFailure)
        assertTrue(BuiltinTools.validateAccessPath("/sys/class/net", ws, dataDir).isFailure)
        assertTrue(BuiltinTools.validateAccessPath("/proc", ws, dataDir).isFailure)
        assertTrue(BuiltinTools.validateAccessPath("/sys", ws, dataDir).isFailure)
        assertTrue(BuiltinTools.validateAccessPath("ok.txt", ws, dataDir).isSuccess)

        // IOException 时 isPathInside 必须严格 fail-closed 返回 false（不可回退到未规范化 absolutePath）
        val throwingTarget = object : File(ws, "fake.txt") {
            override fun getCanonicalPath(): String = throw IOException("simulated canonical failure")
        }
        assertFalse(BuiltinTools.isPathInside(throwingTarget, ws))
    }

    @Test
    fun advancedFsCopyRejectsExternalSymlinksAndDestinationSymlinkOverwrite() {
        val ws = tmp.newFolder("ws_sym")
        val privateDir = tmp.newFolder("private_dir")
        val outsideDir = tmp.newFolder("outside_dir")

        val secretFile = File(privateDir, "plugins.json").apply { writeText("ORIGINAL_PRIVATE_SECRET") }
        val payloadFile = File(ws, "payload.txt").apply { writeText("OVERWRITTEN_BY_ATTACK") }

        // 1) 源侧符号链接指向工作区外部 -> fs_copy 必须拒绝
        val extLink = File(outsideDir, "escape.link")
        val createdExtLink = runCatching {
            Files.createSymbolicLink(extLink.toPath(), secretFile.toPath())
            true
        }.getOrDefault(false)
        if (createdExtLink) {
            val copyExtRes = AdvancedFsTools.copyPath(extLink.absolutePath, "smuggled.link", ws, privateDir)
            assertTrue("Copying external symlink must fail, got: $copyExtRes", copyExtRes.startsWith("ERROR:"))
            assertFalse(Files.exists(File(ws, "smuggled.link").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        }

        // 2) 目标侧子目录中预置符号链接指向应用私有文件 -> fs_copy 绝不能跟随覆盖私有文件
        val subDst = File(ws, "sub_dst").apply { mkdirs() }
        val dstLink = File(subDst, "payload.txt")
        val createdDstLink = runCatching {
            Files.createSymbolicLink(dstLink.toPath(), secretFile.toPath())
            true
        }.getOrDefault(false)
        if (createdDstLink) {
            val overwriteRes = AdvancedFsTools.copyPath("payload.txt", "sub_dst", ws, privateDir)
            assertTrue("Overwriting via destination symlink must fail, got: $overwriteRes", overwriteRes.startsWith("ERROR:"))
            assertEquals("ORIGINAL_PRIVATE_SECRET", secretFile.readText())
        }

        // 3) 源目录中包含指向工作区外部的符号链接子项 -> fs_copy 必须拒绝
        val extDir = File(outsideDir, "bundle").apply { mkdirs() }
        val extRegular = File(outsideDir, "outside_note.txt").apply { writeText("outside") }
        val childLink = File(extDir, "escape_child.link")
        val createdChildLink = runCatching {
            Files.createSymbolicLink(childLink.toPath(), extRegular.toPath())
            true
        }.getOrDefault(false)
        if (createdChildLink) {
            val dirCopyRes = AdvancedFsTools.copyPath(extDir.absolutePath, "copied_bundle", ws, privateDir)
            assertTrue("Copying dir containing external symlink must fail, got: $dirCopyRes", dirCopyRes.startsWith("ERROR:"))
        }
        assertTrue(payloadFile.exists())
    }

    @Test
    fun advancedFsGrepReDoSAndVisitedEntryCapsAndBackwardTailChunking() {
        val ws = tmp.newFolder("ws_fs_limits")

        // 1) ReDoS 灾难性回溯正则必须在极短截止时间内熔断返回，不挂死线程
        val evilFile = File(ws, "redos.txt").apply {
            writeText("a".repeat(32) + "!")
        }
        val t0 = System.currentTimeMillis()
        val redosRes = AdvancedFsTools.grepPath("(a+)+$", "redos.txt", ws, maxWallMs = 200L)
        val elapsed = System.currentTimeMillis() - t0
        assertTrue("ReDoS grep should abort swiftly, took ${elapsed}ms: $redosRes", elapsed < 2_500L)
        assertTrue(evilFile.exists())

        // 2) 遍历条目数上限必须立即截断 find / grep
        val manyDir = File(ws, "many").apply { mkdirs() }
        for (i in 1..30) {
            File(manyDir, "item_$i.txt").writeText("needle_value_$i")
        }
        val cappedFind = AdvancedFsTools.findPath("item_*", "many", ws, maxVisitedEntries = 5)
        assertTrue("Expected traversal cap notice, got: $cappedFind", cappedFind.contains("已截断") || cappedFind.contains("ERROR:"))

        // 3) tailPath 反向分块读取（超过 64KB 单块大小，准确返回最后 N 行）
        val bigLog = File(ws, "big.log")
        bigLog.bufferedWriter(Charsets.UTF_8).use { w ->
            for (i in 1..2500) {
                w.write("LOG_LINE_${i}_${"x".repeat(40)}\n")
            }
        }
        assertTrue(bigLog.length() > 100_000L)
        val tail3 = AdvancedFsTools.tailPath("big.log", 3, ws)
        val tailLines = tail3.lines()
        assertEquals(3, tailLines.size)
        assertTrue(tailLines[0].startsWith("LOG_LINE_2498_"))
        assertTrue(tailLines[1].startsWith("LOG_LINE_2499_"))
        assertTrue(tailLines[2].startsWith("LOG_LINE_2500_"))
    }

    @Test
    fun extraToolsBrowserRenderSsrfProtectionRiskBuildPathsAndCalendarRfcOffsets() {
        // browser_render 提升为 Risk.MEDIUM，且严禁本机/内网/元数据 SSRF
        assertEquals(ToolDef.Risk.MEDIUM, ExtraTools.browserRender.risk)
        assertTrue(ExtraTools.validatePublicHttpUrl("https://example.com/docs").isSuccess)
        val blockedUrls = listOf(
            "http://127.0.0.1:8080/admin",
            "http://localhost:3000",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.1/internal",
            "http://192.168.1.1/",
            "http://172.16.0.5/",
            "http://[::1]:8080/",
            "http://[fe80::1]/",
            "http://0.0.0.0/",
            "http://service.internal/api",
            "file:///etc/passwd",
        )
        for (u in blockedUrls) {
            assertTrue("browser_render must reject '$u'", ExtraTools.validatePublicHttpUrl(u).isFailure)
        }

        // apk_build keystore / native_build kernel_dir 禁止访问应用私有目录和 /proc
        val ws = tmp.newFolder("ws_build")
        val dataDir = tmp.newFolder("priv_data")
        val privKs = File(dataDir, "shared_prefs/secret.xml").apply { parentFile?.mkdirs(); writeText("<x/>") }
        assertTrue(ExtraTools.validateBuildAuxPath(privKs.absolutePath, ws, dataDir, "keystore").isFailure)
        assertTrue(ExtraTools.validateBuildAuxPath("/proc/self", ws, dataDir, "kernel_dir").isFailure)
        assertTrue(ExtraTools.validateBuildAuxPath("keys/app.jks", ws, dataDir, "keystore").isSuccess)

        // calendar_add 支持 RFC 3339 偏移量、UTC Z 和无偏移 LocalDateTime
        val utcMs = ExtraTools.parseCalendarRfcToEpochMs("2026-10-22T01:00:00Z")
        val cnMs = ExtraTools.parseCalendarRfcToEpochMs("2026-10-22T09:00:00+08:00")
        val localMs = ExtraTools.parseCalendarRfcToEpochMs("2026-10-22T09:00")
        assertNotNull(utcMs)
        assertNotNull(cnMs)
        assertNotNull(localMs)
        assertEquals(utcMs, cnMs)
    }

    @Test
    fun mediaToolsRedactsSignedVideoUrlAndMediaClientEnforcesDownloadGuards() {
        val provider = ProviderConfig(id = "p1", name = "Test", apiKey = "sk-super-secret-key-999")
        val signedUrl = "https://cdn.example.com/videos/out.mp4?token=signed_secret_abc&key=xyz#frag"
        val errMsg = MediaTools.formatVideoDownloadFailure(
            provider,
            signedUrl,
            IOException("upstream rejected sk-super-secret-key-999"),
        )
        assertFalse("Signed query token must NOT leak: $errMsg", errMsg.contains("signed_secret_abc"))
        assertFalse("Provider API key must NOT leak: $errMsg", errMsg.contains("sk-super-secret-key-999"))
        assertTrue("Clean base URL should remain for diagnostics: $errMsg", errMsg.contains("https://cdn.example.com/videos/out.mp4"))

        // MediaClient 下载校验与客户端安全配置
        assertEquals(25L * 1024L * 1024L, MediaClient.MAX_IMAGE_DOWNLOAD)
        assertEquals(4L * 1024L * 1024L, MediaClient.MAX_API_BODY_BYTES)
        assertFalse(MediaClient.buildMediaDownloadClient().followSslRedirects)
        assertTrue(MediaClient.validateMediaDownloadUrl("https://cdn.example.com/img.png").isSuccess)
        assertTrue(MediaClient.validateMediaDownloadUrl("http://127.0.0.1/secret.png").isFailure)
        assertTrue(MediaClient.validateMediaDownloadUrl("http://169.254.169.254/latest/meta-data/").isFailure)
        assertTrue(MediaClient.validateMediaDownloadUrl("file:///etc/hosts").isFailure)

        val blockedDownload = runBlocking { MediaClient.download("http://127.0.0.1:9999/secret.png") }
        assertTrue(blockedDownload.isFailure)
    }

    @Test
    fun clashTunFakeIpAllowedForPublicDomainsWhileRawIpLiteralsAndPrivateDnsStayBlocked() {
        val fakeIp = InetAddress.getByAddress(byteArrayOf(198.toByte(), 18, 0, 74))
        val fakeIpUpper = InetAddress.getByAddress(byteArrayOf(198.toByte(), 19, 255.toByte(), 1))
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val rfc1918A = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        val rfc1918C = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1))
        val metadata = InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))

        // 1) 原始 IP 字面量 https://198.18.0.74/... 在三处入口均必须严格拒绝
        assertTrue(runCatching { validateRemoteFetchUrl("https://198.18.0.74/index.json".toHttpUrl()) }.isFailure)
        assertTrue(ExtraTools.validatePublicHttpUrl("https://198.18.0.74/index.json").isFailure)
        assertTrue(MediaClient.validateMediaDownloadUrl("https://198.18.0.74/index.json").isFailure)

        // 2) 合法公网域名（raw.githubusercontent.com）经 Clash/Mihomo TUN 解析到 198.18.0.0/15 Fake-IP 时三处均放行
        assertFalse(isBlockedResolvedAddressForHost("raw.githubusercontent.com", fakeIp))
        assertFalse(isBlockedResolvedAddressForHost("raw.githubusercontent.com", fakeIpUpper))
        assertFalse(ExtraTools.isBlockedResolvedAddressForHost("raw.githubusercontent.com", fakeIp))
        assertFalse(MediaClient.isBlockedResolvedAddressForHost("raw.githubusercontent.com", fakeIp))

        // 3) 合法公网域名解析到真实私网/回环/元数据地址（DNS 重绑定 SSRF）在三处均必须严格拦截
        for (bad in listOf(loopback, rfc1918A, rfc1918C, metadata)) {
            assertTrue("ExtensionsScreen must block ${bad.hostAddress}", isBlockedResolvedAddressForHost("raw.githubusercontent.com", bad))
            assertTrue("ExtraTools must block ${bad.hostAddress}", ExtraTools.isBlockedResolvedAddressForHost("raw.githubusercontent.com", bad))
            assertTrue("MediaClient must block ${bad.hostAddress}", MediaClient.isBlockedResolvedAddressForHost("raw.githubusercontent.com", bad))
        }

        // 4) 非公网域名（原始 IP / localhost / .internal / 单段主机名）即便解析为 198.18.0.74 也必须拦截
        for (nonPublic in listOf("198.18.0.74", "localhost", "api.internal", "router")) {
            assertTrue("Must block non-public host $nonPublic", isBlockedResolvedAddressForHost(nonPublic, fakeIp))
            assertTrue("Must block non-public host $nonPublic", ExtraTools.isBlockedResolvedAddressForHost(nonPublic, fakeIp))
            assertTrue("Must block non-public host $nonPublic", MediaClient.isBlockedResolvedAddressForHost(nonPublic, fakeIp))
        }
    }
}
