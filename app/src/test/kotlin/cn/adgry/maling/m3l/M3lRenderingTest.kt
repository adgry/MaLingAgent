package cn.adgry.maling.m3l

import cn.adgry.maling.preview.DocxToHtmlConverter
import cn.adgry.maling.preview.SpreadsheetToHtmlConverter
import cn.adgry.maling.util.ModelPricing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.Charset

class M3lRenderingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun htmlNormalizationPreservesFencedCodeInlineCodeGenericsAndComparisons() {
        val sample = """
            Use List<String> and Map<K, V> with #include <iostream> when a < b && c > d.
            Inline code `<div>keep</div>`, `List<String>`, `#include <vector>`, `<br>` stays intact.

            ```kotlin
            val items: List<String> = emptyList()
            val map: Map<K, V> = emptyMap()
            ```

            ```html
            <div class="card"><p>Hello<br/>World</p></div>
            ```

            ```cpp
            #include <iostream>
            int main() { return 0; }
            ```
        """.trimIndent()

        // Both splitContent(raw) and normalizeHtmlToMarkdown(raw) must preserve all code & generics.
        val segments = splitContent(sample, allowUnclosedCodeFence = true)
        val codeBlocks = segments.filter { it.type == ContentType.CODE_BLOCK }
        assertEquals(3, codeBlocks.size)
        assertTrue(codeBlocks[0].content.contains("List<String>"))
        assertTrue(codeBlocks[0].content.contains("Map<K, V>"))
        assertTrue(codeBlocks[1].content.contains("<div class=\"card\"><p>Hello<br/>World</p></div>"))
        assertTrue(codeBlocks[2].content.contains("#include <iostream>"))

        val proseSegment = segments.first { it.type == ContentType.MARKDOWN }
        val normalizedProse = normalizeHtmlToMarkdown(proseSegment.content)
        assertTrue(normalizedProse.contains("List<String>"))
        assertTrue(normalizedProse.contains("Map<K, V>"))
        assertTrue(normalizedProse.contains("#include <iostream>"))
        assertTrue(normalizedProse.contains("a < b && c > d"))
        assertTrue(normalizedProse.contains("`<div>keep</div>`"))
        assertTrue(normalizedProse.contains("`List<String>`"))
        assertTrue(normalizedProse.contains("`#include <vector>`"))
        assertTrue(normalizedProse.contains("`<br>`"))

        // Direct normalizeHtmlToMarkdown across whole doc also keeps fenced code intact.
        val directNormalized = normalizeHtmlToMarkdown(sample)
        assertTrue(directNormalized.contains("<div class=\"card\"><p>Hello<br/>World</p></div>"))
        assertTrue(directNormalized.contains("#include <iostream>"))
        assertTrue(directNormalized.contains("List<String>"))

        // Real structural HTML in prose is still normalized while keeping Markwon inline tags.
        val htmlProse = "<div>Outer</div><p>Line1<br/>Line2</p><b>Bold</b><blockquote>Quote text</blockquote>"
        val cleaned = normalizeHtmlToMarkdown(htmlProse)
        assertFalse(cleaned.contains("<div>"))
        assertTrue(cleaned.contains("Outer"))
        assertTrue(cleaned.contains("Line1\nLine2"))
        assertTrue(cleaned.contains("<b>Bold</b>"))
        assertTrue(cleaned.contains("> Quote text"))
    }

    @Test
    fun gfmTableDelimiterAcceptsSingleDashAndAlignments() {
        assertTrue(isMarkdownTableDelimiter("|-|"))
        assertTrue(isMarkdownTableDelimiter("|-|-|"))
        assertTrue(isMarkdownTableDelimiter("| - | -- | --- |"))
        assertTrue(isMarkdownTableDelimiter("|:---|---:|:---:|"))
        assertTrue(isMarkdownTableDelimiter(":- | -:"))
        assertFalse(isMarkdownTableDelimiter("| |"))
        assertFalse(isMarkdownTableDelimiter("| abc | def |"))
        assertFalse(isMarkdownTableDelimiter("plain line without pipes"))

        val md = """
            | Key | Value |
            |-|-|
            | A | 1 |
            | B |
        """.trimIndent()
        val segments = splitContent(md)
        assertEquals(1, segments.size)
        assertEquals(ContentType.TABLE, segments[0].type)
    }

    @Test
    fun textMateLanguageMappingMapsShellVariantsToBundledShellGrammar() {
        assertEquals("shell", normalizeCodeLanguage("bash"))
        assertEquals("shell", normalizeCodeLanguage("sh"))
        assertEquals("shell", normalizeCodeLanguage("zsh"))
        assertEquals("shell", normalizeCodeLanguage("shell"))
        assertEquals("shell", normalizeCodeLanguage("shellscript"))
        assertEquals("shell", normalizeCodeLanguage("BASH"))
        assertEquals("powershell", normalizeCodeLanguage("pwsh"))
        assertEquals("powershell", normalizeCodeLanguage("ps1"))
        assertEquals("python", normalizeCodeLanguage("py"))
        assertEquals("kotlin", normalizeCodeLanguage("kts"))
    }

    @Test
    fun currencyExpressionsDoNotTriggerInlineLatexWhileRealMathDoes() {
        assertNull(parseInlineMath("It costs \$10 to \$20 today."))
        assertNull(parseInlineMath("Budget range is \$10-\$20 per seat."))
        assertNull(parseInlineMath("Between \$10.50 and \$20.00 USD"))
        assertNull(parseInlineMath("单价\$10，总价\$20"))
        assertTrue(tokenizeInlineLatex("Price \$10 to \$20").second.isEmpty())

        val currencySegments = splitContent("It costs \$10 to \$20 today.")
        assertEquals(1, currencySegments.size)
        assertEquals(ContentType.MARKDOWN, currencySegments[0].type)

        // Mixed currency + real math on the same line: currency stays plain, math is extracted.
        val mixed = parseInlineMath("Price is \$10, and formula \$x + 1 = 2\$ works.")
        assertNotNull(mixed)
        val mathParts = mixed!!.filter { it.isMath }
        assertEquals(1, mathParts.size)
        assertEquals("x + 1 = 2", mathParts[0].content)

        // Genuine inline math with $...$ and \(...\)
        val realMath = parseInlineMath("Einstein wrote \$E = mc^2\$ and \\(a^2 + b^2 = c^2\\).")
        assertNotNull(realMath)
        val formulas = realMath!!.filter { it.isMath }.map { it.content }
        assertEquals(listOf("E = mc^2", "a^2 + b^2 = c^2"), formulas)
    }

    @Test
    fun latexSizeCalculationAvoidsDoubleFontScale() {
        val density = 3.0f
        val systemFontScale = 1.5f
        val baseSp = 18.0f
        // Compose textSizePx = baseSp * density * systemFontScale
        val textSizePx = baseSp * density * systemFontScale
        assertEquals(baseSp, LatexBitmapRenderer.computeTeXSizeSp(textSizePx, density, systemFontScale), 0.001f)

        // With uiScale = 1.15f, Compose multiplies fontScale by 1.15f -> preserved exactly once
        val scaledPx = baseSp * density * systemFontScale * 1.15f
        assertEquals(baseSp * 1.15f, LatexBitmapRenderer.computeTeXSizeSp(scaledPx, density, systemFontScale), 0.001f)
    }

    @Test
    fun streamingKeepsCompletedTableRowsAndUnclosedMathVisible() {
        val streamingTable = "| Col1 | Col2 |\n|-|\n| r1 | v1 |\n| r2 | partial"
        val stabilized = stabilizeStreamingMarkdown(streamingTable)
        assertTrue(stabilized.contains("| r1 | v1 |"))
        assertFalse(stabilized.contains("partial"))

        val unclosedMath = "Intro\n$$\nx^2 + y^2"
        val segs = splitContent(unclosedMath, allowUnclosedCodeFence = true)
        assertTrue(segs.any { it.content.contains("x^2 + y^2") })
    }

    @Test
    fun docxHighlightContrastAndGbkCsvCharsetDetectionWork() {
        // Dark highlight backgrounds get crisp white foreground; light highlights get dark slate foreground.
        assertEquals("#FFFFFF", DocxToHtmlConverter.contrastTextForHex("#1E3A8A"))
        assertEquals("#FFFFFF", DocxToHtmlConverter.contrastTextForHex("#7F1D1D"))
        assertEquals("#FFFFFF", DocxToHtmlConverter.contrastTextForHex("#14532D"))
        assertEquals("#0F172A", DocxToHtmlConverter.contrastTextForHex("#FEF08A"))
        assertEquals("#0F172A", DocxToHtmlConverter.contrastTextForHex("#BBF7D0"))

        // GB18030 Chinese CSV should auto-detect and decode without mojibake.
        val gbkCsv = tempFolder.newFile("cn_gbk.csv")
        val gb18030 = Charset.forName("GB18030")
        gbkCsv.writeBytes("姓名,部门,备注\r\n张三,研发部,中文测试正常\r\n".toByteArray(gb18030))
        val res = SpreadsheetToHtmlConverter.convertCsv(gbkCsv, darkTheme = false)
        assertTrue(res.isSuccess)
        val html = res.getOrThrow().html
        assertTrue(html.contains("姓名"))
        assertTrue(html.contains("研发部"))
        assertTrue(html.contains("中文测试正常"))
        assertFalse(html.contains("\uFFFD"))
    }

    @Test
    fun numberedListPrefixedFencesAndIndentedFencesDoNotDesyncOrStripGenerics() {
        // Exact real-API payload from deepseek-v4-1-flash-1017 (#41 P0 #1)
        val payload = """
            2. ```kotlin
            fun <T> box(x: Map<String, List<T>>): List<String> = emptyList()
            ```
            3. ```bash
            printf '%s\n' "${'$'}name" | tr '[:lower:]' '[:upper:]'
            ```
        """.trimIndent()

        val segments = splitContent(payload, allowUnclosedCodeFence = true)
        val codeBlocks = segments.filter { it.type == ContentType.CODE_BLOCK }
        assertEquals(2, codeBlocks.size)
        assertEquals("kotlin", codeBlocks[0].info)
        assertEquals("fun <T> box(x: Map<String, List<T>>): List<String> = emptyList()", codeBlocks[0].content)
        assertEquals("bash", codeBlocks[1].info)
        assertTrue(codeBlocks[1].content.contains("printf '%s\\n'"))
        assertFalse(codeBlocks[1].content.contains("3. ```"))

        // Preceding numbered prefixes should stay as clean markdown markers above each code block.
        val mdMarkers = segments.filter { it.type == ContentType.MARKDOWN }.map { it.content.trim() }
        assertEquals(listOf("2.", "3."), mdMarkers)

        // Bullet-prefixed and 4-space indented fences inside list items also parse & dedent cleanly.
        val indentedPayload = """
            - Example:
                ```kotlin
                val list: List<String> = listOf("a")
                ```
        """.trimIndent()
        val indSegs = splitContent(indentedPayload, allowUnclosedCodeFence = true)
        val indCode = indSegs.filter { it.type == ContentType.CODE_BLOCK }
        assertEquals(1, indCode.size)
        assertEquals("kotlin", indCode[0].info)
        assertEquals("val list: List<String> = listOf(\"a\")", indCode[0].content)
    }

    @Test
    fun numberedListPrefixedGfmTablePreservesHeaderAlignmentWithoutShiftingColumns() {
        // Exact real-API payload reproduced on both deepseek-v4-1-flash-1017 & gpt-6-luna (#41 P0 #2)
        val payload = """
            1. | Item | Description | Spec |
            |---|---|---|
            | A | Compact | 1M |
        """.trimIndent()

        val segments = splitContent(payload, allowUnclosedCodeFence = true)
        assertEquals(2, segments.size)
        assertEquals(ContentType.MARKDOWN, segments[0].type)
        assertEquals("1.", segments[0].content.trim())
        assertEquals(ContentType.TABLE, segments[1].type)

        val tableLines = segments[1].content.lines().filter { it.isNotBlank() }
        assertEquals("| Item | Description | Spec |", tableLines[0].trim())
        assertFalse(tableLines[0].contains("1."))
        assertEquals("| A | Compact | 1M |", tableLines[2].trim())
    }

    @Test
    fun escapeNonHtmlAngleBracketsProtectsGenericsWhileKeepingGenuineHtmlAndInlineCode() {
        val prose = "Signature fun <T> box(x: Map<String, List<T>>): List<String> and Pair<A, B> and List<S>."
        val escaped = escapeNonHtmlAngleBrackets(prose)
        assertTrue(escaped.contains("&lt;T>"))
        assertTrue(escaped.contains("Map&lt;String, List&lt;T>>"))
        assertTrue(escaped.contains("List&lt;String>"))
        assertTrue(escaped.contains("Pair&lt;A, B>"))
        assertTrue(escaped.contains("List&lt;S>"))

        // Genuine HTML formatting tags, autolinks, inline code spans, and spaced comparisons stay intact.
        val mixed = "<b>Bold</b> x<sup>2</sup> <a href=\"https://example.com\">link</a> <https://example.com> `List<String>` a < b && c > d"
        val escapedMixed = escapeNonHtmlAngleBrackets(mixed)
        assertTrue(escapedMixed.contains("<b>Bold</b>"))
        assertTrue(escapedMixed.contains("x<sup>2</sup>"))
        assertTrue(escapedMixed.contains("<a href=\"https://example.com\">link</a>"))
        assertTrue(escapedMixed.contains("<https://example.com>"))
        assertTrue(escapedMixed.contains("`List<String>`"))
        assertTrue(escapedMixed.contains("a < b && c > d"))
    }

    @Test
    fun modelPricingEstimatesFrontierCostsAndFormatsCompactly() {
        val dsCost = ModelPricing.estimateCostUsd(
            model = "deepseek-v4-1-flash-1017",
            inputTokens = 100_000L,
            cachedTokens = 80_000L,
            outputTokens = 10_000L,
        )
        assertTrue(dsCost > 0.0)
        // Cached discount means cost with 80% cache hit is strictly lower than 0% cache hit.
        val dsNoCache = ModelPricing.estimateCostUsd(
            model = "deepseek-v4-1-flash-1017",
            inputTokens = 100_000L,
            cachedTokens = 0L,
            outputTokens = 10_000L,
        )
        assertTrue(dsCost < dsNoCache)

        val gpt6Cost = ModelPricing.estimateCostUsd("gpt-6-luna", 50_000L, 0L, 5_000L)
        assertTrue(gpt6Cost > 0.0)
        assertEquals(0.0, ModelPricing.estimateCostUsd("unknown-local-model", 10_000L, 0L, 5_000L), 0.00001)

        assertEquals("$0.00", ModelPricing.formatCost(0.0))
        assertEquals("<$0.0001", ModelPricing.formatCost(0.00003))
        assertEquals("$0.0042", ModelPricing.formatCost(0.0042))
        assertEquals("$0.125", ModelPricing.formatCost(0.125))
        assertEquals("$1.48", ModelPricing.formatCost(1.48))
    }

    @Test
    fun inlineLatexProseEscapesGenericsWhilePreservingTokensHtmlAndCodeSpans() {
        // #70 P1 #13: Paragraphs mixing generics (`List<String>`, `Map<K, V>`) with inline LaTeX (`$O(n \log n)$`)
        // must escape non-HTML angle brackets before Markwon's HtmlPlugin runs, without mangling LaTeX tokens.
        val line = "List<String> 和 Map<K, V> 的复杂度是 \$O(n \\log n)\$，详见 <b>文档</b> 与 `Set<Int>`"
        val (tokenizedProse, formulas) = tokenizeInlineLatex(line)
        assertEquals(1, formulas.size)
        assertEquals("O(n \\log n)", formulas[0].latex)
        assertTrue(tokenizedProse.contains(formulas[0].token))

        val normalized = normalizeInlineLatexProse(tokenizedProse)
        assertTrue(normalized.contains("List&lt;String>"))
        assertTrue(normalized.contains("Map&lt;K, V>"))
        assertTrue(normalized.contains(formulas[0].token))
        assertTrue(normalized.contains("<b>文档</b>"))
        assertTrue(normalized.contains("`Set<Int>`"))
    }
}
