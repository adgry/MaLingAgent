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
}
