package cn.adgry.maling.ui.components

import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSourceAndTableTest {

    @Test
    fun extractTurnWebSourcesParsesSearchBlocksBrowserAndMarkdownWithDeduplication() {
        val searchOutput = """
            【1】Kotlin Coroutines Guide
              https://kotlinlang.org/docs/coroutines-guide.html
              Official documentation for asynchronous programming in Kotlin.
            【2】Jetpack Compose Layouts
              https://developer.android.com/develop/ui/compose/layouts
              Learn how to build adaptive UIs with Material 3.
            【3】Bad Local Link
              file:///etc/passwd
              Should be rejected strictly.
        """.trimIndent()

        val tcSearch = ToolCall("s1", "web_search", """{"query":"kotlin compose"}""")
        val tcBrowse = ToolCall("b1", "browser_render", """{"url":"https://www.github.com/adgry/MaLingAgent"}""")
        val resSearch = Message("t1", "tool", toolCallId = "s1", toolName = "web_search", toolStatus = ToolStatus.DONE, toolResult = searchOutput)
        val resBrowse = Message("t2", "tool", toolCallId = "b1", toolName = "browser_render", toolStatus = ToolStatus.DONE, toolResult = "MaLingAgent Repository README")

        val prose = """
            详情见 [Kotlin 协程官方文档](https://kotlinlang.org/docs/coroutines-guide.html/)，
            以及 [Wikipedia Kotlin](https://en.wikipedia.org/wiki/Kotlin_(programming_language))。
            不要采纳 [XSS](javascript:alert(1)) 或 [File](file:///data/local/tmp/a.txt)。
            ```md
            [Ignored In Code](https://ignored.example.com/demo)
            ```
        """.trimIndent()

        val items = groupMessagesForDisplay(
            messages = listOf(
                Message("u1", "user", content = "Search"),
                Message("a1", "assistant", toolCalls = listOf(tcSearch, tcBrowse)),
                resSearch,
                resBrowse,
                Message("a2", "assistant", content = prose),
            ),
            toolResults = mapOf("s1" to resSearch, "b1" to resBrowse),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )

        val turn = items[1] as ChatRenderItem.AssistantTurn
        val sources = extractTurnWebSources(turn)

        // 2 valid from web_search + 1 from browser_render + 1 new from markdown (duplicate kotlinlang deduplicated, code-block/file/js rejected)
        assertEquals(4, sources.size)
        assertEquals(listOf(1, 2, 3, 4), sources.map { it.index })

        assertEquals("kotlinlang.org", sources[0].host)
        assertEquals("Kotlin Coroutines Guide", sources[0].title)
        assertTrue(sources[0].snippet.contains("asynchronous"))

        assertEquals("developer.android.com", sources[1].host)
        assertEquals("github.com", sources[2].host)
        assertEquals("en.wikipedia.org", sources[3].host)
        assertEquals("https://en.wikipedia.org/wiki/Kotlin_(programming_language)", sources[3].url)

        assertEquals(2, countWebSourcesInResult(searchOutput))
        assertEquals(0, countWebSourcesInResult("ERROR: timeout"))
    }

    @Test
    fun sanitizeHttpUrlRejectsDangerousSchemesAndStripsTrailingPunctuation() {
        assertNull(sanitizeHttpUrl("javascript:alert(1)"))
        assertNull(sanitizeHttpUrl("file:///sdcard/secret.txt"))
        assertNull(sanitizeHttpUrl("data:text/html,<h1>hi</h1>"))
        assertNull(sanitizeHttpUrl("mailto:user@example.com"))
        assertEquals("https://example.com/a", sanitizeHttpUrl("https://example.com/a)."))
        assertEquals(
            "https://en.wikipedia.org/wiki/Kotlin_(programming_language)",
            sanitizeHttpUrl("https://en.wikipedia.org/wiki/Kotlin_(programming_language)。"),
        )
    }

    @Test
    fun sortTableRowsHandlesNumbersNegativesCurrencyPercentagesAndBlanks() {
        val rows = listOf(
            listOf("Beta", "$1,200.50", "-5.2%"),
            listOf("alpha", "($45.00)", "12.8%"),
            listOf("Gamma", "¥89.5", "0%"),
            listOf("Empty", "", ""),
        )

        // Numeric currency ASC (accounting negative first, blank always last)
        val byCurrencyAsc = sortTableRows(rows, colIndex = 1, direction = TableSortDirection.ASC)
        assertEquals(listOf("alpha", "Gamma", "Beta", "Empty"), byCurrencyAsc.map { it[0] })

        // Numeric currency DESC (largest first, blank still last)
        val byCurrencyDesc = sortTableRows(rows, colIndex = 1, direction = TableSortDirection.DESC)
        assertEquals(listOf("Beta", "Gamma", "alpha", "Empty"), byCurrencyDesc.map { it[0] })

        // Percentage ASC (-5.2 < 0 < 12.8, blank last)
        val byPctAsc = sortTableRows(rows, colIndex = 2, direction = TableSortDirection.ASC)
        assertEquals(listOf("Beta", "Gamma", "alpha", "Empty"), byPctAsc.map { it[0] })

        // Case-insensitive string ASC
        val byNameAsc = sortTableRows(rows, colIndex = 0, direction = TableSortDirection.ASC)
        assertEquals(listOf("alpha", "Beta", "Empty", "Gamma"), byNameAsc.map { it[0] })

        // NONE preserves original order
        assertEquals(rows, sortTableRows(rows, colIndex = 1, direction = TableSortDirection.NONE))
    }

    @Test
    fun tableToCsvFollowsRfc4180QuotingForCommasQuotesAndNewlines() {
        val headers = listOf("Model", "Notes", "Cost")
        val rows = listOf(
            listOf("Claude", "Fast, accurate", "$0.01"),
            listOf("GPT", "Said \"hello\"\nworld", "$0.02"),
        )
        val csv = tableToCsv(headers, rows)
        val expected = listOf(
            "Model,Notes,Cost",
            "Claude,\"Fast, accurate\",$0.01",
            "GPT,\"Said \"\"hello\"\"\nworld\",$0.02",
        ).joinToString("\n")
        assertEquals(expected, csv)

        val tsv = tableToTsv(headers, rows)
        assertTrue(tsv.contains("Model\tNotes\tCost"))
        assertTrue(tsv.contains("Said \"hello\" world"))
    }

    @Test
    fun sortTableRowsHandlesApproxPrefixUnitsAndParentheticalQualifiers() {
        val rows = listOf(
            listOf("Phone A", "$899", "5,000 mAh"),
            listOf("Phone B", "~$750 (CN)", "6,100 mAh"),
            listOf("Phone C", "≈¥4,999", "5,500mAh"),
            listOf("Phone D", ">$1,199 (US)", "4,800 mAh"),
        )

        val byPriceAsc = sortTableRows(rows, colIndex = 1, direction = TableSortDirection.ASC)
        assertEquals(listOf("Phone B", "Phone A", "Phone D", "Phone C"), byPriceAsc.map { it[0] })

        val byBatteryDesc = sortTableRows(rows, colIndex = 2, direction = TableSortDirection.DESC)
        assertEquals(listOf("Phone B", "Phone C", "Phone A", "Phone D"), byBatteryDesc.map { it[0] })
    }

    @Test
    fun webSourceExtractorUpgradesBareHostTitlesStripsUnclosedFencesAndRejectsDotlessHosts() {
        // Dotless host rejected, bracketed IPv6 accepted
        assertNull(sanitizeHttpUrl("http://localhost/admin"))
        assertNull(sanitizeHttpUrl("https://intranet/docs"))
        assertEquals("http://[::1]:8080/api", sanitizeHttpUrl("http://[::1]:8080/api"))

        // Bare-host title from browser_render is upgraded by prose markdown link, and unclosed fence link is stripped
        val tcBrowse = ToolCall("b1", "browser_render", """{"url":"https://kotlinlang.org/docs/home.html"}""")
        val resBrowse = Message("t1", "tool", toolCallId = "b1", toolName = "browser_render", toolStatus = ToolStatus.DONE, toolResult = "Kotlin docs home")
        val prose = """
            参考 [Kotlin 官方首页](https://kotlinlang.org/docs/home.html)。
            ```md
            [Unclosed Fence Should Be Stripped](https://leaked.example.com/hidden)
        """.trimIndent()
        val items = groupMessagesForDisplay(
            messages = listOf(
                Message("u1", "user", content = "Check"),
                Message("a1", "assistant", toolCalls = listOf(tcBrowse)),
                resBrowse,
                Message("a2", "assistant", content = prose),
            ),
            toolResults = mapOf("b1" to resBrowse),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )
        val sources = extractTurnWebSources(items[1] as ChatRenderItem.AssistantTurn)
        assertEquals(1, sources.size)
        assertEquals("Kotlin 官方首页", sources[0].title)
        assertEquals("kotlinlang.org", sources[0].host)
    }

    @Test
    fun webSourceExtractorSkipsMarkdownImagesAndInlineCodeLinks() {
        val prose = """
            ![架构图](https://cdn.example.com/diagram.png)
            使用 `[示例链接](https://inline-code.example.com/demo)` 语法来写链接。
            真实参考：[Android Developers](https://developer.android.com/kotlin)。
        """.trimIndent()
        val items = groupMessagesForDisplay(
            messages = listOf(
                Message("u1", "user", content = "Links"),
                Message("a1", "assistant", content = prose),
            ),
            toolResults = emptyMap(),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )
        val sources = extractTurnWebSources(items[1] as ChatRenderItem.AssistantTurn)
        assertEquals(1, sources.size)
        assertEquals("developer.android.com", sources[0].host)
        assertEquals("Android Developers", sources[0].title)
    }
}
