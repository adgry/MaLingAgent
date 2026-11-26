package cn.adgry.maling.shell

import cn.adgry.maling.tools.StaticToolchain
import cn.adgry.maling.ui.screens.normalizeTerminalNewlines
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class ShellAccessModeTest {

    @Test
    fun resolveModePrioritizesAxsThenProotThenTermuxThenLocalSandbox() {
        assertEquals(
            ShellAccess.Mode.PROOT_UBUNTU,
            ShellAccess.resolveMode(prootReady = true, termuxReady = true, axsUrl = ""),
        )
        assertEquals(
            ShellAccess.Mode.TERMUX_EMBED,
            ShellAccess.resolveMode(prootReady = false, termuxReady = true, axsUrl = ""),
        )
        assertEquals(
            ShellAccess.Mode.AXS,
            ShellAccess.resolveMode(prootReady = false, termuxReady = false, axsUrl = "http://127.0.0.1:8912"),
        )
        assertEquals(
            ShellAccess.Mode.AXS,
            ShellAccess.resolveMode(prootReady = true, termuxReady = true, axsUrl = "http://127.0.0.1:8912"),
        )
        assertEquals(
            ShellAccess.Mode.LOCAL_SANDBOX,
            ShellAccess.resolveMode(prootReady = false, termuxReady = false, axsUrl = ""),
        )
        assertEquals(
            ShellAccess.Mode.LOCAL_SANDBOX,
            ShellAccess.resolveMode(prootReady = false, termuxReady = false, axsUrl = "   "),
        )
    }

    @Test
    fun modeEnumContainsOnlyUnprivilegedSandboxModes() {
        assertEquals(
            listOf("PROOT_UBUNTU", "TERMUX_EMBED", "AXS", "LOCAL_SANDBOX"),
            ShellAccess.Mode.entries.map { it.name },
        )
    }

    @Test
    fun virtualLinuxPathMappingUsesMaLingPathsAndNoDevCodex() {
        val filesDir = "/data/user/0/cn.adgry.maling/files"
        val usrPath = "$filesDir/termux/usr"
        val termuxHome = "$usrPath/home"
        val wsPath = "$filesDir/workspace"

        val toLinuxInput = "ws=$wsPath/report.md home=$termuxHome/.bashrc usr=$usrPath/bin/sh root=$filesDir/ubuntu/etc/hosts"
        val linuxMapped = ShellAccess.mapToVirtualLinuxPath(
            raw = toLinuxInput,
            wsPath = wsPath,
            termuxHome = termuxHome,
            usrPath = usrPath,
            filesDir = filesDir,
        )

        assertTrue(linuxMapped.contains("ws=/home/user/workspace/report.md"))
        assertTrue(linuxMapped.contains("home=/home/user/.bashrc"))
        assertTrue(linuxMapped.contains("usr=/usr/bin/sh"))
        assertTrue(linuxMapped.contains("root=/data/maling/ubuntu/etc/hosts"))
        assertFalse(linuxMapped.contains("devcodex", ignoreCase = true))

        val fromLinuxCmd = "cat /home/user/workspace/a.txt && ls /home/user/.cache ~/docs"
        val hostMapped = ShellAccess.mapFromVirtualLinuxPath(
            cmd = fromLinuxCmd,
            wsPath = wsPath,
            termuxHome = termuxHome,
        )
        assertEquals(
            "cat $wsPath/a.txt && ls $termuxHome/.cache $termuxHome/docs",
            hostMapped,
        )
        assertEquals(
            "$termuxHome/run.sh",
            ShellAccess.mapFromVirtualLinuxPath("~/run.sh", wsPath = wsPath, termuxHome = termuxHome),
        )
    }

    @Test
    fun staticToolchainVerifySha256MatchesExactBytesAndRejectsTampering() {
        assertEquals(
            "5616ed1d426cb12cc135e5998b42bfd665cf2f9e3f3f9f6c77c73f0ae26f7d03",
            StaticToolchain.PY_SHA256,
        )

        val tmpDir = Files.createTempDirectory("maling_sha_test").toFile()
        try {
            val file = File(tmpDir, "payload.tar.gz")
            val content = "MaLingAgent-static-toolchain-payload-123456".toByteArray()
            file.writeBytes(content)
            val expectedHex = MessageDigest.getInstance("SHA-256")
                .digest(content)
                .joinToString("") { "%02x".format(it) }

            assertTrue(StaticToolchain.verifySha256(file, expectedHex))
            assertTrue(StaticToolchain.verifySha256(file, expectedHex.uppercase()))

            // Tamper 1 byte
            val tampered = content.copyOf()
            tampered[0] = (tampered[0].toInt() xor 0x01).toByte()
            file.writeBytes(tampered)
            assertFalse(StaticToolchain.verifySha256(file, expectedHex))

            assertFalse(StaticToolchain.verifySha256(File(tmpDir, "missing.tar.gz"), expectedHex))
            assertFalse(StaticToolchain.verifySha256(file, ""))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun fileOperationsWorkInSandboxAndReturnChineseGuidanceWhenUnavailable() = runTest {
        val tmpDir = Files.createTempDirectory("maling_fs_test").toFile()
        try {
            val target = File(tmpDir, "sub/hello.txt")
            assertEquals("OK", ShellAccess.writeFile(target.absolutePath, "你好码灵"))
            assertEquals("你好码灵", ShellAccess.readFile(target.absolutePath))
            assertTrue(ShellAccess.listDir(tmpDir.absolutePath).contains("sub"))
            assertEquals("OK", ShellAccess.delete(target.absolutePath))
            assertEquals("OK（不存在）", ShellAccess.delete(target.absolutePath))

            val missingRead = ShellAccess.readFile(File(tmpDir, "missing.txt").absolutePath)
            assertTrue(missingRead.startsWith("ERROR:"))
            assertTrue(missingRead.contains("不存在"))

            val readOnlyDir = File(tmpDir, "ro").apply { mkdirs() }
            val protectedFile = File(readOnlyDir, "secret.txt").apply { writeText("x") }
            if (protectedFile.setReadable(false, false)) {
                try {
                    val deniedRead = ShellAccess.readFile(protectedFile.absolutePath)
                    assertTrue(deniedRead.startsWith("ERROR:"))
                    assertTrue(deniedRead.contains("无权限") || deniedRead.contains("权限"))
                } finally {
                    protectedFile.setReadable(true, false)
                }
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun deleteRejectsUnwritableParentWithoutDeletingDirectoryContents() = runTest {
        val tmpDir = Files.createTempDirectory("maling_delete_guard_test").toFile()
        val lockedParent = File(tmpDir, "locked_parent").apply { mkdirs() }
        val writableChildDir = File(lockedParent, "child_dir").apply { mkdirs() }
        val nestedFile = File(writableChildDir, "keep.txt").apply { writeText("precious") }
        try {
            assertTrue("Expected parent to become read-only", lockedParent.setWritable(false, false))
            assertTrue(writableChildDir.canWrite())

            val result = ShellAccess.delete(writableChildDir.absolutePath)
            assertTrue("Expected Chinese permission error, got: $result", result.startsWith("ERROR:") && result.contains("无权限"))
            assertTrue("Writable child directory should not be deleted", writableChildDir.exists())
            assertTrue("Descendant file must not be partially wiped", nestedFile.exists())
            assertEquals("precious", nestedFile.readText())
        } finally {
            lockedParent.setWritable(true, false)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun sandboxFallbackDropsToLocalExecWhenTermuxLaunchFails() {
        assertTrue(ShellAccess.isTermuxLaunchFailure("ERROR(termux): Cannot run program \"bash\": error=13, Permission denied"))
        assertFalse(ShellAccess.isTermuxLaunchFailure("(exit=1，无标准输出)"))
        assertFalse(ShellAccess.isTermuxLaunchFailure("ERROR: 命令超时（30s，已终止）"))

        // 1. PRoot succeeds -> short-circuits
        assertEquals(
            "proot-ok",
            ShellAccess.executeWithSandboxFallback(
                tryProot = { "proot-ok" },
                termuxReady = { error("should not check termux") },
                tryTermux = { error("should not invoke termux") },
                fallbackLocal = { error("should not invoke local") },
            ),
        )

        // 2. PRoot unavailable, Termux runs user command normally -> keeps Termux output
        assertEquals(
            "termux-cmd-output",
            ShellAccess.executeWithSandboxFallback(
                tryProot = { null },
                termuxReady = { true },
                tryTermux = { "termux-cmd-output" },
                fallbackLocal = { error("should not invoke local") },
            ),
        )

        // 3. PRoot unavailable, Termux binary launch denied -> falls back to localExec
        assertEquals(
            "local-ok",
            ShellAccess.executeWithSandboxFallback(
                tryProot = { null },
                termuxReady = { true },
                tryTermux = { "ERROR(termux): Permission denied" },
                fallbackLocal = { "local-ok" },
            ),
        )

        // 4. PRoot unavailable, Termux not ready -> falls back to localExec
        assertEquals(
            "local-ok",
            ShellAccess.executeWithSandboxFallback(
                tryProot = { null },
                termuxReady = { false },
                tryTermux = { error("should not invoke termux") },
                fallbackLocal = { "local-ok" },
            ),
        )

        // 5. TermuxRuntime bash launch IOException or ROM exec denial triggers busybox fallback
        val bashPath = "/data/user/0/cn.adgry.maling/files/termux/usr/bin/bash"
        assertTrue(
            TermuxRuntime.shouldFallbackToBusybox(
                usingBash = true,
                forceBusybox = false,
                launchError = java.io.IOException("Permission denied"),
            ),
        )
        assertTrue(
            TermuxRuntime.shouldFallbackToBusybox(
                usingBash = true,
                forceBusybox = false,
                rawOutput = "$bashPath[1]: ELF: inaccessible or not found",
                bashPath = bashPath,
            ),
        )
        assertFalse(
            TermuxRuntime.shouldFallbackToBusybox(
                usingBash = true,
                forceBusybox = true,
                launchError = java.io.IOException("Permission denied"),
            ),
        )
    }

    @Test
    fun axsExecWithUrlOverrideDoesNotMutateGlobalAxsUrlOrResolvedMode() {
        val originalUrl = ShellAccess.axsUrl
        try {
            ShellAccess.axsUrl = ""

            val unreachable = ShellAccess.axsExec("id", timeoutSec = 1, urlOverride = "http://127.0.0.1:1")
            assertTrue("Expected ERROR(axs): for unreachable url, got: $unreachable", unreachable.startsWith("ERROR(axs):"))
            assertEquals("", ShellAccess.axsUrl)
            assertEquals(
                ShellAccess.Mode.TERMUX_EMBED,
                ShellAccess.resolveMode(prootReady = false, termuxReady = true, axsUrl = ShellAccess.axsUrl),
            )

            val invalid = ShellAccess.axsExec("id", timeoutSec = 1, urlOverride = "not-a-valid-url")
            assertTrue("Expected ERROR(axs): for invalid url, got: $invalid", invalid.startsWith("ERROR(axs):"))
            assertEquals("", ShellAccess.axsUrl)

            val savedUrl = "http://127.0.0.1:18912"
            ShellAccess.axsUrl = savedUrl
            val blankOverride = ShellAccess.axsExec("id", timeoutSec = 1, urlOverride = "   ")
            assertTrue(blankOverride.startsWith("ERROR:"))
            assertEquals(savedUrl, ShellAccess.axsUrl)
        } finally {
            ShellAccess.axsUrl = originalUrl
        }
    }

    @Test
    fun sshExecWithConfigOverrideDoesNotMutateGlobalConfig() = runTest {
        val originalConfig = SshClient.config
        try {
            SshClient.config = null
            val candidate = SshClient.SshConfig(host = "127.0.0.1", port = 1, user = "tester")
            val result = SshClient.exec("echo ok", timeoutSec = 1, configOverride = candidate)
            assertTrue("Expected ERROR(ssh): for unreachable host, got: $result", result.startsWith("ERROR(ssh):"))
            assertEquals(null, SshClient.config)

            val saved = SshClient.SshConfig(host = "saved.local", port = 2222, user = "saved")
            SshClient.config = saved
            val secondResult = SshClient.exec("echo ok", timeoutSec = 1, configOverride = candidate)
            assertTrue("Expected ERROR(ssh): for unreachable host, got: $secondResult", secondResult.startsWith("ERROR(ssh):"))
            assertEquals(saved, SshClient.config)
        } finally {
            SshClient.config = originalConfig
        }
    }

    @Test
    fun prootStatusRequiresProbedSuccessAndNeverContradictsPtraceRestriction() {
        assertEquals(
            true to null,
            PRootUbuntu.evaluateStatus(
                rootfsBinExists = true,
                prootBinExists = true,
                prootBrokenState = false,
                fatalReason = null,
            ),
        )
        assertEquals(
            false to null,
            PRootUbuntu.evaluateStatus(
                rootfsBinExists = true,
                prootBinExists = true,
                prootBrokenState = null,
                fatalReason = null,
            ),
        )
        val ptraceBlocked = PRootUbuntu.evaluateStatus(
            rootfsBinExists = true,
            prootBinExists = true,
            prootBrokenState = true,
            fatalReason = null,
        )
        assertFalse(ptraceBlocked.first)
        assertTrue(ptraceBlocked.second?.contains("ptrace") == true)

        assertEquals(
            false to "初始化失败: disk full",
            PRootUbuntu.evaluateStatus(
                rootfsBinExists = false,
                prootBinExists = true,
                prootBrokenState = null,
                fatalReason = "初始化失败: disk full",
            ),
        )

        val customProbeErr = PRootUbuntu.evaluateStatus(
            rootfsBinExists = true,
            prootBinExists = true,
            probe = PRootUbuntu.ProbeState(
                broken = true,
                error = "PRoot 运行环境初始化失败（exit=1），已降级 Termux/本地沙箱",
            ),
            fatalReason = null,
        )
        assertFalse(customProbeErr.first)
        assertTrue(customProbeErr.second!!.contains("exit=1"))

        val readyProbe = PRootUbuntu.evaluateStatus(
            rootfsBinExists = true,
            prootBinExists = true,
            probe = PRootUbuntu.ProbeState(broken = false, error = null),
            fatalReason = "stale fatal ignored when ready",
        )
        assertEquals(true to null, readyProbe)

        val brokenWithNullErr = PRootUbuntu.evaluateStatus(
            rootfsBinExists = true,
            prootBinExists = true,
            probe = PRootUbuntu.ProbeState(broken = true, error = null),
            fatalReason = null,
        )
        assertFalse(brokenWithNullErr.first)
        assertTrue(brokenWithNullErr.second!!.contains("ptrace"))

        val env = mutableMapOf<String, String>()
        PRootUbuntu.buildProotEnv(
            env = env,
            tmpDirPath = "/data/user/0/cn.adgry.maling/cache/proot-tmp",
            loaderPath = "/data/user/0/cn.adgry.maling/files/usr/libexec/proot/loader",
            prootLibDir = "/data/user/0/cn.adgry.maling/files/proot-bin",
            termuxLibDir = "/data/user/0/cn.adgry.maling/files/usr/lib",
            existingLdLibraryPath = "/vendor/lib64",
        )
        assertEquals("/data/user/0/cn.adgry.maling/files/usr/libexec/proot/loader", env["PROOT_LOADER"])
        assertEquals("/data/user/0/cn.adgry.maling/cache/proot-tmp", env["PROOT_TMP_DIR"])
        assertEquals(
            "/data/user/0/cn.adgry.maling/files/proot-bin:/data/user/0/cn.adgry.maling/files/usr/lib:/vendor/lib64",
            env["LD_LIBRARY_PATH"],
        )
    }

    @Test
    fun normalizeTerminalNewlinesConvertsBareLfToCrLfWithoutDoubling() {
        assertEquals("a\r\nb\r\nc", normalizeTerminalNewlines("a\nb\r\nc"))
        assertEquals("line1\r\nline2\r\n", normalizeTerminalNewlines("line1\nline2\n"))
    }

    @Test
    fun buildProotExecCommandIncludesBothWorkspaceMountsAndHandlesSpecialCharactersSafely() {
        val workspaceWithQuotesAndSpaces = "/sdcard/MaLing/my 'quoted' workspace"
        val cacheDir = "/data/user/0/cn.adgry.maling/cache"
        val rootfs = "/data/user/0/cn.adgry.maling/files/ubuntu"
        val proot = "/data/user/0/cn.adgry.maling/files/proot-bin/proot"
        val userCmd = "ls -la '/home/user/workspace' && echo \"it's ok\""

        val argv = PRootUbuntu.buildProotExecCommand(
            prootPath = proot,
            rootfsPath = rootfs,
            workspacePath = workspaceWithQuotesAndSpaces,
            cacheDirPath = cacheDir,
            command = userCmd,
        )

        assertEquals(proot, argv[0])
        assertFalse("Must invoke proot directly without outer sh -c", argv[0] == "sh" || argv[0].endsWith("/bash"))
        assertTrue(argv.contains("-0"))
        val rIdx = argv.indexOf("-r")
        assertTrue(rIdx >= 0 && argv[rIdx + 1] == rootfs)
        val wIdx = argv.indexOf("-w")
        assertTrue(wIdx >= 0 && argv[wIdx + 1] == "/root/workspace")

        val bindArgs = argv.windowed(2).filter { it[0] == "-b" }.map { it[1] }
        assertTrue(bindArgs.contains("/dev"))
        assertTrue(bindArgs.contains("/proc"))
        assertTrue(bindArgs.contains("/sys"))
        assertTrue(bindArgs.contains("/sdcard"))
        assertTrue(bindArgs.contains("$workspaceWithQuotesAndSpaces:/root/workspace"))
        assertTrue(bindArgs.contains("$workspaceWithQuotesAndSpaces:/home/user/workspace"))

        val envIdx = argv.indexOf("/usr/bin/env")
        assertTrue(envIdx >= 0)
        assertEquals("-i", argv[envIdx + 1])
        assertTrue(argv.contains("HOME=/root"))
        assertTrue(argv.any { it.startsWith("PATH=") })
        assertTrue(argv.contains("TERM=xterm-256color"))
        assertTrue(argv.contains("LANG=C.UTF-8"))

        val tail = argv.takeLast(3)
        assertEquals(listOf("/bin/bash", "-c", userCmd), tail)
    }

    @Test
    fun termuxProotProbeCommandSelectsValidUsrBinaryWithoutOuterShell() {
        val tmpDir = Files.createTempDirectory("maling_termux_probe_test").toFile()
        try {
            val usrDir = File(tmpDir, "usr").apply { mkdirs() }
            val binDir = File(usrDir, "bin").apply { mkdirs() }
            val prootPath = "/data/user/0/cn.adgry.maling/files/proot-bin/proot"

            assertNull(TermuxRuntime.buildProotProbeCommand(prootPath, usrDir))

            val shBin = File(binDir, "sh").apply { writeText("stub") }
            assertEquals(
                listOf(prootPath, "-r", usrDir.absolutePath, "-b", "/dev", "-b", "/proc", "-b", "/system", "/bin/sh", "-c", "true"),
                TermuxRuntime.buildProotProbeCommand(prootPath, usrDir),
            )

            File(binDir, "true").apply { writeText("stub") }
            assertEquals(
                listOf(prootPath, "-r", usrDir.absolutePath, "-b", "/dev", "-b", "/proc", "-b", "/system", "/bin/true"),
                TermuxRuntime.buildProotProbeCommand(prootPath, usrDir),
            )

            shBin.delete()
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
