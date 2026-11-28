package cn.adgry.maling.data

import cn.adgry.maling.preview.DiagramPreviewRenderer
import cn.adgry.maling.ui.components.detectMissingRuntimeHint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64

class FileCheckpointAndDiagramTest {

    // ============ A5: FileCheckpointRepo Capture, Rollback, Traversal & LRU ============

    @Test
    fun captureAndRollbackRestoresExactExistingFileBytes() {
        val tmpDir = Files.createTempDirectory("maling_cp_restore").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val cpDir = File(tmpDir, "checkpoints")
            val repo = FileCheckpointRepo(cpDir)

            val target = File(wsRoot, "src/app.kt").apply {
                parentFile?.mkdirs()
                writeText("package demo\nfun main() = println(\"你好世界\")\n", Charsets.UTF_8)
            }
            val originalBytes = target.readBytes()

            val cp = repo.captureBeforeChange(wsRoot, "src/app.kt", "fs_write", sessionId = "sess-1")
            assertNotNull(cp)
            cp!!
            assertTrue(cp.existedBefore)
            assertEquals("src/app.kt", cp.relPath)
            assertEquals("fs_write", cp.toolName)
            assertEquals("sess-1", cp.sessionId)
            assertEquals(originalBytes.size.toLong(), cp.sizeBefore)
            assertTrue(cp.snapshotFileName.endsWith(".snap"))
            assertEquals(String(originalBytes, Charsets.UTF_8), repo.readBeforeContent(cp.id))

            // Simulate agent overwriting file
            target.writeText("package demo\n// broken change\nfun main() = error(\"boom\")\n", Charsets.UTF_8)

            val diff = repo.diffAgainstCurrent(wsRoot, cp.id)
            assertNotNull(diff)
            assertTrue(diff!!.added >= 2)
            assertTrue(diff.removed >= 1)

            // Reload from disk via a fresh repo instance to verify index.json persistence
            val reloadedRepo = FileCheckpointRepo(cpDir)
            assertEquals(1, reloadedRepo.list("sess-1").size)
            assertEquals(0, reloadedRepo.list("other-session").size)

            val rollbackRes = reloadedRepo.rollback(wsRoot, cp.id)
            assertTrue("Rollback should succeed: ${rollbackRes.exceptionOrNull()}", rollbackRes.isSuccess)
            assertArrayEquals(originalBytes, target.readBytes())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun captureNonExistentFileAndRollbackDeletesNewlyCreatedFile() {
        val tmpDir = Files.createTempDirectory("maling_cp_newfile").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val repo = FileCheckpointRepo(File(tmpDir, "checkpoints"))

            val cp = repo.captureBeforeChange(wsRoot, "generated/report.md", "fs_write", sessionId = "s2")
            assertNotNull(cp)
            cp!!
            assertFalse(cp.existedBefore)
            assertEquals(0L, cp.sizeBefore)
            assertEquals("", cp.snapshotFileName)
            assertNull(repo.readBeforeContent(cp.id))

            val created = File(wsRoot, "generated/report.md").apply {
                parentFile?.mkdirs()
                writeText("# Title\nLine 1\nLine 2\n", Charsets.UTF_8)
            }
            assertTrue(created.isFile)

            val diff = repo.diffAgainstCurrent(wsRoot, cp.id)
            assertNotNull(diff)
            assertEquals(3, diff!!.added)
            assertEquals(0, diff.removed)

            val res = repo.rollback(wsRoot, cp.id)
            assertTrue("Rollback of new file should succeed: ${res.exceptionOrNull()}", res.isSuccess)
            assertFalse("Rollback must delete newly created file", created.exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun captureAndRollbackRejectPathTraversalAndSiblingPrefixEscape() {
        val tmpDir = Files.createTempDirectory("maling_cp_sec").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val siblingDir = File(tmpDir, "workspace_evil").apply { mkdirs() }
            val secret = File(siblingDir, "secret.txt").apply { writeText("keep-safe") }
            val outside = File(tmpDir, "evil.txt").apply { writeText("outside") }
            val cpDir = File(tmpDir, "checkpoints")
            val repo = FileCheckpointRepo(cpDir)

            assertNull(repo.captureBeforeChange(wsRoot, "../evil.txt", "fs_write"))
            assertNull(repo.captureBeforeChange(wsRoot, "sub/../../evil.txt", "fs_write"))
            assertNull(repo.captureBeforeChange(wsRoot, "../workspace_evil/secret.txt", "fs_write"))
            assertNull(repo.captureBeforeChange(wsRoot, "/etc/passwd", "fs_write"))
            assertNull(repo.captureBeforeChange(wsRoot, siblingDir.absolutePath + "/secret.txt", "fs_write"))
            assertNull(repo.captureBeforeChange(wsRoot, "", "fs_write"))
            assertNull(repo.captureBeforeChange(wsRoot, ".", "fs_write"))
            assertNull(repo.captureBeforeChange(wsRoot, "a\u0000b.txt", "fs_write"))

            // Even if index.json were tampered to contain ../evil.txt, rollback MUST refuse!
            cpDir.mkdirs()
            File(cpDir, FileCheckpointRepo.INDEX_FILE_NAME).writeText(
                """
                [
                  {
                    "id": "tampered-1",
                    "relPath": "../evil.txt",
                    "toolName": "fs_write",
                    "existedBefore": false,
                    "sizeBefore": 0,
                    "timestamp": 1000,
                    "sessionId": "s",
                    "snapshotFileName": "",
                    "note": ""
                  }
                ]
                """.trimIndent(),
                Charsets.UTF_8,
            )
            val res = repo.rollback(wsRoot, "tampered-1")
            assertTrue("Tampered traversal rollback must fail", res.isFailure)
            assertTrue(res.exceptionOrNull() is SecurityException)
            assertTrue("Outside file must remain untouched", outside.isFile)
            assertTrue("Sibling secret must remain untouched", secret.isFile)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun binaryAndOversizedFilesAreSkippedCleanlyWithMetadataNote() {
        val tmpDir = Files.createTempDirectory("maling_cp_skip").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val repo = FileCheckpointRepo(
                checkpointsDir = File(tmpDir, "checkpoints"),
                maxSingleFileBytes = 1024L,
            )

            val binFile = File(wsRoot, "image.png").apply {
                writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x00, 0x00, 0x0D))
            }
            val cpBin = repo.captureBeforeChange(wsRoot, "image.png", "fs_write")
            assertNotNull(cpBin)
            assertTrue(cpBin!!.existedBefore)
            assertTrue(cpBin.snapshotSkipped)
            assertEquals("", cpBin.snapshotFileName)
            assertTrue(cpBin.note.isNotBlank())
            assertNull(repo.readBeforeContent(cpBin.id))
            assertTrue(repo.rollback(wsRoot, cpBin.id).isFailure)
            assertTrue(binFile.isFile)

            val bigFile = File(wsRoot, "big.txt").apply {
                writeText("a".repeat(2048), Charsets.UTF_8)
            }
            val cpBig = repo.captureBeforeChange(wsRoot, "big.txt", "fs_write")
            assertNotNull(cpBig)
            assertTrue(cpBig!!.snapshotSkipped)
            assertTrue(cpBig.note.isNotBlank())
            assertNull(repo.diffAgainstCurrent(wsRoot, cpBig.id))
            assertTrue(bigFile.isFile)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun lruEvictionEnforcesCheckpointCountAndByteCapAndDeleteClearWork() {
        val tmpDir = Files.createTempDirectory("maling_cp_lru").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val cpDir = File(tmpDir, "checkpoints")
            val repo = FileCheckpointRepo(
                checkpointsDir = cpDir,
                maxCheckpoints = 3,
                maxTotalBytes = 4096L,
            )

            val ids = mutableListOf<String>()
            for (i in 1..5) {
                val f = File(wsRoot, "file_$i.txt").apply { writeText("content-$i\n") }
                val cp = repo.captureBeforeChange(wsRoot, f.name, "fs_write")!!
                ids.add(cp.id)
                Thread.sleep(2)
            }

            val remaining = repo.list()
            assertEquals(3, remaining.size)
            assertEquals("file_5.txt", remaining[0].relPath)
            assertEquals("file_4.txt", remaining[1].relPath)
            assertEquals("file_3.txt", remaining[2].relPath)
            assertNull("Evicted checkpoint snapshot must not be readable", repo.readBeforeContent(ids[0]))
            val snapFiles = cpDir.listFiles { f -> f.name.endsWith(".snap") } ?: emptyArray()
            assertEquals(3, snapFiles.size)

            // Byte budget eviction test
            val byteRepo = FileCheckpointRepo(
                checkpointsDir = File(tmpDir, "cp_bytes"),
                maxCheckpoints = 20,
                maxTotalBytes = 1500L,
            )
            for (i in 1..4) {
                val f = File(wsRoot, "chunk_$i.txt").apply { writeText("x".repeat(600)) }
                byteRepo.captureBeforeChange(wsRoot, f.name, "fs_write")
            }
            val byteList = byteRepo.list()
            assertTrue("Total retained checkpoints must fit inside byte budget", byteList.size <= 2)

            assertTrue(repo.delete(remaining[0].id))
            assertEquals(2, repo.list().size)
            repo.clearAll()
            assertTrue(repo.list().isEmpty())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ A5: computeUnifiedDiff ============

    @Test
    fun computeUnifiedDiffHandlesAdditionsRemovalsContextIdenticalEmptyAndTruncation() {
        // Identical & empty
        val bothEmpty = FileCheckpointRepo.computeUnifiedDiff("", "")
        assertEquals(0, bothEmpty.added)
        assertEquals(0, bothEmpty.removed)
        assertTrue(bothEmpty.lines.isEmpty())
        assertFalse(bothEmpty.truncated)

        val identical = FileCheckpointRepo.computeUnifiedDiff("a\nb\nc\n", "a\nb\nc\n")
        assertEquals(0, identical.added)
        assertEquals(0, identical.removed)
        assertTrue(identical.lines.isEmpty())

        // Additions from empty
        val fromEmpty = FileCheckpointRepo.computeUnifiedDiff("", "line1\nline2\n")
        assertEquals(2, fromEmpty.added)
        assertEquals(0, fromEmpty.removed)
        assertTrue(fromEmpty.lines.all { it.kind == DiffLine.Kind.ADD })
        assertEquals(listOf(1, 2), fromEmpty.lines.map { it.newLineNo })

        // Removals to empty
        val toEmpty = FileCheckpointRepo.computeUnifiedDiff("old1\nold2\n", "")
        assertEquals(0, toEmpty.added)
        assertEquals(2, toEmpty.removed)
        assertTrue(toEmpty.lines.all { it.kind == DiffLine.Kind.REMOVE })
        assertEquals(listOf(1, 2), toEmpty.lines.map { it.oldLineNo })

        // Mixed change with context windowing
        val before = (1..15).joinToString("\n") { "line $it" }
        val after = (1..15).joinToString("\n") { if (it == 8) "line 8 MODIFIED" else "line $it" }
        val windowed = FileCheckpointRepo.computeUnifiedDiff(before, after, contextLines = 2)
        assertEquals(1, windowed.added)
        assertEquals(1, windowed.removed)
        assertFalse(windowed.truncated)
        // Lines 6, 7 (context) + -8 + +8 + lines 9, 10 (context) => 6 lines total
        assertEquals(6, windowed.lines.size)
        assertEquals(6, windowed.lines.first().oldLineNo)
        assertEquals(10, windowed.lines.last().newLineNo)
        assertTrue(windowed.lines.any { it.kind == DiffLine.Kind.REMOVE && it.text == "line 8" })
        assertTrue(windowed.lines.any { it.kind == DiffLine.Kind.ADD && it.text == "line 8 MODIFIED" })

        // Truncation preserves full added/removed counts
        val bigBefore = (1..30).joinToString("\n") { "old $it" }
        val bigAfter = (1..30).joinToString("\n") { "new $it" }
        val trunc = FileCheckpointRepo.computeUnifiedDiff(bigBefore, bigAfter, maxLines = 10)
        assertEquals(30, trunc.added)
        assertEquals(30, trunc.removed)
        assertEquals(10, trunc.lines.size)
        assertTrue(trunc.truncated)
    }

    // ============ A3: DiagramPreviewRenderer SVG Sanitization, Offline Mermaid & Sandbox Command ============

    @Test
    fun sanitizeSvgStripsXssScriptsEventHandlersDangerousUrisAndForeignObject() {
        val maliciousSvg = """
            <!DOCTYPE svg [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <svg viewBox="0 0 100 100" onload="alert(1)" ONCLICK='steal()'>
              <script>alert('xss')</script>
              <SCRIPT type="text/javascript">fetch('https://evil.test')</SCRIPT>
              <foreignObject width="100" height="100"><body xmlns="http://www.w3.org/1999/xhtml"><script>alert(2)</script></body></foreignObject>
              <a xlink:href="javascript:alert(3)" href="java&#x09;script:alert(4)">
                <rect x="10" y="10" width="40" height="40" fill="#2563EB" onmouseover=alert(5) style="background:url(javascript:alert(6))"/>
              </a>
              <image href="https://tracker.example/pixel.png" width="10" height="10"/>
              <text x="20" y="70">Safe Label</text>
            </svg>
        """.trimIndent()

        val cleaned = DiagramPreviewRenderer.sanitizeSvg(maliciousSvg)
        assertFalse("Must strip <script>", cleaned.contains("<script", ignoreCase = true))
        assertFalse("Must strip <foreignObject>", cleaned.contains("foreignObject", ignoreCase = true))
        assertFalse("Must strip <!DOCTYPE/<!ENTITY", cleaned.contains("DOCTYPE", ignoreCase = true))
        assertFalse("Must strip onload=", cleaned.contains("onload=", ignoreCase = true))
        assertFalse("Must strip onclick=", cleaned.contains("onclick=", ignoreCase = true))
        assertFalse("Must strip onmouseover=", cleaned.contains("onmouseover=", ignoreCase = true))
        assertFalse("Must strip javascript: URI", cleaned.contains("javascript:", ignoreCase = true))
        assertFalse("Must strip entity-obfuscated javascript:", cleaned.contains("java&#x09;script:", ignoreCase = true))
        assertFalse("Must strip external tracker URL", cleaned.contains("https://tracker.example", ignoreCase = true))
        assertTrue("Must preserve valid <svg>", cleaned.contains("<svg"))
        assertTrue("Must preserve valid <rect>", cleaned.contains("<rect"))
        assertTrue("Must preserve valid <text>", cleaned.contains("Safe Label"))
    }

    @Test
    fun offlineMermaidHtmlSupportsFlowchartSequencePieWithZeroExternalCdnLinks() {
        val diagrams = listOf(
            """
            flowchart TD
              subgraph 移动端
                A[用户输入] -->|发送| B{需要工具?}
                B -->|是| C((沙箱执行))
                B -->|否| D(直接回复)
              end
              C -.-> D
            """.trimIndent(),
            """
            sequenceDiagram
              actor U as 用户
              participant A as MaLingAgent
              U->>A: 生成图表
              A-->>U: 返回离线 SVG
              Note right of A: 全程无外网请求
            """.trimIndent(),
            """
            pie title 耗时分布
              "推理" : 65
              "工具" : 25
              "渲染" : 10
            """.trimIndent(),
        )

        for (src in diagrams) {
            for (dark in listOf(false, true)) {
                val html = DiagramPreviewRenderer.renderMermaidHtml(src, darkTheme = dark)
                assertTrue(html.contains("<!doctype html>", ignoreCase = true))
                assertTrue("Must include strict offline CSP", html.contains("default-src 'none'"))
                assertFalse("Offline HTML must have ZERO http:// links", html.contains("http://", ignoreCase = true))
                assertFalse("Offline HTML must have ZERO https:// links", html.contains("https://", ignoreCase = true))
                assertTrue("Must embed offline flowchart renderer", html.contains("renderFlowchart"))
                assertTrue("Must embed offline sequence renderer", html.contains("renderSequence"))
                assertTrue("Must embed offline pie renderer", html.contains("renderPie"))
                assertTrue("Must keep zoom controls and diagram subtitle", html.contains("btn-zout") && html.contains("btn-zreset") && html.contains("btn-zin") && html.contains("ml-subtitle"))
                assertFalse("Must NOT render duplicate inner HTML source toggle button", html.contains("btn-src"))
                assertFalse("Must NOT render duplicate inner HTML copy button", html.contains("btn-copy"))
            }
        }

        // SVG viewer toolbar must also omit duplicate source/copy buttons
        val svgHtml = DiagramPreviewRenderer.renderSvgHtml("<svg viewBox=\"0 0 10 10\"><rect width=\"10\" height=\"10\"/></svg>", darkTheme = true)
        assertFalse("SVG viewer must NOT render duplicate source toggle button", svgHtml.contains("btn-src"))
        assertFalse("SVG viewer must NOT render duplicate copy button", svgHtml.contains("btn-copy"))
        assertTrue("SVG viewer must keep zoom controls", svgHtml.contains("btn-zout") && svgHtml.contains("btn-zreset") && svgHtml.contains("btn-zin"))

        // </script> injection inside Mermaid label must be safely Base64-encoded and never break out of <script>
        val breakAttempt = "flowchart TD\nA[\"</script><script>alert(1)</script>\"] --> B[OK]"
        val safeHtml = DiagramPreviewRenderer.renderMermaidHtml(breakAttempt, darkTheme = true)
        assertFalse("Raw </script><script> must never appear in HTML", safeHtml.contains("</script><script>alert(1)"))
    }

    @Test
    fun missingRuntimeHintDetectsExit127AndMissingInterpreters() {
        val pyHint = detectMissingRuntimeHint("python", "ERROR: 沙箱未安装 python3/python")
        assertNotNull("Missing python3 must produce actionable hint", pyHint)
        assertTrue(pyHint!!.contains("终端") && pyHint.contains("扩展"))

        val sandboxPrefixedPyHint = detectMissingRuntimeHint("py", "[sandbox|app权限] ERROR: 沙箱未安装 python3/python")
        assertNotNull(sandboxPrefixedPyHint)

        val nodeHint = detectMissingRuntimeHint("js", "ERROR: 沙箱未安装 node")
        assertNotNull(nodeHint)
        assertTrue(nodeHint!!.contains("Node.js"))

        val exit127Hint = detectMissingRuntimeHint("bash", "sh: 1: foo: command not found\n(exit=127)")
        assertNotNull(exit127Hint)
        assertTrue(exit127Hint!!.contains("终端"))

        assertNull("Normal stdout must not trigger missing-runtime hint", detectMissingRuntimeHint("python", "Hello, world!\n42"))
        assertNull("Blank output must not trigger missing-runtime hint", detectMissingRuntimeHint("bash", "   "))
    }

    @Test
    fun runnableLanguageDetectionAndSandboxCommandPreventShellInjection() {
        // Runnable languages
        for (lang in listOf("python", "py", "PYTHON3", "sh", "bash", "zsh", "shell", "js", "javascript", "node")) {
            assertTrue("Expected runnable: $lang", DiagramPreviewRenderer.isRunnableLanguage(lang))
        }
        // Non-runnable languages
        for (lang in listOf("kotlin", "java", "rust", "html", "svg", "mermaid", "markdown", "")) {
            assertFalse("Expected non-runnable: $lang", DiagramPreviewRenderer.isRunnableLanguage(lang))
        }

        val nastyPayload = """
            echo 'single quote' && "double" $(id) `whoami`; rm -rf /
            EOF
            __ML_B64__
            print("中文🚀\n换行")
        """.trimIndent()
        val expectedB64 = Base64.getEncoder().encodeToString(nastyPayload.toByteArray(StandardCharsets.UTF_8))

        val pyCmd = DiagramPreviewRenderer.buildSandboxRunCommand("python", nastyPayload)
        val shCmd = DiagramPreviewRenderer.buildSandboxRunCommand("bash", nastyPayload)
        val jsCmd = DiagramPreviewRenderer.buildSandboxRunCommand("js", nastyPayload)

        assertNotNull(pyCmd)
        assertNotNull(shCmd)
        assertNotNull(jsCmd)

        for (cmd in listOf(pyCmd!!, shCmd!!, jsCmd!!)) {
            assertTrue("Command must carry exact base64 payload", cmd.contains("'$expectedB64'"))
            assertFalse("Raw rm -rf must never appear in shell command", cmd.contains("rm -rf"))
            assertFalse("Raw whoami backtick must never appear", cmd.contains("`whoami`"))
            assertFalse("Raw $(id) must never appear", cmd.contains("\$(id)"))
            assertFalse("Raw newline must never appear in shell command", cmd.contains('\n'))
        }

        assertNull(DiagramPreviewRenderer.buildSandboxRunCommand("kotlin", "fun main() {}"))
        assertNull(DiagramPreviewRenderer.buildSandboxRunCommand("python", "   \n  "))
    }
}
