package cn.adgry.maling.shell

import cn.adgry.maling.service.MlAccessibilityService
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ShellSecurityAndRuntimeTest {

    @Test
    fun shellQuoteEscapesSingleQuotesAndMetacharactersSafely() {
        assertEquals("''", ShellAccess.shellQuote(""))
        assertEquals("'hello'", ShellAccess.shellQuote("hello"))
        assertEquals("'a b c'", ShellAccess.shellQuote("a b c"))
        assertEquals("'it'\"'\"'s ok'", ShellAccess.shellQuote("it's ok"))
        assertEquals("'\$(id); rm -rf /'", ShellAccess.shellQuote("\$(id); rm -rf /"))
        assertEquals("'`whoami` | cat /etc/passwd'", ShellAccess.shellQuote("`whoami` | cat /etc/passwd"))
        assertEquals("'line1\nline2'", ShellAccess.shellQuote("line1\nline2"))
        assertEquals("''\"'\"''\"'\"''", ShellAccess.shellQuote("''"))
    }

    @Test
    fun shellAccessReadFileBoundsHugeFilesWithoutOom() = runTest {
        val tmpDir = Files.createTempDirectory("maling_bounded_read").toFile()
        try {
            val small = File(tmpDir, "small.txt").apply { writeText("你好，码灵！") }
            assertEquals("你好，码灵！", ShellAccess.readFile(small.absolutePath, maxBytes = 2048))

            val big = File(tmpDir, "big.txt").apply { writeText("A".repeat(4096)) }
            val result = ShellAccess.readFile(big.absolutePath, maxBytes = 1024)
            assertTrue("Expected truncation marker, got len=${result.length}", result.contains("已截断读取"))
            assertTrue("Result should be bounded near maxBytes", result.length < 1100)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun prootResolvConfIncludesChinaReachableDnsAndDeduplicatesSystemDns() {
        val defaultConf = PRootUbuntu.buildResolvConf()
        assertTrue(defaultConf.contains("nameserver 223.5.5.5"))
        assertTrue(defaultConf.contains("nameserver 119.29.29.29"))
        assertTrue(defaultConf.contains("nameserver 8.8.8.8"))

        val withSys = PRootUbuntu.buildResolvConf(listOf("192.168.1.1", "223.5.5.5", " "))
        val lines = withSys.trim().lines()
        assertEquals("nameserver 192.168.1.1", lines[0])
        assertEquals(4, lines.size)
        assertEquals(lines.distinct(), lines)
    }

    @Test
    fun prootColdStartDiskMarkersReflectActualRootfsAndProbeState() {
        val root = Files.createTempDirectory("maling_proot_markers").toFile()
        try {
            // No markers yet
            assertNull(PRootUbuntu.readDiskProbeState(root, rootfsBinExists = true, prootBinExists = true))

            // Only .maling_ready present (e.g. cold start after prior unpack)
            File(root, ".maling_ready").writeText("ok")
            val fromReady = PRootUbuntu.readDiskProbeState(root, rootfsBinExists = true, prootBinExists = true)
            assertNotNull(fromReady)
            assertFalse(fromReady!!.broken)
            assertNull(PRootUbuntu.readDiskProbeState(root, rootfsBinExists = false, prootBinExists = true))

            // Explicit ok marker
            File(root, ".maling_proot_ok").writeText("ok")
            val fromOk = PRootUbuntu.readDiskProbeState(root, rootfsBinExists = true, prootBinExists = true)
            assertEquals(PRootUbuntu.ProbeState(broken = false, error = null), fromOk)

            // Broken marker takes precedence over ready/ok markers
            File(root, ".maling_proot_broken").writeText("seccomp blocked")
            val fromBroken = PRootUbuntu.readDiskProbeState(root, rootfsBinExists = true, prootBinExists = true)
            assertNotNull(fromBroken)
            assertTrue(fromBroken!!.broken)
            assertEquals("seccomp blocked", fromBroken.error)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun prootExecCommandIncludesExtraStaticBindsWithoutBreakingTail() {
        val argv = PRootUbuntu.buildProotExecCommand(
            prootPath = "/files/proot-bin/proot",
            rootfsPath = "/files/ubuntu",
            workspacePath = "/sdcard/MaLing",
            cacheDirPath = "/cache",
            command = "python3 -V",
            extraBinds = listOf("/files/static"),
        )
        val binds = argv.windowed(2).filter { it[0] == "-b" }.map { it[1] }
        assertTrue(binds.contains("/files/static"))
        assertEquals(listOf("/bin/bash", "-c", "python3 -V"), argv.takeLast(3))
    }

    @Test
    fun termuxProotWrapCommandPreservesSpacesAndFallsBackToMuslLoader() {
        val ws = "/sdcard/My 'Work' Space"
        val withBash = TermuxRuntime.buildProotWrapCommand(
            prootPath = "/files/proot-bin/proot",
            usrPath = "/files/termux/usr",
            workspacePath = ws,
            workDir = ws,
            bashPath = "/files/termux/usr/bin/bash",
            loaderPath = "/files/termux/usr/musl-lib/ld-musl-aarch64.so.1",
            busyboxPath = "/files/termux/usr/bin/busybox_static",
            wrappedCommand = "echo hi",
        )
        assertEquals("/files/proot-bin/proot", withBash[0])
        assertTrue(withBash.contains("$ws:/workspace"))
        assertEquals(listOf("/files/termux/usr/bin/bash", "-c", "echo hi"), withBash.takeLast(3))

        val withoutBash = TermuxRuntime.buildProotWrapCommand(
            prootPath = "/files/proot-bin/proot",
            usrPath = "/files/termux/usr",
            workspacePath = ws,
            workDir = ws,
            bashPath = null,
            loaderPath = "/files/termux/usr/musl-lib/ld-musl-aarch64.so.1",
            busyboxPath = "/files/termux/usr/bin/busybox_static",
            wrappedCommand = "echo hi",
        )
        assertEquals(
            listOf("/files/termux/usr/musl-lib/ld-musl-aarch64.so.1", "/files/termux/usr/bin/busybox_static", "sh", "-c", "echo hi"),
            withoutBash.takeLast(5),
        )
    }

    @Test
    fun sshBoundedOutputStreamAndFormattingCaptureStderrAndCapBytes() {
        val stream = SshClient.BoundedOutputStream(maxBytes = 10)
        stream.write("0123456789ABCDEF".toByteArray())
        assertTrue(stream.truncated)
        assertEquals("0123456789", stream.text())

        val combined = SshClient.formatExecOutput("out line\n", "err line\n", 1, truncated = false)
        assertEquals("out line\n[stderr]\nerr line", combined)
        assertEquals("[stderr]\nonly err", SshClient.formatExecOutput("", "only err", 1, truncated = false))
        assertEquals("(exit 0)", SshClient.formatExecOutput("", "", 0, truncated = false))

        val filesDir = File("/tmp/maling_files_test")
        assertEquals(File(filesDir, "ssh_known_hosts"), SshClient.knownHostsFile(filesDir))
    }

    @Test
    fun accessibilityScrollCoordsScaleProportionallyForMate80AndSplitScreen() {
        val mateDown = MlAccessibilityService.computeScrollCoords(1260, 2800, down = true)
        assertEquals(630f, mateDown[0], 0.5f)
        assertTrue("Down scroll should swipe from lower Y to upper Y", mateDown[1] > mateDown[3])
        assertTrue("Mate 80 scroll distance should be proportional (>1000px)", mateDown[1] - mateDown[3] > 1000f)

        val splitUp = MlAccessibilityService.computeScrollCoords(500, 400, down = false)
        assertTrue("Up scroll should swipe from upper Y to lower Y", splitUp[1] < splitUp[3])
        splitUp.forEach { coord ->
            assertTrue("Coordinate must stay positive even in small split-screen: $coord", coord >= 1f)
        }
        assertTrue(splitUp[3] < 400f)
    }

    @Test
    fun prootEnsureResultReturnsFalseWhenProbeIsBroken() {
        assertFalse(
            PRootUbuntu.evaluateEnsureResult(
                rootfsBinExists = true,
                probe = PRootUbuntu.ProbeState(broken = true, error = "SIGSYS(159)"),
            ),
        )
        assertTrue(
            PRootUbuntu.evaluateEnsureResult(
                rootfsBinExists = true,
                probe = PRootUbuntu.ProbeState(broken = false, error = null),
            ),
        )
        assertTrue(
            PRootUbuntu.evaluateEnsureResult(
                rootfsBinExists = true,
                probe = null,
            ),
        )
        assertFalse(
            PRootUbuntu.evaluateEnsureResult(
                rootfsBinExists = false,
                probe = PRootUbuntu.ProbeState(broken = false, error = null),
            ),
        )
    }

    @Test
    fun axsExecSuspendCancelsOkHttpCallPromptlyOnCoroutineCancellation() = runBlocking {
        val releaseServer = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/exec") { exchange ->
            releaseServer.await(5, TimeUnit.SECONDS)
            runCatching {
                val out = "late".toByteArray()
                exchange.sendResponseHeaders(200, out.size.toLong())
                exchange.responseBody.use { it.write(out) }
            }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/exec"
            val t0 = System.currentTimeMillis()
            val deferred = async(Dispatchers.IO) {
                ShellAccess.axsExecSuspend("sleep 5", timeoutSec = 10, urlOverride = url)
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
            assertTrue("axsExecSuspend must propagate CancellationException", cancelled)
            assertTrue("axsExecSuspend should cancel promptly (<2500ms), took ${elapsed}ms", elapsed < 2500L)
        } finally {
            releaseServer.countDown()
            server.stop(0)
        }
    }
}
