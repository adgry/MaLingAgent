package cn.adgry.maling.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class WorkspaceContentSearchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun recursiveSubstringMatchReportsLineNumbersAndOffsets() {
        val root = tmp.newFolder("ws_basic")
        File(root, "notes.md").writeText("Header line\nFind the Needle here\nfooter\n", Charsets.UTF_8)
        val nested = File(root, "src/app").apply { mkdirs() }
        File(nested, "Main.kt").writeText("fun run() {\n    val x = \"needle_value\"\n}\n", Charsets.UTF_8)
        // Hidden/checkpoint dir must be skipped
        val hidden = File(root, ".maling_checkpoints").apply { mkdirs() }
        File(hidden, "old.txt").writeText("needle should be ignored", Charsets.UTF_8)

        val result = WorkspaceContentSearch.search(workspaceRoot = root, query = "NEEDLE")
        assertFalse(result.truncated)
        assertEquals(2, result.filesScanned)
        assertEquals(2, result.hits.size)

        val first = result.hits[0]
        assertEquals("notes.md", first.relPath)
        assertEquals("notes.md", first.fileName)
        assertEquals(2, first.lineNumber)
        assertEquals("Needle", first.lineText.substring(first.matchStart, first.matchEnd))

        val second = result.hits[1]
        assertEquals("src/app/Main.kt", second.relPath)
        assertEquals("Main.kt", second.fileName)
        assertEquals(2, second.lineNumber)
        assertEquals("needle", second.lineText.substring(second.matchStart, second.matchEnd))
    }

    @Test
    fun skipsBinaryFilesByExtensionAndNullByteProbe() {
        val root = tmp.newFolder("ws_bin")
        File(root, "valid.txt").writeText("alpha token beta\n", Charsets.UTF_8)
        File(root, "image.png").writeBytes("token inside fake png".toByteArray(Charsets.UTF_8))
        File(root, "blob.custom").writeBytes(byteArrayOf(0x00, 0x01, 0x02) + "token".toByteArray(Charsets.UTF_8))

        val result = WorkspaceContentSearch.search(workspaceRoot = root, query = "token")
        assertEquals(1, result.filesScanned)
        assertEquals(1, result.hits.size)
        assertEquals("valid.txt", result.hits.single().relPath)
    }

    @Test
    fun enforcesFileByteCapAndMaxHitsTruncation() {
        val root = tmp.newFolder("ws_caps")
        val oversized = File(root, "huge.log")
        oversized.writeText("target\n".repeat(90_000), Charsets.UTF_8) // > 512 KB
        val small = File(root, "small.txt")
        small.writeText((1..25).joinToString("\n") { "line $it target" }, Charsets.UTF_8)

        val resOversized = WorkspaceContentSearch.search(
            workspaceRoot = root,
            query = "target",
            maxBytesPerFile = 512L * 1024L,
            maxHits = 10,
        )
        assertTrue(resOversized.truncated)
        assertEquals(1, resOversized.filesScanned)
        assertEquals(10, resOversized.hits.size)
        assertTrue(resOversized.hits.all { it.relPath == "small.txt" })
        assertEquals(10, resOversized.hits.last().lineNumber)
    }

    @Test
    fun supportsRegexModeAndFallsBackGracefullyOnInvalidRegex() {
        val root = tmp.newFolder("ws_regex")
        File(root, "code.kt").writeText("val id = user_42\nval literal = [unclosed\n", Charsets.UTF_8)

        val regexRes = WorkspaceContentSearch.search(
            workspaceRoot = root,
            query = "user_\\d+",
            useRegex = true,
        )
        assertFalse(regexRes.regexFallbackToLiteral)
        assertEquals(1, regexRes.hits.size)
        val hit = regexRes.hits.single()
        assertEquals("user_42", hit.lineText.substring(hit.matchStart, hit.matchEnd))

        val invalidRes = WorkspaceContentSearch.search(
            workspaceRoot = root,
            query = "[unclosed",
            useRegex = true,
        )
        assertTrue(invalidRes.regexFallbackToLiteral)
        assertEquals(1, invalidRes.hits.size)
        assertEquals(2, invalidRes.hits.single().lineNumber)
        assertEquals("[unclosed", invalidRes.hits.single().lineText.substring(invalidRes.hits.single().matchStart, invalidRes.hits.single().matchEnd))
    }

    @Test
    fun stopsEarlyWhenCancelled() {
        val root = tmp.newFolder("ws_cancel")
        for (i in 1..20) {
            File(root, "f_${i.toString().padStart(2, '0')}.txt").writeText("match_$i\n", Charsets.UTF_8)
        }

        val checks = AtomicInteger(0)
        val result = WorkspaceContentSearch.search(
            workspaceRoot = root,
            query = "match_",
            isCancelled = { checks.incrementAndGet() > 3 },
        )
        assertTrue("Expected early stop well before scanning all 20 files", result.filesScanned < 20)
    }

    @Test
    fun redosBacktrackingPatternAbortsRapidlyAndMarksTruncated() {
        val root = tmp.newFolder("ws_redos")
        File(root, "evil.txt").writeText("a".repeat(120) + "!\n", Charsets.UTF_8)

        val startMs = System.currentTimeMillis()
        val result = WorkspaceContentSearch.search(
            workspaceRoot = root,
            query = "(a+a+)+b",
            useRegex = true,
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected ReDoS guard to abort quickly, took ${elapsedMs}ms", elapsedMs < 2_000L)
        assertTrue(result.hits.isEmpty())
        assertTrue(result.truncated)
    }

    @Test
    fun buildSnippetSlicesHugeLineWithTabsPreservingExactMatchOffsets() {
        val lead = "\t".repeat(10_000) + "prefix\t"
        val token = "NEEDLE_TOKEN"
        val raw = lead + token + "\tsuffix" + "\t".repeat(10_000)
        val matchStart = lead.length
        val matchEnd = matchStart + token.length

        val (snippet, adjStart, adjEnd) = WorkspaceContentSearch.buildSnippet(raw, matchStart, matchEnd)
        assertTrue("Snippet should be bounded near 220 chars, got ${snippet.length}", snippet.length <= 222)
        assertFalse("Tabs inside snippet must be normalized to spaces", '\t' in snippet)
        assertEquals(token, snippet.substring(adjStart, adjEnd))
    }
}
