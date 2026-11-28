package cn.adgry.maling.tools

import cn.adgry.maling.agent.ToolDef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

class ToolsSecurityAndFsTest {

    @Test
    fun pathContainmentBlocksSiblingPrefixAndCanonicalTraversal() {
        val tmp = Files.createTempDirectory("maling_path_guard").toFile()
        try {
            val ws = File(tmp, "workspace").apply { mkdirs() }
            val sibling = File(tmp, "workspace_evil").apply { mkdirs() }
            val plugins = File(tmp, "plugins").apply { mkdirs() }

            assertTrue(BuiltinTools.isPathInside(ws, ws))
            assertTrue(BuiltinTools.isPathInside(File(ws, "sub/a.txt"), ws))
            assertFalse("Sibling prefix must NOT match workspace", BuiltinTools.isPathInside(File(sibling, "pwn.txt"), ws))

            val sneakyAbs = "${ws.canonicalPath}/../plugins/evil.json"
            val resolvedAbs = BuiltinTools.resolvePath(sneakyAbs, ws)
            assertEquals(File(plugins, "evil.json").canonicalPath, resolvedAbs)
            assertFalse("Canonicalized absolute traversal must NOT match workspace", BuiltinTools.isPathInside(File(resolvedAbs), ws))

            val sneakyRel = "../workspace_evil/secret.txt"
            val resolvedRel = BuiltinTools.resolvePath(sneakyRel, ws)
            assertFalse("Relative traversal must NOT match workspace", BuiltinTools.isPathInside(File(resolvedRel), ws))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun memoryKeySanitizationAllowsSafeKeysAndBlocksTraversal() {
        val memDir = Files.createTempDirectory("maling_mem_guard").toFile()
        try {
            assertEquals("general", BuiltinTools.validateMemoryKey("general").getOrThrow())
            assertEquals("用户偏好_v1.2-test", BuiltinTools.validateMemoryKey("用户偏好_v1.2-test").getOrThrow())

            val validFile = BuiltinTools.resolveMemoryFile(memDir, "user_profile").getOrThrow()
            assertTrue(BuiltinTools.isPathInside(validFile, memDir))
            assertEquals("user_profile.md", validFile.name)

            val badKeys = listOf(
                null,
                "",
                "   ",
                ".",
                "..",
                "../skills/evil/SKILL",
                "foo/bar",
                "foo\\bar",
                "a..b",
                "bad key with space",
                "cmd;id",
                "a".repeat(129),
            )
            badKeys.forEach { bad ->
                assertTrue("Expected key '$bad' to fail validation", BuiltinTools.validateMemoryKey(bad).isFailure)
                assertTrue("Expected key '$bad' to fail file resolution", BuiltinTools.resolveMemoryFile(memDir, bad).isFailure)
            }
        } finally {
            memDir.deleteRecursively()
        }
    }

    @Test
    fun advancedFsToolsPureJvmOperationsWorkSafelyAndBlockInjectionAndEscapes() {
        val base = Files.createTempDirectory("maling_advfs_test").toFile()
        val ws = File(base, "workspace").apply { mkdirs() }
        val privateDir = File(base, "private_files").apply { mkdirs() }
        File(privateDir, "secret.json").writeText("secret-token")
        try {
            // 1. fs_mkdir
            assertEquals("OK", AdvancedFsTools.mkdirPath("sub/nested", ws, privateDir))
            assertTrue(File(ws, "sub/nested").isDirectory)
            assertTrue(AdvancedFsTools.mkdirPath("../escape_dir", ws, privateDir).startsWith("ERROR:"))
            assertTrue(AdvancedFsTools.mkdirPath(File(privateDir, "pwn").absolutePath, ws, privateDir).startsWith("ERROR:"))

            // Seed files
            val notes = File(ws, "sub/notes.txt").apply {
                writeText("alpha one\nbeta \$(id) two\ngamma three\ndelta four\nepsilon five\n")
            }
            File(ws, "sub/nested/code.kt").writeText("fun hello() = println(\"beta\")\n")
            File(ws, "sub/bin.dat").writeBytes(byteArrayOf(0, 1, 2, 3, 'b'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))

            // 2. fs_head & fs_tail
            assertEquals("alpha one\nbeta \$(id) two", AdvancedFsTools.headPath("sub/notes.txt", 2, ws, privateDir))
            assertEquals("delta four\nepsilon five", AdvancedFsTools.tailPath("sub/notes.txt", 2, ws, privateDir))

            // 3. fs_wc
            val wc = AdvancedFsTools.wcPath("sub/notes.txt", ws, privateDir)
            assertTrue("Expected 5 lines and 11 words, got: $wc", wc.startsWith("5 11 ${notes.length()} notes.txt"))

            // 4. fs_stat
            val stat = AdvancedFsTools.statPath("sub/notes.txt", ws, privateDir)
            assertTrue(stat.contains("普通文件") && stat.contains("${notes.length()} 字节"))

            // 5. fs_grep (regex + invalid-regex literal fallback with shell metacharacters — pure JVM, zero shell execution, skips binary)
            val grepEscaped = AdvancedFsTools.grepPath("""\$\(id\)""", "sub", ws, privateDir)
            assertTrue("Expected regex match for \$(id), got: $grepEscaped", grepEscaped.contains("sub/notes.txt:2:"))
            assertFalse("Binary file should be skipped", grepEscaped.contains("bin.dat"))
            val grepFallback = AdvancedFsTools.grepPath("\$(id", "sub", ws, privateDir)
            assertTrue("Expected literal fallback match for unclosed regex \$(id, got: $grepFallback", grepFallback.contains("sub/notes.txt:2:"))
            val grepBeta = AdvancedFsTools.grepPath("beta", "", ws, privateDir)
            assertTrue(grepBeta.contains("sub/notes.txt:2:"))
            assertTrue(grepBeta.contains("sub/nested/code.kt:1:"))

            // 6. fs_find (glob and keyword)
            val findKt = AdvancedFsTools.findPath("*.kt", "", ws, privateDir)
            assertEquals("sub/nested/code.kt", findKt)
            val findKw = AdvancedFsTools.findPath("notes", "", ws, privateDir)
            assertTrue(findKw.contains("sub/notes.txt"))

            // 7. fs_copy
            assertEquals("OK", AdvancedFsTools.copyPath("sub/notes.txt", "copied.txt", ws, privateDir))
            assertEquals(notes.readText(), File(ws, "copied.txt").readText())
            assertTrue(AdvancedFsTools.copyPath("sub", "sub/nested/self", ws, privateDir).startsWith("ERROR:"))
            assertTrue(AdvancedFsTools.copyPath(File(privateDir, "secret.json").absolutePath, "stolen.json", ws, privateDir).startsWith("ERROR:"))

            // 8. fs_rename
            assertEquals("OK", AdvancedFsTools.renamePath("copied.txt", "renamed.txt", ws, privateDir))
            assertFalse(File(ws, "copied.txt").exists())
            assertTrue(File(ws, "renamed.txt").isFile)
            assertTrue(AdvancedFsTools.renamePath("renamed.txt", "../bad.txt", ws, privateDir).startsWith("ERROR:"))
            assertTrue(AdvancedFsTools.renamePath("renamed.txt", "a/b.txt", ws, privateDir).startsWith("ERROR:"))

            // 9. fs_move
            assertEquals("OK", AdvancedFsTools.movePath("renamed.txt", "sub/nested/moved.txt", ws, privateDir))
            assertFalse(File(ws, "renamed.txt").exists())
            assertTrue(File(ws, "sub/nested/moved.txt").isFile)
            assertTrue(AdvancedFsTools.movePath("", "sub/nested", ws, privateDir).startsWith("ERROR:"))

            // 10. fs_chmod
            assertEquals("OK", AdvancedFsTools.chmodPath("sub/nested/moved.txt", "755", ws, privateDir))
            assertTrue(AdvancedFsTools.chmodPath("sub/nested/moved.txt", "755; id", ws, privateDir).startsWith("ERROR:"))
            assertTrue(AdvancedFsTools.chmodPath("sub/nested/moved.txt", "999", ws, privateDir).startsWith("ERROR:"))
            val parsed755 = AdvancedFsTools.parseOctalPosixPermissions("0755")!!
            assertTrue(PosixFilePermission.OWNER_EXECUTE in parsed755)
            assertFalse(PosixFilePermission.OTHERS_WRITE in parsed755)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun mutatingFsToolsAndJarBuildHaveMediumRisk() {
        assertEquals(ToolDef.Risk.MEDIUM, AdvancedFsTools.fsCopy.risk)
        assertEquals(ToolDef.Risk.MEDIUM, AdvancedFsTools.fsMove.risk)
        assertEquals(ToolDef.Risk.MEDIUM, AdvancedFsTools.fsMkdir.risk)
        assertEquals(ToolDef.Risk.MEDIUM, AdvancedFsTools.fsRename.risk)
        assertEquals(ToolDef.Risk.MEDIUM, AdvancedFsTools.fsChmod.risk)
        val jarBuild = ExtraTools.all.first { it.name == "jar_build" }
        assertEquals(ToolDef.Risk.MEDIUM, jarBuild.risk)
    }

    @Test
    fun extraToolsValidatesImageFormatSampleSizeHttpUrlPackagesAndLongTimestamps() {
        // Image format strict validation
        assertEquals("webp", ExtraTools.validateImageFormat(null).getOrThrow())
        assertEquals("png", ExtraTools.validateImageFormat("PNG").getOrThrow())
        assertEquals("jpg", ExtraTools.validateImageFormat("jpg").getOrThrow())
        assertEquals("jpeg", ExtraTools.validateImageFormat("jpeg").getOrThrow())
        assertEquals("webp", ExtraTools.validateImageFormat("webp").getOrThrow())
        listOf("../../etc/passwd", "gif", "svg", "png; id", "bmp").forEach { bad ->
            assertTrue("Format '$bad' must be rejected", ExtraTools.validateImageFormat(bad).isFailure)
        }

        // inSampleSize OOM protection
        assertEquals(1, ExtraTools.calculateInSampleSize(800, 600, 2048))
        assertEquals(4, ExtraTools.calculateInSampleSize(8000, 6000, 2048))
        assertEquals(2, ExtraTools.calculateInSampleSize(4096, 2000, 2048))

        // browser_render / open_url strict HTTP(S) validation
        assertTrue(ExtraTools.validateHttpUrl("https://example.com/path?a=1").isSuccess)
        assertTrue(ExtraTools.validateHttpUrl("http://127.0.0.1:8080").isSuccess)
        listOf(
            null,
            "",
            "file:///data/user/0/cn.adgry.maling/files/secret",
            "content://com.android.contacts/contacts",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "ftp://example.com/a",
        ).forEach { bad ->
            assertTrue("URL '$bad' must be rejected", ExtraTools.validateHttpUrl(bad).isFailure)
        }

        // sandbox_pkg_install package token validation
        assertEquals(listOf("python3", "nodejs", "g++", "libssl-dev"), ExtraTools.validatePackageTokens("python3 nodejs g++ libssl-dev").getOrThrow())
        listOf("", "python; id", "--force-yes", "\$(whoami)", "a|b").forEach { bad ->
            assertTrue("Packages '$bad' must be rejected", ExtraTools.validatePackageTokens(bad).isFailure)
        }

        // calendar_add 64-bit Long timestamp parsing (overflows 32-bit Int)
        val argsJson = """{"title":"Meeting","begin_ms":1770000000000,"end_ms":1770003600000}"""
        assertEquals(1770000000000L, ExtraTools.parseLongArg(argsJson, "begin_ms"))
        assertEquals(1770003600000L, ExtraTools.parseLongArg(argsJson, "end_ms"))
        assertNull(ExtraTools.parseLongArg(argsJson, "missing"))

        // DuckDuckGo parser handles attribute order, entities, snippets, and stray %
        val html = """
            <a href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2F100%25&rut=abc" class="result__a">Test &amp; Title</a>
            <a class="result__snippet">Snippet &lt;1&gt;</a>
        """.trimIndent()
        val parsed = ExtraTools.parseDuckDuckGoHtml(html)
        assertTrue(parsed.contains("Test & Title"))
        assertTrue(parsed.contains("https://example.com/100%"))
        assertTrue(parsed.contains("Snippet <1>"))
    }

    @Test
    fun staticToolchainVerifyDrainsWithoutDeadlockAndTarHandlesLongPathsAndBlocksTraversal() {
        val (okFast, outFast) = StaticToolchain.runVerifyCommand(listOf("sh", "-c", "echo verified-ok"), timeoutSec = 5L)
        assertTrue(okFast)
        assertTrue(outFast.contains("verified-ok"))

        val (okHang, _) = StaticToolchain.runVerifyCommand(listOf("sh", "-c", "sleep 10"), timeoutSec = 1L)
        assertFalse("Hanging verify process must time out instead of deadlocking", okHang)

        // Build a small ustar tar containing: normal file, PAX 'x' long path, and '../evil' tar-slip attempt
        val tarBytes = ByteArrayOutputStream().apply {
            fun writeEntry(name: String, typeFlag: Byte, content: ByteArray) {
                val hdr = ByteArray(512)
                val nameBytes = name.toByteArray(Charsets.UTF_8)
                System.arraycopy(nameBytes, 0, hdr, 0, minOf(nameBytes.size, 100))
                val modeBytes = "0000755\u0000".toByteArray(Charsets.UTF_8)
                System.arraycopy(modeBytes, 0, hdr, 100, modeBytes.size)
                val sizeStr = "%011o\u0000".format(content.size)
                System.arraycopy(sizeStr.toByteArray(Charsets.UTF_8), 0, hdr, 124, 12)
                hdr[156] = typeFlag
                write(hdr)
                write(content)
                val pad = (512 - (content.size % 512)) % 512
                if (pad > 0) write(ByteArray(pad))
            }

            writeEntry("bin/ok.sh", '0'.code.toByte(), "echo ok\n".toByteArray())
            val longPath = "lib/" + "deep/".repeat(25) + "module.py"
            val paxLine = "path=$longPath\n"
            val paxRec = "${paxLine.toByteArray().size + 3} $paxLine"
            writeEntry("PaxHeader", 'x'.code.toByte(), paxRec.toByteArray(Charsets.UTF_8))
            writeEntry("truncated_name", '0'.code.toByte(), "x = 1\n".toByteArray())
            writeEntry("../escaped.txt", '0'.code.toByte(), "pwned".toByteArray())
            write(ByteArray(1024)) // EOF blocks
        }.toByteArray()

        val parent = Files.createTempDirectory("maling_tar_test").toFile()
        val dest = File(parent, "dest").apply { mkdirs() }
        try {
            StaticToolchain.extractTar(ByteArrayInputStream(tarBytes), dest)
            assertTrue(File(dest, "bin/ok.sh").isFile)
            val longExtracted = File(dest, "lib/" + "deep/".repeat(25) + "module.py")
            assertTrue("PAX long path entry must be extracted", longExtracted.isFile)
            assertEquals("x = 1\n", longExtracted.readText())
            assertFalse("Tar-slip entry must NOT be written outside dest", File(parent, "escaped.txt").exists())
        } finally {
            parent.deleteRecursively()
        }
    }
}
