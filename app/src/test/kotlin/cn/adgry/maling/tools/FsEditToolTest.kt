package cn.adgry.maling.tools

import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.agent.ToolsetProfileId
import cn.adgry.maling.agent.ToolsetProfiles
import cn.adgry.maling.util.DebugLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

class FsEditToolTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun singleExactReplacementUpdatesFileAtomicallyAndReportsLineDelta() {
        val ws = tmp.newFolder("ws_single")
        val dataDir = tmp.newFolder("priv_single")
        val target = File(ws, "src/App.kt").apply {
            parentFile?.mkdirs()
            writeText("fun greet() {\n    println(\"old\")\n}\n", Charsets.UTF_8)
        }

        val res = BuiltinTools.editFileCore(
            rawPath = "src/App.kt",
            oldText = "    println(\"old\")",
            newText = "    println(\"new line 1\")\n    println(\"new line 2\")",
            replaceAll = false,
            wsRoot = ws,
            appDataDir = dataDir,
        )

        assertTrue("Expected OK confirmation, got: $res", res.startsWith("OK（工作区: src/App.kt"))
        assertTrue("Expected +2 / -1 delta, got: $res", res.contains("+2 / -1 行"))
        assertTrue("Expected 1 replacement, got: $res", res.contains("替换 1 处"))
        assertEquals(
            "fun greet() {\n    println(\"new line 1\")\n    println(\"new line 2\")\n}\n",
            target.readText(Charsets.UTF_8),
        )
        assertTrue("No leftover temp files", target.parentFile!!.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun replaceAllReplacesEveryOccurrenceAndReportsAggregatedDelta() {
        val ws = tmp.newFolder("ws_all")
        val dataDir = tmp.newFolder("priv_all")
        val target = File(ws, "config.txt").apply {
            writeText("mode=alpha\nhost=alpha.local\nfallback=alpha\n", Charsets.UTF_8)
        }

        val res = BuiltinTools.editFileCore(
            rawPath = "config.txt",
            oldText = "alpha",
            newText = "beta",
            replaceAll = true,
            wsRoot = ws,
            appDataDir = dataDir,
        )

        assertTrue(res.startsWith("OK（工作区: config.txt"))
        assertTrue("Expected +3 / -3 delta, got: $res", res.contains("+3 / -3 行"))
        assertTrue("Expected 3 replacements, got: $res", res.contains("替换 3 处"))
        assertEquals("mode=beta\nhost=beta.local\nfallback=beta\n", target.readText(Charsets.UTF_8))
    }

    @Test
    fun ambiguousMultipleMatchesRejectedWhenReplaceAllIsFalse() {
        val ws = tmp.newFolder("ws_ambig")
        val dataDir = tmp.newFolder("priv_ambig")
        val original = "val a = 1\nval b = 1\n"
        val target = File(ws, "dup.kt").apply { writeText(original, Charsets.UTF_8) }

        val res = BuiltinTools.editFileCore(
            rawPath = "dup.kt",
            oldText = "= 1",
            newText = "= 2",
            replaceAll = false,
            wsRoot = ws,
            appDataDir = dataDir,
        )

        assertTrue("Expected ambiguous match error, got: $res", res.contains("匹配到 2 处"))
        assertTrue(res.contains("replace_all=true"))
        assertEquals(original, target.readText(Charsets.UTF_8))
    }

    @Test
    fun zeroMatchEmptyOldTextMissingDirectoryBinaryAndOversizedRejected() {
        val ws = tmp.newFolder("ws_err")
        val dataDir = tmp.newFolder("priv_err")
        val textFile = File(ws, "notes.md").apply { writeText("hello world", Charsets.UTF_8) }
        val subDir = File(ws, "folder").apply { mkdirs() }
        val binFile = File(ws, "bin.dat").apply { writeBytes(byteArrayOf(0x41, 0x00, 0x42, 0x43)) }
        val hugeFile = File(ws, "huge.txt")
        FileOutputStream(hugeFile).use { fos ->
            val chunk = ("a".repeat(4095) + "\n").toByteArray(Charsets.UTF_8)
            var written = 0L
            while (written <= BuiltinTools.MAX_EDIT_FILE_BYTES + 4096L) {
                fos.write(chunk)
                written += chunk.size
            }
        }

        val noMatch = BuiltinTools.editFileCore("notes.md", "nonexistent", "x", false, ws, dataDir)
        assertTrue(noMatch.contains("未找到匹配的 old_text"))

        val emptyOld = BuiltinTools.editFileCore("notes.md", "", "x", false, ws, dataDir)
        assertTrue(emptyOld.startsWith("ERROR:"))

        val missing = BuiltinTools.editFileCore("missing.md", "a", "b", false, ws, dataDir)
        assertTrue(missing.startsWith("ERROR:"))

        val dirErr = BuiltinTools.editFileCore(subDir.name, "a", "b", false, ws, dataDir)
        assertTrue(dirErr.startsWith("ERROR:"))

        val binErr = BuiltinTools.editFileCore(binFile.name, "A", "B", false, ws, dataDir)
        assertTrue("Binary file must be rejected, got: $binErr", binErr.contains("二进制"))

        val hugeErr = BuiltinTools.editFileCore(hugeFile.name, "a", "b", false, ws, dataDir)
        assertTrue("Oversized file must be rejected, got: $hugeErr", hugeErr.contains("2MB"))
        assertTrue(textFile.exists())
    }

    @Test
    fun pathTraversalAndPrivateDataDirAndProcBlocked() {
        val ws = tmp.newFolder("ws_sec")
        val dataDir = tmp.newFolder("priv_sec")
        val secretFile = File(dataDir, "shared_prefs/secret.xml").apply {
            parentFile?.mkdirs()
            writeText("<map><string name=\"k\">v</string></map>", Charsets.UTF_8)
        }

        val relEscape = BuiltinTools.editFileCore("../escape.txt", "a", "b", false, ws, dataDir)
        assertTrue(relEscape.startsWith("ERROR:"))

        val privAccess = BuiltinTools.editFileCore(secretFile.absolutePath, "v", "pwn", false, ws, dataDir)
        assertTrue(privAccess.startsWith("ERROR:"))
        assertEquals("<map><string name=\"k\">v</string></map>", secretFile.readText(Charsets.UTF_8))

        val procAccess = BuiltinTools.editFileCore("/proc/self/environ", "PATH", "X", false, ws, dataDir)
        assertTrue(procAccess.startsWith("ERROR:"))
    }

    @Test
    fun computeEditLineDeltaHandlesDeletionNoOpAndPrefixSuffixTrim() {
        assertEquals(0 to 0, BuiltinTools.computeEditLineDelta("same\nline", "same\nline", 1))
        assertEquals(0 to 1, BuiltinTools.computeEditLineDelta("delete me", "", 1))
        assertEquals(1 to 1, BuiltinTools.computeEditLineDelta("head\nold\ntail", "head\nnew\ntail", 1))
        assertEquals(4 to 2, BuiltinTools.computeEditLineDelta("a", "b\nc", 2))
    }

    @Test
    fun fsEditRegisteredInBuiltinToolsAndProfilesWithoutStaleDescription() {
        val tool = BuiltinTools.fsEdit
        assertEquals("fs_edit", tool.name)
        assertEquals(ToolDef.Risk.MEDIUM, tool.risk)
        assertTrue(BuiltinTools.all.any { it.name == "fs_edit" })

        val stalePattern = Regex("shizuku|devcodex|moirania|\\broot\\b", RegexOption.IGNORE_CASE)
        assertFalse(stalePattern.containsMatchIn(tool.description))

        assertTrue("fs_edit" in ToolsetProfiles.of(ToolsetProfileId.LIGHT_OFFICE).tools)
        assertTrue("fs_edit" in ToolsetProfiles.of(ToolsetProfileId.DEV_CODING).tools)
        assertFalse("fs_edit" in ToolsetProfiles.of(ToolsetProfileId.CHAT_ONLY).tools)
    }

    @Test
    fun debugLogFlushCompletesCleanlyUnderQueueSaturation() {
        val logDir = tmp.newFolder("debug_log_test")
        try {
            DebugLog.initForTest(logDir, async = true)
            repeat(320) { idx ->
                DebugLog.i("Flood", "message_$idx")
            }
            val t0 = System.currentTimeMillis()
            DebugLog.flush(timeoutMs = 1500L)
            val elapsed = System.currentTimeMillis() - t0
            assertTrue("DebugLog.flush should complete swiftly, took ${elapsed}ms", elapsed < 1400L)
            assertTrue(DebugLog.readRecent().isNotEmpty())
        } finally {
            DebugLog.initForTest(null, async = false)
        }
    }
}
