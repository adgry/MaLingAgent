package cn.adgry.maling.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PreviewSandboxAndCascadeTest {

    @Test
    fun svgFilesClassifyAsSvgAndSupportSourceToggle() {
        assertEquals(FilePreviewType.SVG, FilePreviewClassifier.classify(File("diagram.svg")))
        assertEquals(FilePreviewType.SVG, FilePreviewClassifier.classify(File("LOGO.SVG")))
        assertEquals("SVG", FilePreviewClassifier.badgeLabel(FilePreviewType.SVG, "svg"))
        assertTrue(FilePreviewClassifier.supportsSourceToggle(FilePreviewType.SVG))

        assertEquals(FilePreviewType.HTML, FilePreviewClassifier.classify(File("index.html")))
        assertEquals(FilePreviewType.HTML, FilePreviewClassifier.classify(File("page.htm")))
        assertEquals("HTML", FilePreviewClassifier.badgeLabel(FilePreviewType.HTML, "html"))
    }

    @Test
    fun decideForHtmlPreviewBlocksExternalNetworkByDefaultAndPermitsWhenOptedIn() {
        val ws = Files.createTempDirectory("maling_html_sandbox_test").toFile()
        try {
            val page = File(ws, "index.html").apply { writeText("<h1>Offline</h1>") }

            // Virtual workspace file & local offline schemes remain allowed by default
            assertEquals(
                WorkspaceWebInterceptor.InterceptDecision.ServeFile(page.canonicalFile, "text/html"),
                WorkspaceWebInterceptor.decideForHtmlPreview("https://workspace.maling.local/index.html", ws),
            )
            assertEquals(
                WorkspaceWebInterceptor.InterceptDecision.PassThrough,
                WorkspaceWebInterceptor.decideForHtmlPreview("about:blank", ws),
            )
            assertEquals(
                WorkspaceWebInterceptor.InterceptDecision.PassThrough,
                WorkspaceWebInterceptor.decideForHtmlPreview("data:image/png;base64,AAAA", ws),
            )
            assertEquals(
                WorkspaceWebInterceptor.InterceptDecision.PassThrough,
                WorkspaceWebInterceptor.decideForHtmlPreview("blob:https://workspace.maling.local/abc", ws),
            )

            // External hosts & external blob origins are BLOCKED by default (allowExternalNetwork = false)
            for (extUrl in listOf(
                "https://cdn.example.com/lib.js",
                "http://attacker.example/exfil?d=secret",
                "blob:http://cdn.example.com/abc",
            )) {
                assertEquals(
                    "External URL must be blocked by default: $extUrl",
                    WorkspaceWebInterceptor.InterceptDecision.Forbidden,
                    WorkspaceWebInterceptor.decideForHtmlPreview(extUrl, ws),
                )
                assertEquals(
                    "External URL must pass through when explicitly opted in: $extUrl",
                    WorkspaceWebInterceptor.InterceptDecision.PassThrough,
                    WorkspaceWebInterceptor.decideForHtmlPreview(extUrl, ws, allowExternalNetwork = true),
                )
            }
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun artifactExtractorHoistsInlineStyleAfterAuthorStyleAndInjectsViewportAndClaudeFallback() {
        val rawDoc = """
            <!doctype html>
            <html>
            <head>
              <title>Cascade Demo</title>
              <style>.card { color: green; }</style>
            </head>
            <body>
              <div class="card" style="color: red">Hello</div>
            </body>
            </html>
        """.trimIndent()

        val artifact = ChatArtifact(
            id = "art_cascade",
            groupKey = "HTML:cascade",
            title = "Cascade Demo",
            kind = ArtifactKind.HTML,
            language = "html",
            content = rawDoc,
            messageId = "m1",
            versionNumber = 1,
            totalVersions = 1,
            timestamp = 1L,
        )

        val lightHtml = ArtifactExtractor.buildPreviewHtml(artifact, isDark = false, amoled = false)
        val darkHtml = ArtifactExtractor.buildPreviewHtml(artifact, isDark = true, amoled = false)
        val amoledHtml = ArtifactExtractor.buildPreviewHtml(artifact, isDark = true, amoled = true)

        // Hoisted inline style (.ml-st-0) must appear AFTER author <style> block to preserve inline precedence
        val authorStylePos = lightHtml.indexOf(".card { color: green; }")
        val hoistedStylePos = lightHtml.indexOf(".ml-st-0{color: red}")
        assertTrue("Author style must be present", authorStylePos > 0)
        assertTrue("Hoisted inline style must be present", hoistedStylePos > 0)
        assertTrue(
            "Hoisted inline style must come AFTER author <style> (author=$authorStylePos, hoisted=$hoistedStylePos)",
            hoistedStylePos > authorStylePos,
        )

        // Viewport meta injected when missing
        assertTrue(
            "Viewport meta must be injected when missing",
            lightHtml.contains("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">"),
        )

        // Low-specificity Claude theme fallback tokens for Light / Dark / AMOLED
        assertTrue(lightHtml.contains(":where(html, body) { background: #FAF9F5; color: #141413; }"))
        assertTrue(darkHtml.contains(":where(html, body) { background: #262624; color: #ECEBE6; }"))
        assertTrue(amoledHtml.contains(":where(html, body) { background: #000000; color: #ECEBE6; }"))
        assertFalse(lightHtml.contains("'unsafe-inline'", ignoreCase = true))

        // Must NOT duplicate viewport meta if author already supplied one
        val withViewport = artifact.copy(
            content = "<!doctype html><html><head><meta name=\"viewport\" content=\"width=390\"></head><body>Hi</body></html>",
        )
        val renderedWithViewport = ArtifactExtractor.buildPreviewHtml(withViewport, isDark = false)
        assertEquals(1, Regex("name=\"viewport\"", RegexOption.IGNORE_CASE).findAll(renderedWithViewport).count())
    }

    @Test
    fun structuredDataAndArtifactRenderersEmitClaudeParchmentCharcoalAndAmoledTokens() {
        val jsonLight = StructuredDataPreviewRenderer.renderJsonHtml("{\"k\":1}", darkTheme = false, amoled = false).getOrThrow().html
        val jsonDark = StructuredDataPreviewRenderer.renderJsonHtml("{\"k\":1}", darkTheme = true, amoled = false).getOrThrow().html
        val jsonAmoled = StructuredDataPreviewRenderer.renderJsonHtml("{\"k\":1}", darkTheme = true, amoled = true).getOrThrow().html

        assertTrue(jsonLight.contains("#FAF9F5") && jsonLight.contains("#B85635"))
        assertTrue(jsonDark.contains("#262624") && jsonDark.contains("#D97757"))
        assertTrue(jsonAmoled.contains("#000000") && jsonAmoled.contains("#121210") && jsonAmoled.contains("#D97757"))

        val mdArt = ChatArtifact(
            id = "md_claude",
            groupKey = "MARKDOWN:claude",
            title = "Claude Note",
            kind = ArtifactKind.MARKDOWN,
            language = "markdown",
            content = "# 标题\n\n段落内容",
            messageId = "m2",
            versionNumber = 1,
            totalVersions = 1,
            timestamp = 2L,
        )
        val mdLight = ArtifactExtractor.buildPreviewHtml(mdArt, isDark = false, amoled = false)
        val mdDark = ArtifactExtractor.buildPreviewHtml(mdArt, isDark = true, amoled = false)
        val mdAmoled = ArtifactExtractor.buildPreviewHtml(mdArt, isDark = true, amoled = true)
        assertTrue(mdLight.contains("#FAF9F5") && mdLight.contains("#B85635"))
        assertTrue(mdDark.contains("#262624") && mdDark.contains("#D97757"))
        assertTrue(mdAmoled.contains("#000000") && mdAmoled.contains("#121210"))

        val codeArt = mdArt.copy(id = "code_claude", kind = ArtifactKind.CODE, language = "kotlin", content = "fun main() {}")
        val codeAmoled = ArtifactExtractor.buildPreviewHtml(codeArt, isDark = true, amoled = true)
        assertTrue(codeAmoled.contains("#000000") && codeAmoled.contains("#121210"))
    }

    @Test
    fun diagramPreviewRendererSupportsClaudeAmoledAndStaticNoToolbarSvgMode() {
        val sampleSvg = "<svg viewBox=\"0 0 100 100\"><circle cx=\"50\" cy=\"50\" r=\"40\" fill=\"#D97757\"/></svg>"

        val staticAmoled = DiagramPreviewRenderer.renderSvgHtml(
            rawSvg = sampleSvg,
            darkTheme = true,
            title = "chart.svg",
            amoled = true,
            showToolbar = false,
        )
        assertTrue("AMOLED bg must be #000000", staticAmoled.contains("--bg: #000000"))
        assertTrue("AMOLED surface must be #121210", staticAmoled.contains("--surface: #121210"))
        assertTrue("Terracotta accent must be #D97757", staticAmoled.contains("--accent: #D97757"))
        assertFalse("Static SVG mode must omit .toolbar", staticAmoled.contains("class=\"toolbar\""))
        assertFalse("Static SVG mode must omit <script>", staticAmoled.contains("<script", ignoreCase = true))
        assertFalse("Must not contain legacy GitHub slate #0D1117", staticAmoled.contains("#0D1117"))

        val lightToolbar = DiagramPreviewRenderer.renderSvgHtml(
            rawSvg = sampleSvg,
            darkTheme = false,
            amoled = false,
            showToolbar = true,
        )
        assertTrue("Light Parchment bg must be #FAF9F5", lightToolbar.contains("--bg: #FAF9F5"))
        assertTrue("Light Terracotta accent must be #B85635", lightToolbar.contains("--accent: #B85635"))
        assertTrue("Toolbar mode keeps .toolbar", lightToolbar.contains("class=\"toolbar\""))
    }

    @Test
    fun artifactExtractorHoistsAfterBodyAndFragmentStylesAndAvoidsDarkContrastInversion() {
        // 1. Fragment containing author <style> + inline style="..."
        val fragmentArtifact = ChatArtifact(
            id = "art_frag",
            groupKey = "HTML:frag",
            title = "Fragment",
            kind = ArtifactKind.HTML,
            language = "html",
            content = "<style>.box { color: green; }</style><div class=\"box\" style=\"color: red\">Hi</div>",
            messageId = "m3",
            versionNumber = 1,
            totalVersions = 1,
            timestamp = 3L,
        )
        val fragOut = ArtifactExtractor.buildPreviewHtml(fragmentArtifact, isDark = true, amoled = false)
        val fragAuthorPos = fragOut.indexOf(".box { color: green; }")
        val fragHoistedPos = fragOut.indexOf(".ml-st-0{color: red}")
        assertTrue("Fragment hoisted style must come AFTER author <style>", fragHoistedPos > fragAuthorPos && fragAuthorPos > 0)

        // 2. Full HTML doc with author <style> inside <body> AND partial body { background: #fff; } (no color)
        val partialLightDoc = """
            <!doctype html>
            <html>
            <head><title>Partial</title></head>
            <body>
              <style>body { background: #fff; } .item { color: blue; }</style>
              <p class="item" style="color: orange">Readable</p>
            </body>
            </html>
        """.trimIndent()
        val partialArtifact = fragmentArtifact.copy(id = "art_partial", content = partialLightDoc)
        val darkOut = ArtifactExtractor.buildPreviewHtml(partialArtifact, isDark = true, amoled = true)
        val bodyStylePos = darkOut.indexOf(".item { color: blue; }")
        val bodyHoistedPos = darkOut.indexOf(".ml-st-0{color: orange}")
        assertTrue("Hoisted inline style must come AFTER <body> <style>", bodyHoistedPos > bodyStylePos && bodyStylePos > 0)
        assertTrue(
            "Partial light author doc in dark mode must use neutral light fallback ink (#141413) to prevent white-on-white",
            darkOut.contains(":where(html, body) { background: #FFFFFF; color: #141413; }"),
        )
    }

    @Test
    fun workspaceWebInterceptorBlocksLoopbackAndPrivateLanEvenWhenExternalNetworkEnabled() {
        val ws = Files.createTempDirectory("maling_ssrf_html_test").toFile()
        try {
            val privateTargets = listOf(
                "http://127.0.0.1:8080/secret",
                "https://localhost/admin",
                "http://app.localhost:3000/api",
                "http://[::1]:8000/local",
                "http://192.168.1.1/router",
                "http://10.0.0.1/internal",
                "http://172.16.0.5/cluster",
                "http://169.254.169.254/latest/meta-data/",
                "http://0.0.0.0:9000/",
            )
            for (url in privateTargets) {
                assertEquals(
                    "Private/loopback target must stay Forbidden even with allowExternalNetwork=true: $url",
                    WorkspaceWebInterceptor.InterceptDecision.Forbidden,
                    WorkspaceWebInterceptor.decideForHtmlPreview(url, ws, allowExternalNetwork = true),
                )
            }
            // Public HTTPS still passes through when opted in
            assertEquals(
                WorkspaceWebInterceptor.InterceptDecision.PassThrough,
                WorkspaceWebInterceptor.decideForHtmlPreview("https://cdn.example.com/chart.js", ws, allowExternalNetwork = true),
            )
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun spreadsheetRenderGridTableClosesTheadCleanlyWhenCappedAtRowOne() {
        val rows = listOf(
            listOf("HeaderA", "HeaderB"),
            listOf("Row1A", "Row1B"),
            listOf("Row2A", "Row2B"),
        )
        // Tiny maxOutputChars triggers htmlCapped break right before rIdx == 1 (while still in <thead>)
        val (html, capped) = SpreadsheetToHtmlConverter.renderTableHtmlForTest(rows = rows, maxOutputChars = 10)
        assertTrue("Tiny maxOutputChars must cap table at row 1", capped)
        assertTrue("Must open <thead>", html.contains("<thead>"))
        assertTrue("Must close </thead> cleanly", html.contains("</thead>"))
        assertFalse("Must NOT emit stray </tbody> when <tbody> was never opened", html.contains("</tbody>"))
    }
}
