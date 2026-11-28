package cn.adgry.maling.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class WorkspaceWebInterceptorAndDetectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newWorkspace(): File = tempFolder.newFolder("workspace")

    private fun createFile(root: File, relativePath: String, content: String = "sample"): File {
        val file = File(root, relativePath)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    private fun tryCreateSymlink(link: File, target: File): Boolean = runCatching {
        link.parentFile?.mkdirs()
        Files.createSymbolicLink(link.toPath(), target.toPath())
        true
    }.getOrDefault(false)

    @Test
    fun buildVirtualUrlAndDecideForHtmlPreviewResolveWorkspaceAssetsWithChineseSpacesAndMimeTypes() {
        val ws = newWorkspace()
        val html = createFile(ws, "reports/测试 报告.html", "<h1>Hello</h1>")
        val css = createFile(ws, "styles/主题 样式.css", "body{}")
        val js = createFile(ws, "scripts/app.js", "console.log(1)")
        val png = createFile(ws, "images/图表 1.png", "png")
        val svg = createFile(ws, "images/矢量图.svg", "<svg/>")
        val plusFile = createFile(ws, "notes/c++.html", "<p>c++</p>")
        val dotsInName = createFile(ws, "notes/report..v2.html", "<p>v2</p>")

        val cases = listOf(
            html to "text/html",
            css to "text/css",
            js to "application/javascript",
            png to "image/png",
            svg to "image/svg+xml",
            plusFile to "text/html",
            dotsInName to "text/html",
        )

        for ((file, expectedMime) in cases) {
            val url = WorkspaceWebInterceptor.buildVirtualUrl(ws, file)
            assertTrue("Expected virtual URL for ${file.name}, got $url", url != null && url.startsWith("${WorkspaceWebInterceptor.VIRTUAL_ORIGIN}/"))
            assertTrue("Spaces must be encoded as %20, not +: $url", !url!!.contains(" "))

            val decision = WorkspaceWebInterceptor.decideForHtmlPreview("$url?v=42#section", ws)
            assertTrue("Expected ServeFile for $url, got $decision", decision is WorkspaceWebInterceptor.InterceptDecision.ServeFile)
            val serve = decision as WorkspaceWebInterceptor.InterceptDecision.ServeFile
            assertEquals(file.canonicalFile, serve.file)
            assertEquals(expectedMime, serve.mimeType)
        }
    }

    @Test
    fun buildVirtualUrlRejectsOutsideFilesDirectoriesAndMissingFiles() {
        val ws = newWorkspace()
        val siblingWs = tempFolder.newFolder("workspace2")
        val siblingFile = createFile(siblingWs, "secret.html", "nope")
        val outside = createFile(tempFolder.root, "outside.html", "nope")
        val missing = File(ws, "missing.html")
        val subdir = File(ws, "sub").apply { mkdirs() }

        assertNull(WorkspaceWebInterceptor.buildVirtualUrl(ws, outside))
        assertNull(WorkspaceWebInterceptor.buildVirtualUrl(ws, siblingFile))
        assertNull(WorkspaceWebInterceptor.buildVirtualUrl(ws, missing))
        assertNull(WorkspaceWebInterceptor.buildVirtualUrl(ws, ws))
        assertNull(WorkspaceWebInterceptor.buildVirtualUrl(ws, subdir))

        val symlinkLeak = File(ws, "leak.html")
        if (tryCreateSymlink(symlinkLeak, outside)) {
            assertNull(WorkspaceWebInterceptor.buildVirtualUrl(ws, symlinkLeak))
        }
    }

    @Test
    fun decideForHtmlPreviewBlocksTraversalEncodedBypassAndSymlinkEscape() {
        val ws = newWorkspace()
        createFile(ws, "sub/page.html", "<h1>ok</h1>")
        val outsideSecret = createFile(tempFolder.root, "secret.txt", "top-secret")

        val forbiddenUrls = listOf(
            "https://workspace.maling.local/../secret.txt",
            "https://workspace.maling.local/sub/../../secret.txt",
            "https://workspace.maling.local/%2e%2e/secret.txt",
            "https://workspace.maling.local/%2E%2E/secret.txt",
            "https://workspace.maling.local/%252e%252e/secret.txt",
            "https://workspace.maling.local/..%2fsecret.txt",
            "https://workspace.maling.local/..%5csecret.txt",
            "https://workspace.maling.local/%252e%252e%252fsecret.txt",
            "https://workspace.maling.local/..\\secret.txt",
            "https://workspace.maling.local/sub/page.html%00.png",
            "https://workspace.maling.local/sub/page.html\u0000.png",
            "https://workspace.maling.local/%ZZ/page.html",
            "http://workspace.maling.local/sub/page.html",
            "https://workspace.maling.local:8080/sub/page.html",
            "https://evil.com@workspace.maling.local/sub/page.html",
            "https://workspace%2emaling.local/sub/page.html",
            "https://%77orkspace.maling.local/sub/page.html",
        )

        for (url in forbiddenUrls) {
            assertEquals(
                "Expected Forbidden for $url",
                WorkspaceWebInterceptor.InterceptDecision.Forbidden,
                WorkspaceWebInterceptor.decideForHtmlPreview(url, ws),
            )
        }

        val leakFile = File(ws, "leak.txt")
        assumeTrue("Symbolic links not supported on this filesystem", tryCreateSymlink(leakFile, outsideSecret))
        assertEquals(
            WorkspaceWebInterceptor.InterceptDecision.Forbidden,
            WorkspaceWebInterceptor.decideForHtmlPreview("https://workspace.maling.local/leak.txt", ws),
        )

        val outsideDir = tempFolder.newFolder("outside_dir")
        createFile(outsideDir, "hidden.html", "hidden")
        val leakDir = File(ws, "leak_dir")
        if (tryCreateSymlink(leakDir, outsideDir)) {
            assertEquals(
                WorkspaceWebInterceptor.InterceptDecision.Forbidden,
                WorkspaceWebInterceptor.decideForHtmlPreview("https://workspace.maling.local/leak_dir/hidden.html", ws),
            )
        }
    }

    @Test
    fun decideForHtmlPreviewBlocksDangerousSchemesAndHandlesNotFoundAndPassThrough() {
        val ws = newWorkspace()
        val page = createFile(ws, "sub/index.html", "<h1>Index</h1>")

        val dangerousSchemes = listOf(
            "file:///data/data/cn.adgry.maling/files/secret.txt",
            "file:///etc/passwd",
            "content://cn.adgry.maling.fileprovider/preview_share/secret.txt",
            "javascript:alert(1)",
            "java\tscript:alert(1)",
            "ftp://example.com/archive.zip",
            "ws://example.com/live",
            "blob:file:///etc/passwd",
            "blob:data:text/html,<script>alert(1)</script>",
            "blob:ftp://example.com/archive.zip",
            "blob:filesystem:https://example.com/1",
            "blob:null",
            "",
            "   ",
        )
        for (url in dangerousSchemes) {
            assertEquals(
                "Expected Forbidden for $url",
                WorkspaceWebInterceptor.InterceptDecision.Forbidden,
                WorkspaceWebInterceptor.decideForHtmlPreview(url, ws),
            )
        }

        assertEquals(
            WorkspaceWebInterceptor.InterceptDecision.NotFound,
            WorkspaceWebInterceptor.decideForHtmlPreview("https://workspace.maling.local/", ws),
        )
        assertEquals(
            WorkspaceWebInterceptor.InterceptDecision.NotFound,
            WorkspaceWebInterceptor.decideForHtmlPreview("https://workspace.maling.local/sub", ws),
        )
        assertEquals(
            WorkspaceWebInterceptor.InterceptDecision.NotFound,
            WorkspaceWebInterceptor.decideForHtmlPreview("https://workspace.maling.local/missing.html", ws),
        )

        val offlinePassThroughUrls = listOf(
            "about:blank",
            "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8bQAAAAASUVORK5CYII=",
            "data:image/svg+xml;utf8,<svg>\n  <rect/>\n</svg>",
            "blob:https://workspace.maling.local/550e8400-e29b-41d4-a716-446655440000",
            "blob:null/550e8400-e29b-41d4-a716-446655440000",
        )
        for (url in offlinePassThroughUrls) {
            assertEquals(
                "Expected PassThrough for $url",
                WorkspaceWebInterceptor.InterceptDecision.PassThrough,
                WorkspaceWebInterceptor.decideForHtmlPreview(url, ws),
            )
        }

        val externalUrls = listOf(
            "https://cdn.example.com/echarts.min.js",
            "https://fonts.googleapis.com/css2?family=Inter",
            "http://cdn.example.com/legacy.js",
            "blob:http://cdn.example.com/550e8400-e29b-41d4-a716-446655440000",
        )
        for (url in externalUrls) {
            assertEquals(
                "Expected Forbidden by default (offline) for $url",
                WorkspaceWebInterceptor.InterceptDecision.Forbidden,
                WorkspaceWebInterceptor.decideForHtmlPreview(url, ws),
            )
            assertEquals(
                "Expected PassThrough when allowExternalNetwork=true for $url",
                WorkspaceWebInterceptor.InterceptDecision.PassThrough,
                WorkspaceWebInterceptor.decideForHtmlPreview(url, ws, allowExternalNetwork = true),
            )
        }

        // Trailing dot on virtual host must not pass through as an external host
        val trailingDotDecision = WorkspaceWebInterceptor.decideForHtmlPreview("https://workspace.maling.local./sub/index.html", ws)
        assertTrue(trailingDotDecision !is WorkspaceWebInterceptor.InterceptDecision.PassThrough)
        assertEquals(page.canonicalFile, (WorkspaceWebInterceptor.decideForHtmlPreview("HTTPS://Workspace.Maling.Local/sub/index.html", ws) as WorkspaceWebInterceptor.InterceptDecision.ServeFile).file)

        val internalAlias = File(ws, "alias.html")
        if (tryCreateSymlink(internalAlias, page)) {
            val aliasDecision = WorkspaceWebInterceptor.decideForHtmlPreview("https://workspace.maling.local/alias.html", ws)
            assertEquals(
                WorkspaceWebInterceptor.InterceptDecision.ServeFile(page.canonicalFile, "text/html"),
                aliasDecision,
            )
        }
    }

    @Test
    fun decideForOfflineOfficePreviewAllowsOnlyAboutAndDataSchemes() {
        assertEquals(
            WorkspaceWebInterceptor.InterceptDecision.PassThrough,
            WorkspaceWebInterceptor.decideForOfflineOfficePreview("about:blank"),
        )
        assertEquals(
            WorkspaceWebInterceptor.InterceptDecision.PassThrough,
            WorkspaceWebInterceptor.decideForOfflineOfficePreview("ABOUT:srcdoc"),
        )
        assertEquals(
            WorkspaceWebInterceptor.InterceptDecision.PassThrough,
            WorkspaceWebInterceptor.decideForOfflineOfficePreview("data:image/png;base64,AAAA"),
        )
        assertEquals(
            WorkspaceWebInterceptor.InterceptDecision.PassThrough,
            WorkspaceWebInterceptor.decideForOfflineOfficePreview("data:image/svg+xml;utf8,<svg>\n  <rect/>\n</svg>"),
        )

        val blocked = listOf(
            "https://cdn.example.com/echarts.min.js",
            "http://cdn.example.com/lib.js",
            "https://workspace.maling.local/index.html",
            "file:///data/local/tmp/a.html",
            "content://media/external/file/1",
            "blob:https://workspace.maling.local/123",
            "javascript:alert(1)",
            "ws://127.0.0.1:8080",
            "",
            "data:text/html\u0000<script>",
        )
        for (url in blocked) {
            assertEquals(
                "Expected Forbidden in offline office preview for $url",
                WorkspaceWebInterceptor.InterceptDecision.Forbidden,
                WorkspaceWebInterceptor.decideForOfflineOfficePreview(url),
            )
        }
    }

    @Test
    fun detectInToolCallFindsJsonArgsFileLinesContainerAndHostPaths() {
        val ws = newWorkspace()
        val demoHtml = createFile(ws, "reports/demo.html", "<h1>demo</h1>")
        val planDocx = createFile(ws, "out/plan.docx", "docx")
        val dataXlsx = createFile(ws, "data.xlsx", "xlsx")
        val slidesPptx = createFile(ws, "slides.pptx", "pptx")
        val imgPng = createFile(ws, "generated/shot.png", "png")
        val dirOnly = File(ws, "empty_dir").apply { mkdirs() }
        assertTrue(dirOnly.isDirectory)

        val outside = createFile(tempFolder.root, "outside.txt", "secret")

        val detectedFromFsWrite = WorkspaceFileDetector.detectInToolCall(
            toolName = "fs_write",
            argsJson = """{"path":"reports/demo.html","content":"ignore missing.html"}""",
            result = "OK（工作区: reports/demo.html）",
            workspaceRoot = ws,
        )
        assertEquals(listOf(demoHtml.canonicalFile), detectedFromFsWrite)

        val detectedFromMulti = WorkspaceFileDetector.detectInToolCall(
            toolName = "pipeline_run",
            argsJson = """{"out":"generated/shot.png","src":"empty_dir"}""",
            result = """
                FILE: out/plan.docx
                Generated /root/workspace/data.xlsx
                Exported /home/user/workspace/slides.pptx
                Ignored /etc/hosts and ../outside.txt and ${outside.absolutePath} and missing.md
            """.trimIndent(),
            workspaceRoot = ws,
        )
        assertEquals(
            listOf(
                imgPng.canonicalFile,
                planDocx.canonicalFile,
                dataXlsx.canonicalFile,
                slidesPptx.canonicalFile,
            ),
            detectedFromMulti,
        )
    }

    @Test
    fun detectInAssistantTextExtractsBackticksLinksContainerPathsAndRelativePathsSafely() {
        val ws = newWorkspace()
        val summaryMd = createFile(ws, "summary.md", "# Summary")
        val dataXlsx = createFile(ws, "data.xlsx", "xlsx")
        val slidesPptx = createFile(ws, "slides.pptx", "pptx")
        val chartSvg = createFile(ws, "charts/图表 1.svg", "<svg/>")
        val demoHtml = createFile(ws, "reports/demo.html", "<h1>ok</h1>")
        val notesTxt = createFile(ws, "notes.txt", "note")

        createFile(tempFolder.root, "outside.txt", "outside")
        val siblingWs = tempFolder.newFolder("workspace_other")
        createFile(siblingWs, "sibling.md", "no")
        File(ws, "only_dir").apply { mkdirs() }

        val text = """
            已完成分析，请查看 `summary.md` 和 [交互图表](charts/图表%201.svg)。
            ```html
            <div>sample code block</div>
            ```
            表格位于 /root/workspace/data.xlsx，演示文稿在 /home/user/workspace/slides.pptx。
            另外也可以打开 reports/demo.html 和 notes.txt，不要访问 /etc/hosts、../outside.txt、only_dir 或 https://example.com/summary.md。
            重复引用：./summary.md、/root/workspace/summary.md。
        """.trimIndent()

        val detected = WorkspaceFileDetector.detectInAssistantText(text, ws)
        assertEquals(
            listOf(
                summaryMd.canonicalFile,
                chartSvg.canonicalFile,
                dataXlsx.canonicalFile,
                slidesPptx.canonicalFile,
                demoHtml.canonicalFile,
                notesTxt.canonicalFile,
            ),
            detected,
        )
    }

    @Test
    fun detectDeduplicatesIgnoresSymlinkEscapeAndCapsAtMaxCount() {
        val ws = newWorkspace()
        val outside = createFile(tempFolder.root, "outside_secret.txt", "secret")
        val leak = File(ws, "leak.txt")
        val symlinkCreated = tryCreateSymlink(leak, outside)

        val files = (1..8).map { idx -> createFile(ws, "doc_$idx.md", "# $idx") }
        val text = buildString {
            append("Duplicate: `doc_1.md`, ./doc_1.md, /root/workspace/doc_1.md, /home/user/workspace/doc_1.md. ")
            if (symlinkCreated) append("Leak: `leak.txt`. ")
            for (i in 2..8) {
                append("Also `doc_$i.md` ")
            }
        }

        val cappedDefault = WorkspaceFileDetector.detectInAssistantText(text, ws)
        assertEquals(files.take(6).map { it.canonicalFile }, cappedDefault)

        val cappedTwo = WorkspaceFileDetector.detectInAssistantText(text, ws, maxCount = 2)
        assertEquals(files.take(2).map { it.canonicalFile }, cappedTwo)

        assertEquals(emptyList<File>(), WorkspaceFileDetector.detectInAssistantText(text, ws, maxCount = 0))

        // External URLs containing same filename as a workspace file must NOT trigger false detection
        assertEquals(
            emptyList<File>(),
            WorkspaceFileDetector.detectInAssistantText(
                "See https://example.com/doc_1.md and http://cdn.example.com/sub/doc_2.md and file:///tmp/doc_3.md",
                ws,
            ),
        )

        // Colon-prefixed paths, balanced-paren markdown links, and spaced container paths
        val parenMd = createFile(ws, "reports/report(1).md", "# p")
        val spacedXlsx = createFile(ws, "Q3 report.xlsx", "xlsx")
        val specialDetected = WorkspaceFileDetector.detectInAssistantText(
            "文件:doc_1.md，详情 [报表](reports/report(1).md) 以及 /root/workspace/Q3 report.xlsx。",
            ws,
        )
        assertEquals(
            listOf(files[0].canonicalFile, parenMd.canonicalFile, spacedXlsx.canonicalFile),
            specialDetected,
        )
    }

    @Test
    fun detectIgnoresMidStringUrlsAndOutOfWorkspacePrefixesInContainerAndHostPaths() {
        val ws = newWorkspace()
        createFile(ws, "summary.md", "# Summary")
        createFile(ws, "Q3 report.xlsx", "xlsx")

        val falsePositiveText = """
            External URLs:
            https://example.com/root/workspace/summary.md
            https://example.com/view?path=/root/workspace/summary.md
            https://example.com/view?path=/root/workspace/Q3 report.xlsx
            file://${ws.absolutePath}/summary.md
            file://${ws.canonicalPath}/summary.md
            file://${ws.canonicalPath}/Q3 report.xlsx
            Out-of-workspace mid-string prefixes:
            /var/backups/root/workspace/summary.md
            /var/backups/home/user/workspace/summary.md
            /var/backups/root/workspace/Q3 report.xlsx
            /var/backups${ws.canonicalPath}/summary.md
            /var/backups${ws.canonicalPath}/Q3 report.xlsx
        """.trimIndent()

        assertEquals(
            emptyList<File>(),
            WorkspaceFileDetector.detectInAssistantText(falsePositiveText, ws),
        )
        assertEquals(
            emptyList<File>(),
            WorkspaceFileDetector.detectInToolCall(
                toolName = "linux_exec",
                argsJson = "{}",
                result = falsePositiveText,
                workspaceRoot = ws,
            ),
        )
    }

    @Test
    fun detectFindsSpacedFilenameAfterEarlierExtensionlessPathOnSameLine() {
        val ws = newWorkspace()
        File(ws, "sub").mkdirs()
        val spacedXlsx = createFile(ws, "Q3 report.xlsx", "xlsx")
        val spacedDocx = createFile(ws, "final plan.docx", "docx")

        val containerLine = "在 /root/workspace/sub 目录生成了 /root/workspace/Q3 report.xlsx"
        assertEquals(
            listOf(spacedXlsx.canonicalFile),
            WorkspaceFileDetector.detectInAssistantText(containerLine, ws),
        )

        val mixedContainerLine = "在 /home/user/workspace/sub 目录生成了 /root/workspace/Q3 report.xlsx"
        assertEquals(
            listOf(spacedXlsx.canonicalFile),
            WorkspaceFileDetector.detectInAssistantText(mixedContainerLine, ws),
        )

        val hostAbsLine = "在 ${ws.absolutePath}/sub 目录生成了 ${ws.absolutePath}/final plan.docx"
        assertEquals(
            listOf(spacedDocx.canonicalFile),
            WorkspaceFileDetector.detectInAssistantText(hostAbsLine, ws),
        )

        val hostCanonLine = "在 ${ws.canonicalPath}/sub 目录生成了 ${ws.canonicalPath}/final plan.docx"
        assertEquals(
            listOf(spacedDocx.canonicalFile),
            WorkspaceFileDetector.detectInToolCall(
                toolName = "linux_exec",
                argsJson = "{}",
                result = hostCanonLine,
                workspaceRoot = ws,
            ),
        )
    }
}
