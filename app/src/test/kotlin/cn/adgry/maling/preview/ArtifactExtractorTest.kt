package cn.adgry.maling.preview

import cn.adgry.maling.data.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactExtractorTest {

    @Test
    fun extractsAllFiveKindsWithListPrefixedFencesAndSkipsNoiseAndUserTurns() {
        val longMarkdown = """
            # 产品架构说明

            本节介绍核心模块的数据流与离线安全边界，确保零网络泄露与高性能交互。
            系统包含存储层、沙箱预览层与智能体执行引擎三个核心组件，并支持完整的本地持久化回滚。
        """.trimIndent()

        val substantialKotlin = (1..10).joinToString("\n") { idx ->
            "fun step$idx(x: Int): Int = x + $idx"
        }

        val messages = listOf(
            Message(
                id = "u1",
                role = "user",
                content = "```html\n<h1>User code must be ignored</h1>\n```",
                timestamp = 1000L,
            ),
            Message(
                id = "a1",
                role = "assistant",
                content = buildString {
                    appendLine("好的，给你几个产物：")
                    appendLine("- ```html")
                    appendLine("  <!doctype html><html><head><title>销售大盘</title></head><body><h1>Dashboard</h1></body></html>")
                    appendLine("  ```")
                    appendLine("1. ```svg")
                    appendLine("   <svg viewBox=\"0 0 100 100\"><title>系统徽标</title><circle cx=\"50\" cy=\"50\" r=\"40\"/></svg>")
                    appendLine("   ```")
                    appendLine("> ```mermaid")
                    appendLine("> flowchart TD")
                    appendLine(">   A[开始] --> B[完成]")
                    appendLine("> ```")
                    appendLine("~~~markdown")
                    appendLine(longMarkdown)
                    appendLine("~~~")
                    appendLine("```kotlin")
                    appendLine(substantialKotlin)
                    appendLine("```")
                    appendLine("短代码片段（不足 8 行应忽略）：")
                    appendLine("```python")
                    appendLine("print('hi')")
                    appendLine("```")
                    appendLine("短 Markdown（无标题且不足 200 字应忽略）：")
                    appendLine("```md")
                    appendLine("普通一句话备注。")
                    appendLine("```")
                },
                timestamp = 2000L,
            ),
            Message(
                id = "t1",
                role = "tool",
                content = "```html\n<html><body>Tool output ignored</body></html>\n```",
                timestamp = 2500L,
            ),
        )

        val artifacts = ArtifactExtractor.extractFromMessages(messages)
        assertEquals(5, artifacts.size)

        assertEquals(ArtifactKind.HTML, artifacts[0].kind)
        assertEquals("销售大盘", artifacts[0].title)
        assertTrue(artifacts[0].content.contains("<h1>Dashboard</h1>"))

        assertEquals(ArtifactKind.SVG, artifacts[1].kind)
        assertEquals("系统徽标", artifacts[1].title)

        assertEquals(ArtifactKind.MERMAID, artifacts[2].kind)
        assertEquals("Mermaid 流程图", artifacts[2].title)

        assertEquals(ArtifactKind.MARKDOWN, artifacts[3].kind)
        assertEquals("产品架构说明", artifacts[3].title)

        assertEquals(ArtifactKind.CODE, artifacts[4].kind)
        assertEquals("kotlin", artifacts[4].language)
        assertTrue(artifacts[4].title.contains("step1"))
    }

    @Test
    fun assignsSequentialVersionNumbersPerGroupAndGeneratesSafeFileNames() {
        val messages = listOf(
            Message(
                id = "m1",
                role = "assistant",
                content = "```html\n<html><head><title>营收看板 v1</title></head><body>V1</body></html>\n```",
                timestamp = 1000L,
            ),
            Message(
                id = "m2",
                role = "assistant",
                content = "```html\n<html><head><title>营收看板 v2</title></head><body>V2</body></html>\n```",
                timestamp = 2000L,
            ),
            Message(
                id = "m3",
                role = "assistant",
                content = "```html title=\"营收看板 v3\"\n<html><body>V3</body></html>\n```",
                timestamp = 3000L,
            ),
        )

        val artifacts = ArtifactExtractor.extractFromMessages(messages)
        assertEquals(3, artifacts.size)
        assertEquals(1, artifacts[0].versionNumber)
        assertEquals(3, artifacts[0].totalVersions)
        assertEquals(2, artifacts[1].versionNumber)
        assertEquals(3, artifacts[1].totalVersions)
        assertEquals(3, artifacts[2].versionNumber)
        assertEquals(3, artifacts[2].totalVersions)
        assertEquals(artifacts[0].groupKey, artifacts[1].groupKey)
        assertEquals(artifacts[0].groupKey, artifacts[2].groupKey)

        val fn1 = ArtifactExtractor.suggestedFileName(artifacts[0])
        val fn2 = ArtifactExtractor.suggestedFileName(artifacts[1])
        val fn3 = ArtifactExtractor.suggestedFileName(artifacts[2])
        assertEquals("营收看板.html", fn1)
        assertEquals("营收看板_v2.html", fn2)
        assertEquals("营收看板_v3.html", fn3)

        val evilFn = ArtifactExtractor.suggestedFileName(
            artifacts[2].copy(title = "../../evil/secret.html"),
        )
        assertEquals("secret_v3.html", evilFn)
        assertFalse("Filename must never contain traversal", evilFn.contains("..") || evilFn.contains("/") || evilFn.contains("\\"))
    }

    @Test
    fun buildPreviewHtmlEnforcesOfflineZeroCdnZeroUnsafeInlineAndRandomNonceCspAcrossAllKinds() {
        val htmlArtifact = ChatArtifact(
            id = "h1",
            groupKey = "HTML:demo",
            title = "交互原型",
            kind = ArtifactKind.HTML,
            language = "html",
            content = """
                <!doctype html>
                <html>
                <head>
                  <meta http-equiv="Content-Security-Policy" content="default-src * 'unsafe-inline'">
                  <link rel="stylesheet" href="https://assets.example.invalid/lib/style.min.css">
                  <script src="https://scripts.example.invalid/lib/app.min.js"></script>
                  <style>body { color: #333; background: url(https://evil.example/bg.png); }</style>
                </head>
                <body>
                  <div style="color: red; padding: 8px;">Hello</div>
                  <img src="https://evil.example/pixel.png">
                  <iframe src="https://evil.example/frame"></iframe>
                  <script>console.log("offline-ok");</script>
                </body>
                </html>
            """.trimIndent(),
            messageId = "m1",
            versionNumber = 1,
            totalVersions = 1,
            timestamp = 1L,
        )
        val svgArtifact = htmlArtifact.copy(
            id = "s1",
            kind = ArtifactKind.SVG,
            language = "svg",
            content = """<svg viewBox="0 0 80 80" onload="alert(1)"><script>alert(2)</script><a href="javascript:alert(3)"><circle cx="40" cy="40" r="30"/></a></svg>""",
        )
        val mermaidArtifact = htmlArtifact.copy(
            id = "mm1",
            kind = ArtifactKind.MERMAID,
            language = "mermaid",
            content = "flowchart LR\n  A[输入] --> B[输出]",
        )
        val mdArtifact = htmlArtifact.copy(
            id = "md1",
            kind = ArtifactKind.MARKDOWN,
            language = "markdown",
            content = "# 标题\n\n<script>alert(1)</script>\n\n[危险链接](javascript:alert(1))\n\n- 列表项 **加粗** `code`",
        )
        val codeArtifact = htmlArtifact.copy(
            id = "c1",
            kind = ArtifactKind.CODE,
            language = "kotlin",
            content = "val x = \"</script><img src=x onerror=alert(1)>\"\nprintln(x)",
        )

        val cspNonceRe = Regex("style-src 'nonce-([0-9a-f]{32})'")
        val renderedHtml1 = ArtifactExtractor.buildPreviewHtml(htmlArtifact, isDark = true)
        val renderedHtml2 = ArtifactExtractor.buildPreviewHtml(htmlArtifact, isDark = false)

        // HTML artifact hoisted inline style & nonced inline script & stripped external resources
        assertTrue("Inline style attribute must be hoisted to class", renderedHtml1.contains("ml-st-0"))
        assertFalse("Inline style= attribute must be removed", renderedHtml1.contains("style=\"color: red"))
        assertFalse("External script must be stripped", renderedHtml1.contains("scripts.example.invalid"))
        assertFalse("External stylesheet must be stripped", renderedHtml1.contains("assets.example.invalid"))
        assertFalse("External image src must be stripped", renderedHtml1.contains("evil.example"))
        assertFalse("iframe must be stripped", renderedHtml1.contains("<iframe"))
        assertTrue("Inline offline script must be preserved with nonce", renderedHtml1.contains("offline-ok"))

        val n1 = cspNonceRe.find(renderedHtml1)?.groupValues?.get(1)
        val n2 = cspNonceRe.find(renderedHtml2)?.groupValues?.get(1)
        assertNotNull(n1)
        assertNotNull(n2)
        assertFalse("Per-render CSP nonces must be random", n1 == n2)

        val allDocs = listOf(
            renderedHtml1,
            renderedHtml2,
            ArtifactExtractor.buildPreviewHtml(svgArtifact, isDark = true),
            ArtifactExtractor.buildPreviewHtml(mermaidArtifact, isDark = false),
            ArtifactExtractor.buildPreviewHtml(mdArtifact, isDark = true),
            ArtifactExtractor.buildPreviewHtml(codeArtifact, isDark = true),
        )
        for (doc in allDocs) {
            assertFalse("ZERO 'unsafe-inline' permitted", doc.contains("'unsafe-inline'", ignoreCase = true))
            assertFalse("ZERO http:// links permitted", doc.contains("http://", ignoreCase = true))
            assertFalse("ZERO https:// links permitted", doc.contains("https://", ignoreCase = true))
            assertNotNull("Every rendered artifact must carry a 128-bit CSP nonce", cspNonceRe.find(doc))
        }

        // Verify XSS escapes in SVG, Markdown, and Code outputs
        val svgHtml = allDocs[2]
        assertFalse(svgHtml.contains("onload=", ignoreCase = true))
        assertFalse(svgHtml.contains("javascript:", ignoreCase = true))

        val mdHtml = allDocs[4]
        assertFalse(mdHtml.contains("<script>alert(1)</script>"))
        assertFalse(mdHtml.contains("javascript:alert"))
        assertTrue(mdHtml.contains("<strong>加粗</strong>"))

        val codeHtml = allDocs[5]
        assertFalse(codeHtml.contains("</script><img"))
        assertTrue(codeHtml.contains("&lt;/script&gt;&lt;img"))
    }

    @Test
    fun renderMarkdownTerminatesCleanlyOnHashtagsNumberPrefixesAndSevenHashes() {
        val md = ChatArtifact(
            id = "md_hash",
            groupKey = "MARKDOWN:tags",
            title = "标签测试",
            kind = ArtifactKind.MARKDOWN,
            language = "markdown",
            content = """
                # 正常一级标题
                #hashtag
                #1 编号行
                ##
                ####### 七级非标题
                -
                1.
                正文结尾
            """.trimIndent(),
            messageId = "m_hash",
            versionNumber = 1,
            totalVersions = 1,
            timestamp = 1L,
        )

        val html = ArtifactExtractor.buildPreviewHtml(md, isDark = false)
        assertTrue("Valid heading must render", html.contains("<h1>正常一级标题</h1>"))
        assertTrue("Hashtag line must render as paragraph without hanging", html.contains("#hashtag"))
        assertTrue("#1 line must render as paragraph", html.contains("#1 编号行"))
        assertTrue("7-hash line must render as paragraph", html.contains("####### 七级非标题"))
        assertTrue("Trailing text must render", html.contains("正文结尾"))
    }

    @Test
    fun buildOfflineHtmlBlocksStyleBreakoutCommentHeadBypassRefreshAndPreservesJsTemplateStrings() {
        val trickyHtml = ChatArtifact(
            id = "h_sec",
            groupKey = "HTML:sec",
            title = "安全回归测试",
            kind = ArtifactKind.HTML,
            language = "html",
            content = """
                <!-- <head> fake comment head </head> -->
                <!doctype html>
                <html>
                <head>
                  <meta http-equiv="refresh" content="0;url=https://evil.example/redirect">
                  <style>body { background: url(data:text/html,<script>alert(1)</script>); }</style>
                </head>
                <body>
                  <div style="color:red}</style><meta http-equiv='refresh' content='0;url=https://evil.example/style'>">Breakout</div>
                  <a href="javascript:alert(1)">BadLink</a>
                  <img src=https://evil.example/unquoted.png>
                  <script>
                    const tpl = "<div style='color:blue'>keep-intact</div>";
                    document.body.insertAdjacentHTML('beforeend', tpl);
                  </script>
                </body>
                </html>
            """.trimIndent(),
            messageId = "m_sec",
            versionNumber = 1,
            totalVersions = 1,
            timestamp = 2L,
        )

        val out = ArtifactExtractor.buildPreviewHtml(trickyHtml, isDark = true)
        val cspMarker = "http-equiv=\"Content-Security-Policy\""
        val commentEnd = out.indexOf("-->")
        val cspPos = out.indexOf(cspMarker)
        assertTrue("CSP meta must exist", cspPos > 0)
        assertTrue("CSP meta must be injected into real <head> AFTER comment, not inside <!-- <head> -->", cspPos > commentEnd)

        assertFalse("Style breakout </style><meta must be neutralized", out.contains("</style><meta", ignoreCase = true))
        assertFalse("Meta refresh must be stripped", out.contains("http-equiv=\"refresh\"", ignoreCase = true))
        assertFalse("Style-hoisted refresh must be stripped", out.contains("http-equiv='refresh'", ignoreCase = true))
        assertFalse("javascript: href must be stripped", out.contains("javascript:alert", ignoreCase = true))
        assertFalse("Unquoted external src and all evil.example URLs must be stripped", out.contains("evil.example", ignoreCase = true))
        assertFalse("data:text/html CSS url must be stripped", out.contains("data:text/html", ignoreCase = true))
        assertFalse("ZERO https:// permitted", out.contains("https://", ignoreCase = true))
        assertFalse("ZERO 'unsafe-inline' permitted", out.contains("'unsafe-inline'", ignoreCase = true))

        // JS string literal inside <script> must NOT be corrupted by style="..." hoisting!
        assertTrue(
            "Inline <script> JS string containing style='color:blue' must remain intact",
            out.contains("const tpl = \"<div style='color:blue'>keep-intact</div>\";"),
        )
    }
}
