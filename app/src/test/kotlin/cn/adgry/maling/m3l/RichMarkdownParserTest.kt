package cn.adgry.maling.m3l

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RichMarkdownParserTest {

    @Test
    fun parsesAllFiveGitHubCalloutTypesCaseInsensitively() {
        val types = listOf("NOTE", "tip", "Important", "WARNING", "caution")
        for (rawType in types) {
            val md = "> [!$rawType]\n> 第一行说明\n> 第二行补充"
            val segments = splitContent(md)
            assertEquals("Expected 1 callout segment for $rawType", 1, segments.size)
            assertEquals(ContentType.CALLOUT, segments[0].type)
            assertEquals(rawType.uppercase(), segments[0].info)
            assertEquals("第一行说明\n第二行补充", segments[0].content)
        }
    }

    @Test
    fun preservesNormalBlockquotesAndInlineCalloutBody() {
        val normalQuote = "> 普通引用内容\n> 继续引用"
        val quoteSegments = splitContent(normalQuote)
        assertEquals(1, quoteSegments.size)
        assertEquals(ContentType.QUOTE, quoteSegments[0].type)
        assertEquals("普通引用内容\n继续引用", quoteSegments[0].content)

        val inlineCallout = "> [!TIP] 一句话提示\n> 补充详情"
        val inlineSegments = splitContent(inlineCallout)
        assertEquals(1, inlineSegments.size)
        assertEquals(ContentType.CALLOUT, inlineSegments[0].type)
        assertEquals("TIP", inlineSegments[0].info)
        assertEquals("一句话提示\n补充详情", inlineSegments[0].content)
    }

    @Test
    fun parsesClosedDetailsSummaryAndPreservesFencedCodeImmunity() {
        val md = """
            前文段落。

            <details>
            <summary>查看推导步骤</summary>

            1. 先求导
            2. 代入边界条件

            </details>

            ```html
            <details>
            <summary>代码块里的示例</summary>
            不要被当成折叠卡片
            </details>
            ```
        """.trimIndent()

        val segments = splitContent(md)
        val detailsSegs = segments.filter { it.type == ContentType.DETAILS }
        assertEquals("Only non-fenced <details> should parse as DETAILS", 1, detailsSegs.size)
        assertEquals("查看推导步骤", detailsSegs[0].info)
        assertTrue(detailsSegs[0].content.contains("1. 先求导"))

        val codeSegs = segments.filter { it.type == ContentType.CODE_BLOCK }
        assertEquals(1, codeSegs.size)
        assertTrue(codeSegs[0].content.contains("<details>"))
    }

    @Test
    fun stabilizesStreamingUnclosedDetailsGracefully() {
        // 1. Mid-stream partial <summary> without closing tag: hold back partial tag cleanly
        val midSummary = "导语。\n\n<details>\n<summary>正在输出"
        val heldBack = stabilizeStreamingMarkdown(midSummary)
        assertFalse("Partial unclosed <summary> should not leak raw tag", heldBack.contains("<summary>"))
        assertTrue("Leading prose remains visible", heldBack.contains("导语。"))

        // 2. Closed <summary> + streaming body without </details>: auto-closed so DETAILS card renders live
        val openBody = "导语。\n\n<details>\n<summary>展开日志</summary>\n第一条日志"
        val stabilized = stabilizeStreamingMarkdown(openBody)
        val segments = splitContent(stabilized, allowUnclosedCodeFence = true)
        val details = segments.firstOrNull { it.type == ContentType.DETAILS }
        assertTrue("Streaming unclosed <details> must still produce DETAILS segment", details != null)
        assertEquals("展开日志", details?.info)
        assertTrue(details?.content.orEmpty().contains("第一条日志"))
    }

    @Test
    fun supportsNestedMarkdownCodeAndLatexInsideCalloutAndDetails() {
        val md = """
            > [!IMPORTANT]
            > 公式 ${"$"}E = mc^2${"$"} 与 **加粗重点**。

            <details>
            <summary>含代码与公式</summary>

            内联公式 ${"$"}a^2 + b^2 = c^2${"$"}

            ```kotlin
            fun demo() = "</details>"
            ```

            </details>
        """.trimIndent()

        val topSegments = splitContent(md)
        val callout = topSegments.first { it.type == ContentType.CALLOUT }
        val nestedInCallout = splitContent(callout.content)
        assertTrue(
            "Nested inline LaTeX inside callout must split cleanly",
            nestedInCallout.any { it.type == ContentType.LATEX_INLINE },
        )

        val details = topSegments.first { it.type == ContentType.DETAILS }
        assertEquals("含代码与公式", details.info)
        val nestedInDetails = splitContent(details.content)
        assertTrue(
            "Nested fenced code containing </details> must remain intact inside DETAILS",
            nestedInDetails.any { it.type == ContentType.CODE_BLOCK && it.content.contains("</details>") },
        )
        assertTrue(
            "Nested inline LaTeX inside details must split cleanly",
            nestedInDetails.any { it.type == ContentType.LATEX_INLINE },
        )
    }

    @Test
    fun splitsDirectlyAdjacentConsecutiveCalloutsIntoDistinctBlocks() {
        val md = "> [!TIP]\n> a\n> [!WARNING]\n> b"
        val segments = splitContent(md)
        assertEquals("Expected 2 distinct CALLOUT segments", 2, segments.size)
        assertEquals(ContentType.CALLOUT, segments[0].type)
        assertEquals("TIP", segments[0].info)
        assertEquals("a", segments[0].content)
        assertEquals(ContentType.CALLOUT, segments[1].type)
        assertEquals("WARNING", segments[1].info)
        assertEquals("b", segments[1].content)
    }

    @Test
    fun splitsBareQuoteSeparatedConsecutiveCalloutsWithTrimmedBodies() {
        val md = "> [!TIP]\n> a\n>\n> [!WARNING]\n> b"
        val segments = splitContent(md)
        assertEquals("Expected 2 distinct CALLOUT segments across bare '>' separator", 2, segments.size)
        assertEquals(ContentType.CALLOUT, segments[0].type)
        assertEquals("TIP", segments[0].info)
        assertEquals("a", segments[0].content)
        assertEquals(ContentType.CALLOUT, segments[1].type)
        assertEquals("WARNING", segments[1].info)
        assertEquals("b", segments[1].content)
    }

    @Test
    fun stabilizesStreamingUnclosedDetailsWithUnclosedCodeFenceBeforeClosingTag() {
        val backtickStreaming = "<details><summary>代码演示</summary>\n```kotlin\nval x = 1"
        val backtickStabilized = stabilizeStreamingMarkdown(backtickStreaming)
        val closeFenceIdx = backtickStabilized.indexOf("\n```")
        val closeDetailsIdx = backtickStabilized.indexOf("</details>")
        assertTrue("Expected closing backtick fence before </details>: $backtickStabilized", closeFenceIdx in 0 until closeDetailsIdx)

        val backtickSegments = splitContent(backtickStabilized, allowUnclosedCodeFence = true)
        assertEquals("Expected single DETAILS segment", 1, backtickSegments.size)
        assertEquals(ContentType.DETAILS, backtickSegments[0].type)
        assertEquals("代码演示", backtickSegments[0].info)
        val nestedBacktick = splitContent(backtickSegments[0].content)
        val codeSeg = nestedBacktick.firstOrNull { it.type == ContentType.CODE_BLOCK }
        assertTrue("Expected nested CODE_BLOCK inside stabilized DETAILS", codeSeg != null)
        assertEquals("kotlin", codeSeg!!.info)
        assertTrue("Expected code body preserved without </details>", codeSeg.content.contains("val x = 1") && !codeSeg.content.contains("</details>"))

        val tildeStreaming = "<details><summary>脚本</summary>\n~~~~sh\necho hi"
        val tildeStabilized = stabilizeStreamingMarkdown(tildeStreaming)
        val closeTildeIdx = tildeStabilized.indexOf("\n~~~~")
        val closeTildeDetailsIdx = tildeStabilized.indexOf("</details>")
        assertTrue("Expected closing tilde fence before </details>: $tildeStabilized", closeTildeIdx in 0 until closeTildeDetailsIdx)
        val tildeSegments = splitContent(tildeStabilized, allowUnclosedCodeFence = true)
        assertEquals(ContentType.DETAILS, tildeSegments.single().type)
        val nestedTildeCode = splitContent(tildeSegments.single().content).single { it.type == ContentType.CODE_BLOCK }
        assertEquals("sh", nestedTildeCode.info)
        assertTrue(!nestedTildeCode.content.contains("</details>"))
    }
}
