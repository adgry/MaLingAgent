package cn.adgry.maling.preview

import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ChatExportRendererTest {

    @Test
    fun escapeHtmlAndMarkdownBlockAllXssVectorsAndUnsafeSchemes() {
        val maliciousTitle = """<script>alert("xss")</script> & 'demo'"""
        val maliciousContent = """
            # Title <img src=x onerror=alert(1)>

            Click [evil](javascript:alert(1)) or [data](data:text/html,<script>alert(2)</script>) or [safe](https://example.com/docs).

            > Quote with <svg onload=alert(3)>

            ```html
            <script>window.pwned = true;</script>
            ```

            Inline `<b>raw</b>` and **bold <script>x</script>**.
        """.trimIndent()

        val msg = Message(
            id = "m1",
            role = "assistant",
            content = maliciousContent,
            model = "gpt-6-luna",
            timestamp = 1_730_000_000_000L,
        )

        val html = ChatExportRenderer.renderMessageHtml(
            title = maliciousTitle,
            message = msg,
            options = ChatExportOptions(theme = ExportHtmlTheme.PAPER),
        )

        assertFalse("Must never contain raw <script tags", html.contains("<script", ignoreCase = true))
        assertFalse("Must never contain raw <img tags", html.contains("<img ", ignoreCase = true))
        assertFalse("Must never contain raw <svg tags", html.contains("<svg ", ignoreCase = true))
        assertFalse("Must never emit javascript: href", html.contains("href=\"javascript:", ignoreCase = true))
        assertFalse("Must never emit data: href", html.contains("href=\"data:", ignoreCase = true))

        assertTrue(html.contains("&lt;script&gt;alert(&quot;xss&quot;)&lt;/script&gt;"))
        assertTrue(html.contains("&#39;demo&#39;"))
        assertTrue(html.contains("<span class=\"unsafe-link\">evil</span>"))
        assertTrue(html.contains("<span class=\"unsafe-link\">data</span>"))
        assertTrue(html.contains("<a href=\"https://example.com/docs\" rel=\"noopener noreferrer\">safe</a>"))
        assertTrue(html.contains("<code class=\"inline-code\">&lt;b&gt;raw&lt;/b&gt;</code>"))
    }

    @Test
    fun generatedHtmlContainsZeroExternalUrlsOrScriptsAcrossAllThemes() {
        val session = ChatSession(
            id = "sess-clean",
            title = "离线架构讨论",
            modelId = "deepseek-v4-1-flash-1017",
            messages = listOf(
                Message(id = "u1", role = "user", content = "帮我画一个对照表", timestamp = 1_730_000_000_000L),
                Message(
                    id = "a1",
                    role = "assistant",
                    model = "deepseek-v4-1-flash-1017",
                    content = """
                        | 方案 | 离线 | 体积 |
                        | --- | :---: | ---: |
                        | 原生 PrintManager | 是 | 0KB |
                        | 第三方 SDK | 是 | 25MB |

                        - [x] 支持 A4 打印
                        - [ ] 外部字体 CDN
                    """.trimIndent(),
                    outputTokens = 128,
                    totalMs = 1400,
                    timestamp = 1_730_000_002_000L,
                ),
            ),
        )

        for (theme in ExportHtmlTheme.entries) {
            val html = ChatExportRenderer.renderSessionHtml(
                session = session,
                options = ChatExportOptions(theme = theme),
            )
            assertFalse("Theme $theme must not embed http:// URLs", html.contains("http://"))
            assertFalse("Theme $theme must not embed https:// URLs", html.contains("https://"))
            assertFalse("Theme $theme must not embed <script>", html.contains("<script", ignoreCase = true))
            assertFalse("Theme $theme must not embed @import", html.contains("@import"))
            assertTrue("Must include @page print rule", html.contains("@page"))
            assertTrue("Must render GFM table", html.contains("<table>") && html.contains("<th>方案</th>"))
            assertTrue("Must render task checkboxes", html.contains("☑") && html.contains("☐"))
        }
    }

    @Test
    fun thinkingAndToolSummaryTogglesControlExportedSections() {
        val session = ChatSession(
            id = "sess-tools",
            title = "代码调试",
            modelId = "deepseek-v4-1-flash-1017",
            summary = "已定位并发锁问题",
            messages = listOf(
                Message(id = "u1", role = "user", content = "检查 Main.kt 为什么卡死"),
                Message(
                    id = "a1",
                    role = "assistant",
                    model = "deepseek-v4-1-flash-1017",
                    thinking = "先读取源码并排查重入锁顺序",
                    thinkingMs = 2300,
                    toolCalls = listOf(ToolCall(id = "tc1", name = "fs_read", argsJson = """{"path":"Main.kt"}""")),
                    content = "已确认是嵌套锁死锁，建议调整锁粒度。",
                ),
                Message(
                    id = "t1",
                    role = "tool",
                    toolCallId = "tc1",
                    toolName = "fs_read",
                    toolStatus = ToolStatus.DONE,
                    toolResult = "fun main() { /* ok */ }",
                    toolMs = 42,
                ),
            ),
        )

        val minimalHtml = ChatExportRenderer.renderSessionHtml(
            session = session,
            options = ChatExportOptions(includeThinking = false, includeToolSummary = false),
        )
        assertFalse(minimalHtml.contains("先读取源码并排查重入锁顺序"))
        assertFalse(minimalHtml.contains("工具调用摘要"))
        assertFalse(minimalHtml.contains("fs_read"))
        assertTrue(minimalHtml.contains("已确认是嵌套锁死锁"))
        assertTrue(minimalHtml.contains("已定位并发锁问题"))

        val fullHtml = ChatExportRenderer.renderSessionHtml(
            session = session,
            options = ChatExportOptions(includeThinking = true, includeToolSummary = true),
        )
        assertTrue(fullHtml.contains("思考过程"))
        assertTrue(fullHtml.contains("先读取源码并排查重入锁顺序"))
        assertTrue(fullHtml.contains("工具调用摘要 (1)"))
        assertTrue(fullHtml.contains("<code>fs_read</code>"))
        assertTrue(fullHtml.contains("完成 · 42ms"))
    }

    @Test
    fun singleMessageVsMultiTurnExportAndSanitization() {
        val m1 = Message(id = "u1", role = "user", content = "第一轮提问", imagePaths = listOf("photo_01.jpg"))
        val m2 = Message(id = "a1", role = "assistant", model = "gpt-6-luna", content = "第一轮回答")
        val m3 = Message(id = "u2", role = "user", content = "第二轮追问")
        val m4 = Message(id = "a2", role = "assistant", model = "gpt-6-luna", content = "第二轮回答")
        val session = ChatSession(id = "s-multi", title = "多轮研究", messages = listOf(m1, m2, m3, m4))

        val sessionHtml = ChatExportRenderer.renderSessionHtml(session)
        assertTrue(sessionHtml.contains("消息数：4"))
        assertTrue(sessionHtml.contains("第一轮提问"))
        assertTrue(sessionHtml.contains("photo_01.jpg"))
        assertTrue(sessionHtml.contains("第二轮回答"))

        val singleHtml = ChatExportRenderer.renderMessageHtml("精选回答", m4)
        assertTrue(singleHtml.contains("精选回答"))
        assertTrue(singleHtml.contains("第二轮回答"))
        assertFalse(singleHtml.contains("第一轮提问"))

        // Markdown & JSON helpers
        val md = ChatExportRenderer.renderSessionMarkdown(session)
        assertTrue(md.contains("# 多轮研究") && md.contains("第二轮回答"))
        val json = ChatExportRenderer.renderMessageJson(m4)
        assertTrue(json.contains("\"id\": \"a2\"") && json.contains("第二轮回答"))

        // Share card markdown stripping preserves snake_case identifiers
        val plain = ChatExportRenderer.stripMarkdownForCard("## 配置 `my_var_name`\n- [x] **完成** [文档](https://a.b)")
        assertTrue(plain.contains("my_var_name"))
        assertTrue(plain.contains("☑ 完成 文档"))
        assertFalse(plain.contains("**"))

        // Filename sanitization resists traversal & special characters
        assertEquals("passwd.html", ChatExportRenderer.sanitizeExportFileName("../../etc/passwd", "html"))
        assertEquals("maling_export.png", ChatExportRenderer.sanitizeExportFileName("   /\\..  ", ".png"))
        assertEquals("项目复盘_v2.md", ChatExportRenderer.sanitizeExportFileName("项目复盘: v2?", "md"))
    }

    @Test
    fun deeplyNestedBlockquotesAreCappedAndNeverStackOverflow() {
        val hostile = ">".repeat(3000) + " deep <script>alert(1)</script>"
        val html = ChatExportRenderer.markdownToSafeHtml(hostile)

        val quoteOpenCount = Regex("<blockquote>").findAll(html).count()
        assertEquals(ChatExportRenderer.MAX_QUOTE_DEPTH, quoteOpenCount)
        assertTrue(html.contains("deep &lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(html.contains("<script", ignoreCase = true))
    }

    @Test
    fun darkThemePrintMediaQueryResetsLightCssVariablesAndAllowsCardPagination() {
        val session = ChatSession(
            id = "sess-dark-print",
            title = "暗夜主题打印回归测试",
            messages = listOf(
                Message(id = "u1", role = "user", content = "请输出多页分析"),
                Message(id = "a1", role = "assistant", content = "段落\n\n".repeat(40)),
            ),
        )
        val html = ChatExportRenderer.renderSessionHtml(
            session = session,
            options = ChatExportOptions(theme = ExportHtmlTheme.DARK),
        )

        val printIdx = html.indexOf("@media print")
        assertTrue("HTML must contain @media print block", printIdx >= 0)
        val printBlock = html.substring(printIdx)
        assertTrue("Print block must reset --bg to light", printBlock.contains("--bg: #FFFFFF"))
        assertTrue("Print block must reset --card to light", printBlock.contains("--card: #FFFFFF"))
        assertTrue("Print block must reset --user-card to light", printBlock.contains("--user-card: #EEF2FF"))
        assertTrue("Print block must reset --text to dark ink", printBlock.contains("--text: #111827"))
        assertTrue("Print block must reset --code-bg to light", printBlock.contains("--code-bg: #F8FAFC"))

        val msgCardRule = Regex("\\.msg-card\\s*\\{[^}]*}").find(html)?.value.orEmpty()
        assertFalse("Long .msg-card must NOT set break-inside: avoid", msgCardRule.contains("break-inside"))
    }

    @Test
    fun sanitizeExportFileNamePreservesSuffixAfterLongTitleTruncation() {
        val longTitle = "这是一个非常非常非常非常非常非常非常非常长的会话标题用来验证后缀不会截断冲突"
        val fileA = ChatExportRenderer.sanitizeExportFileName(longTitle, "html", suffix = "sess01_12345")
        val fileB = ChatExportRenderer.sanitizeExportFileName(longTitle, "html", suffix = "sess02_67890")

        assertTrue("File A must keep suffix: $fileA", fileA.endsWith("_sess01_12345.html"))
        assertTrue("File B must keep suffix: $fileB", fileB.endsWith("_sess02_67890.html"))
        assertFalse("Long titles with distinct suffixes must not collide", fileA == fileB)

        val safeSuffix = ChatExportRenderer.sanitizeExportFileName("report", "png", suffix = "../evil/99")
        assertFalse(safeSuffix.contains(".."))
        assertFalse(safeSuffix.contains("/"))
        assertTrue(safeSuffix.endsWith(".png"))
    }

    @Test
    fun shareCardThemesExposeExactClaudePalettes() {
        val parchment = ChatExportRenderer.resolveShareCardPalette(ShareCardTheme.PARCHMENT)
        assertEquals("#FAF9F5", parchment.outerBgHex)
        assertEquals("#FFFFFF", parchment.cardBgHex)
        assertEquals("#E5E1D6", parchment.cardStrokeHex)
        assertEquals("#B85635", parchment.accentHex)
        assertEquals("#141413", parchment.titleHex)

        val charcoal = ChatExportRenderer.resolveShareCardPalette(ShareCardTheme.CHARCOAL)
        assertEquals("#1F1E1D", charcoal.outerBgHex)
        assertEquals("#262624", charcoal.cardBgHex)
        assertEquals("#3E3D3A", charcoal.cardStrokeHex)
        assertEquals("#D97757", charcoal.accentHex)
        assertEquals("#ECEBE6", charcoal.titleHex)

        val amoled = ChatExportRenderer.resolveShareCardPalette(ShareCardTheme.AMOLED)
        assertEquals("#000000", amoled.outerBgHex)
        assertEquals("#121210", amoled.cardBgHex)
        assertEquals("#D97757", amoled.accentHex)
    }

    @Test
    fun exportHtmlPaperAndDarkThemesMatchClaudeCssTokens() {
        val session = ChatSession(
            id = "sess-claude-css",
            title = "Claude 配色校验",
            messages = listOf(Message(id = "u1", role = "user", content = "测试")),
        )
        val paperHtml = ChatExportRenderer.renderSessionHtml(
            session = session,
            options = ChatExportOptions(theme = ExportHtmlTheme.PAPER),
        )
        assertTrue(paperHtml.contains("--bg: #FAF9F5"))
        assertTrue(paperHtml.contains("--accent: #B85635"))
        assertTrue(paperHtml.contains("--text: #141413"))

        val darkHtml = ChatExportRenderer.renderSessionHtml(
            session = session,
            options = ChatExportOptions(theme = ExportHtmlTheme.DARK),
        )
        assertTrue(darkHtml.contains("--bg: #1F1E1D"))
        assertTrue(darkHtml.contains("--card: #262624"))
        assertTrue(darkHtml.contains("--accent: #D97757"))
        assertTrue(darkHtml.contains("--text: #ECEBE6"))
    }

    @Test
    fun resolveSafeWorkspaceCardFileSanitizesTraversalAndEnforcesContainment() {
        val tempWs = Files.createTempDirectory("maling_card_ws_test").toFile()
        try {
            val expectedExportsDir = File(tempWs, "exports").canonicalFile
            val expectedPrefix = expectedExportsDir.path.trimEnd(File.separatorChar) + File.separator

            for (rawTitle in listOf("../../etc/passwd", "dir/sub:name?bad*", "   /\\..  ", "码灵架构评审")) {
                val resolved = ChatExportRenderer.resolveSafeWorkspaceCardFile(
                    workspaceDir = tempWs,
                    title = rawTitle,
                    suffix = "12345",
                ).getOrThrow()
                assertTrue("Must stay inside exports/: ${resolved.path}", resolved.path.startsWith(expectedPrefix))
                assertTrue("Must end with _card.png: ${resolved.name}", resolved.name.endsWith("_card.png"))
                assertFalse("Must not contain traversal: ${resolved.name}", resolved.name.contains(".."))
            }
        } finally {
            tempWs.deleteRecursively()
        }
    }
}
