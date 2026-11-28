package cn.adgry.maling.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDiffEngineTest {

    @Test
    fun identicalAndEmptyInputsReportAccurateCountsAndSimilarity() {
        val emptyBoth = TextDiffEngine.diffLines("", "")
        assertTrue(emptyBoth.lines.isEmpty())
        assertEquals(100, emptyBoth.similarityPercent)
        assertFalse(emptyBoth.truncated)

        val same = TextDiffEngine.diffLines("第一行\r\n第二行\r\n第三行", "第一行\n第二行\n第三行")
        assertEquals(3, same.equalCount)
        assertEquals(0, same.addedCount)
        assertEquals(0, same.removedCount)
        assertEquals(100, same.similarityPercent)
        assertTrue(TextDiffEngine.filterChangesWithContext(same.lines).isEmpty())

        val addedAll = TextDiffEngine.diffLines("", "A\nB")
        assertEquals(2, addedAll.addedCount)
        assertEquals(0, addedAll.removedCount)
        assertEquals(0, addedAll.similarityPercent)

        val removedAll = TextDiffEngine.diffLines("A\nB", "")
        assertEquals(0, removedAll.addedCount)
        assertEquals(2, removedAll.removedCount)
        assertEquals(0, removedAll.similarityPercent)
    }

    @Test
    fun exactLcsDiffComputesLineNumbersAdditionsRemovalsAndUnifiedFormat() {
        val left = """
            # 方案 A
            步骤 1：收集需求
            步骤 2：手写解析器
            步骤 3：上线发布
        """.trimIndent()
        val right = """
            # 方案 A
            步骤 1：收集需求
            步骤 2：复用标准解析器
            步骤 2.5：补充单元测试
            步骤 3：上线发布
        """.trimIndent()

        val diff = TextDiffEngine.diffLines(left, right)
        assertEquals(3, diff.equalCount)
        assertEquals(1, diff.removedCount)
        assertEquals(2, diff.addedCount)
        assertFalse(diff.truncated)
        assertTrue("Similarity should be between 50 and 90", diff.similarityPercent in 50..90)

        val removed = diff.lines.first { it.kind == DiffLineKind.REMOVED }
        assertEquals(3, removed.leftLineNo)
        assertNull(removed.rightLineNo)
        assertEquals("步骤 2：手写解析器", removed.text)

        val added = diff.lines.filter { it.kind == DiffLineKind.ADDED }
        assertEquals(2, added.size)
        assertEquals(3, added[0].rightLineNo)
        assertEquals(4, added[1].rightLineNo)
        assertTrue("REMOVED should appear before ADDED for replaced line", diff.lines.indexOf(removed) < diff.lines.indexOf(added[0]))

        val unified = TextDiffEngine.formatUnifiedDiff(diff, "v1 · GPT", "v2 · DeepSeek")
        assertTrue(unified.contains("--- v1 · GPT"))
        assertTrue(unified.contains("+++ v2 · DeepSeek"))
        assertTrue(unified.contains("-步骤 2：手写解析器"))
        assertTrue(unified.contains("+步骤 2：复用标准解析器"))
        assertTrue(unified.contains("+步骤 2.5：补充单元测试"))
    }

    @Test
    fun filterChangesWithContextCollapsesUnchangedSpansWithSeparatorMarkers() {
        val left = (1..20).map { "line $it" }.toMutableList()
        val right = left.toMutableList()
        right[2] = "line 3 MODIFIED"
        right[17] = "line 18 MODIFIED"

        val diff = TextDiffEngine.diffLines(left.joinToString("\n"), right.joinToString("\n"))
        val filtered = TextDiffEngine.filterChangesWithContext(diff.lines, contextLines = 2)

        assertTrue("Filtered list must be much shorter than full diff", filtered.size < diff.lines.size)
        val separators = filtered.filter { TextDiffEngine.isSeparatorLine(it) }
        assertTrue("Disjoint hunks must include separator marker", separators.isNotEmpty())
        assertTrue(filtered.any { it.kind == DiffLineKind.ADDED && it.text == "line 3 MODIFIED" })
        assertTrue(filtered.any { it.kind == DiffLineKind.ADDED && it.text == "line 18 MODIFIED" })
        assertFalse("Far unchanged line 10 should be omitted", filtered.any { it.text == "line 10" })
    }

    @Test
    fun boundsLargeInputsAndUsesFastFallbackForHugeDissimilarWindows() {
        // 1. Over-cap truncation (> 1200 lines)
        val hugeLeft = (1..1500).joinToString("\n") { "L$it" }
        val hugeRight = (1..1500).joinToString("\n") { if (it == 100) "R100_CHANGED" else "L$it" }
        val truncDiff = TextDiffEngine.diffLines(hugeLeft, hugeRight)
        assertTrue(truncDiff.truncated)
        assertEquals(1, truncDiff.addedCount)
        assertEquals(1, truncDiff.removedCount)
        assertEquals(TextDiffEngine.MAX_LINES_PER_SIDE - 1, truncDiff.equalCount)
        assertTrue("Non-identical diff must never round to 100%", truncDiff.similarityPercent <= 99)

        // 2. Huge dissimilar window (600 x 600 = 360,000 > MAX_DP_CELLS = 160,000 -> O(N) fallback)
        val disLeft = (1..600).joinToString("\n") { "LEFT_ONLY_$it" }
        val disRight = (1..600).joinToString("\n") { "RIGHT_ONLY_$it" }
        val disDiff = TextDiffEngine.diffLines(disLeft, disRight)
        assertFalse(disDiff.truncated)
        assertEquals(0, disDiff.equalCount)
        assertEquals(600, disDiff.removedCount)
        assertEquals(600, disDiff.addedCount)
        assertEquals(0, disDiff.similarityPercent)

        // 3. Identical first 1200 lines + difference past truncation boundary must NOT report false 100% (#193 P2 #10)
        val tailDiffLeft = (1..1300).joinToString("\n") { "SAME_$it" }
        val tailDiffRight = (1..1300).joinToString("\n") { if (it == 1250) "TAIL_CHANGED_1250" else "SAME_$it" }
        val tailDiff = TextDiffEngine.diffLines(tailDiffLeft, tailDiffRight)
        assertTrue(tailDiff.truncated)
        assertEquals(0, tailDiff.addedCount)
        assertEquals(0, tailDiff.removedCount)
        assertEquals(TextDiffEngine.MAX_LINES_PER_SIDE, tailDiff.equalCount)
        assertEquals(99, tailDiff.similarityPercent)
    }
}
