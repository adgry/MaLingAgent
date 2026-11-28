package cn.adgry.maling.util

import kotlin.math.abs
import kotlin.math.roundToInt

enum class DiffLineKind { EQUAL, ADDED, REMOVED }

data class DiffLine(
    val kind: DiffLineKind,
    val leftLineNo: Int?,
    val rightLineNo: Int?,
    val text: String,
)

data class TextDiffResult(
    val lines: List<DiffLine>,
    val addedCount: Int,
    val removedCount: Int,
    val equalCount: Int,
    val similarityPercent: Int,
    val truncated: Boolean = false,
)

/**
 * Wave 12 纯 JVM 行级文本 Diff 引擎（用于消息多版本对比与双模型 Arena 对比）。
 *
 * - 双边行数上限 `MAX_LINES_PER_SIDE = 1200`，先做 O(N) 公共前后缀裁剪；
 * - 中间窗口面积 `m * n <= 160_000` 时采用扁平 `IntArray` 精确 LCS 回溯（零 2D 装箱）；
 * - 超大差异窗口自动降级为 O(N) 局部锚点贪心对齐，杜绝主/后台线程卡死与 OOM。
 */
object TextDiffEngine {

    const val MAX_LINES_PER_SIDE = 1_200
    const val MAX_DP_CELLS = 160_000
    private const val FALLBACK_LOOKAHEAD = 32

    /** 判定 [line] 是否为 [filterChangesWithContext] 生成的省略分隔行。 */
    fun isSeparatorLine(line: DiffLine): Boolean =
        line.kind == DiffLineKind.EQUAL && line.leftLineNo == null && line.rightLineNo == null

    /** 计算左右两段文本的行级差异。 */
    fun diffLines(leftText: String, rightText: String): TextDiffResult {
        val rawLeft = splitNormalizedLines(leftText)
        val rawRight = splitNormalizedLines(rightText)

        val truncated = rawLeft.size > MAX_LINES_PER_SIDE || rawRight.size > MAX_LINES_PER_SIDE
        val left = if (rawLeft.size > MAX_LINES_PER_SIDE) rawLeft.subList(0, MAX_LINES_PER_SIDE) else rawLeft
        val right = if (rawRight.size > MAX_LINES_PER_SIDE) rawRight.subList(0, MAX_LINES_PER_SIDE) else rawRight

        if (left.isEmpty() && right.isEmpty()) {
            return TextDiffResult(
                lines = emptyList(),
                addedCount = 0,
                removedCount = 0,
                equalCount = 0,
                similarityPercent = 100,
                truncated = truncated,
            )
        }

        // 1. O(N) 公共前缀与公共后缀裁剪
        val minLen = minOf(left.size, right.size)
        var prefix = 0
        while (prefix < minLen && left[prefix] == right[prefix]) {
            prefix++
        }
        var suffix = 0
        val maxSuffix = minLen - prefix
        while (suffix < maxSuffix && left[left.size - 1 - suffix] == right[right.size - 1 - suffix]) {
            suffix++
        }

        val out = ArrayList<DiffLine>(maxOf(left.size, right.size) + 16)
        for (i in 0 until prefix) {
            out.add(DiffLine(DiffLineKind.EQUAL, i + 1, i + 1, left[i]))
        }

        val midLeftStart = prefix
        val midLeftEnd = left.size - suffix
        val midRightStart = prefix
        val midRightEnd = right.size - suffix
        val m = midLeftEnd - midLeftStart
        val n = midRightEnd - midRightStart

        when {
            m == 0 && n == 0 -> Unit
            m == 0 -> {
                for (j in midRightStart until midRightEnd) {
                    out.add(DiffLine(DiffLineKind.ADDED, null, j + 1, right[j]))
                }
            }
            n == 0 -> {
                for (i in midLeftStart until midLeftEnd) {
                    out.add(DiffLine(DiffLineKind.REMOVED, i + 1, null, left[i]))
                }
            }
            m.toLong() * n.toLong() <= MAX_DP_CELLS.toLong() -> {
                emitExactLcs(
                    left = left,
                    right = right,
                    leftStart = midLeftStart,
                    m = m,
                    rightStart = midRightStart,
                    n = n,
                    out = out,
                )
            }
            else -> {
                emitGreedyAnchorDiff(
                    left = left,
                    right = right,
                    leftStart = midLeftStart,
                    m = m,
                    rightStart = midRightStart,
                    n = n,
                    out = out,
                )
            }
        }

        for (k in 0 until suffix) {
            val lIdx = midLeftEnd + k
            val rIdx = midRightEnd + k
            out.add(DiffLine(DiffLineKind.EQUAL, lIdx + 1, rIdx + 1, left[lIdx]))
        }

        var added = 0
        var removed = 0
        var equal = 0
        for (line in out) {
            when (line.kind) {
                DiffLineKind.ADDED -> added++
                DiffLineKind.REMOVED -> removed++
                DiffLineKind.EQUAL -> equal++
            }
        }

        val denom = left.size + right.size
        val rawSim = if (denom <= 0) {
            100
        } else {
            ((2.0 * equal.toDouble() / denom.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        }
        val hasAnyDiff = added > 0 || removed > 0 || (truncated && rawLeft != rawRight)
        val similarity = if (hasAnyDiff && rawSim == 100) 99 else rawSim

        return TextDiffResult(
            lines = out,
            addedCount = added,
            removedCount = removed,
            equalCount = equal,
            similarityPercent = similarity,
            truncated = truncated,
        )
    }

    /**
     * 仅保留变更块及其前后 [contextLines] 行上下文，省略区间插入分隔标记行（可通过 [isSeparatorLine] 识别）。
     */
    fun filterChangesWithContext(
        lines: List<DiffLine>,
        contextLines: Int = 2,
    ): List<DiffLine> {
        if (lines.isEmpty()) return emptyList()
        val ctx = contextLines.coerceAtLeast(0)
        val keep = BooleanArray(lines.size)
        var anyChange = false

        for (i in lines.indices) {
            if (lines[i].kind != DiffLineKind.EQUAL) {
                anyChange = true
                val start = (i - ctx).coerceAtLeast(0)
                val end = (i + ctx).coerceAtMost(lines.lastIndex)
                for (k in start..end) keep[k] = true
            }
        }
        if (!anyChange) return emptyList()

        val result = ArrayList<DiffLine>(lines.size)
        var i = 0
        while (i < lines.size) {
            if (keep[i]) {
                result.add(lines[i])
                i++
            } else {
                val gapStart = i
                while (i < lines.size && !keep[i]) i++
                val skipped = i - gapStart
                result.add(
                    DiffLine(
                        kind = DiffLineKind.EQUAL,
                        leftLineNo = null,
                        rightLineNo = null,
                        text = "⋯ 省略 $skipped 行未变更内容 ⋯",
                    ),
                )
            }
        }
        return result
    }

    /** 将 [TextDiffResult] 格式化为可复制分享的标准统一 Diff 文本。 */
    fun formatUnifiedDiff(
        result: TextDiffResult,
        leftLabel: String,
        rightLabel: String,
    ): String = buildString {
        append("--- ").append(leftLabel.ifBlank { "左侧版本" }).append('\n')
        append("+++ ").append(rightLabel.ifBlank { "右侧版本" }).append('\n')
        append("@@ +").append(result.addedCount)
            .append(" / -").append(result.removedCount)
            .append(" · 相似度 ").append(result.similarityPercent).append("% @@\n")
        for (line in result.lines) {
            if (isSeparatorLine(line)) {
                append("@@ ").append(line.text).append(" @@\n")
                continue
            }
            val prefix = when (line.kind) {
                DiffLineKind.EQUAL -> ' '
                DiffLineKind.ADDED -> '+'
                DiffLineKind.REMOVED -> '-'
            }
            append(prefix).append(line.text).append('\n')
        }
        if (result.truncated) {
            append("... (内容超过每侧 ").append(MAX_LINES_PER_SIDE).append(" 行上限，已安全截断)\n")
        }
    }

    private fun splitNormalizedLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        return text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    }

    /** 扁平 IntArray 精确 LCS（自底向上计算后缀 LCS 长度，正向回溯保证 REMOVED 优先于 ADDED）。 */
    private fun emitExactLcs(
        left: List<String>,
        right: List<String>,
        leftStart: Int,
        m: Int,
        rightStart: Int,
        n: Int,
        out: MutableList<DiffLine>,
    ) {
        val stride = n + 1
        val dp = IntArray((m + 1) * stride)
        for (i in m - 1 downTo 0) {
            val lLine = left[leftStart + i]
            val rowOff = i * stride
            val nextRowOff = (i + 1) * stride
            for (j in n - 1 downTo 0) {
                dp[rowOff + j] = if (lLine == right[rightStart + j]) {
                    dp[nextRowOff + j + 1] + 1
                } else {
                    maxOf(dp[nextRowOff + j], dp[rowOff + j + 1])
                }
            }
        }

        var i = 0
        var j = 0
        while (i < m && j < n) {
            val lLine = left[leftStart + i]
            val rLine = right[rightStart + j]
            if (lLine == rLine) {
                out.add(DiffLine(DiffLineKind.EQUAL, leftStart + i + 1, rightStart + j + 1, lLine))
                i++
                j++
            } else if (dp[(i + 1) * stride + j] >= dp[i * stride + j + 1]) {
                out.add(DiffLine(DiffLineKind.REMOVED, leftStart + i + 1, null, lLine))
                i++
            } else {
                out.add(DiffLine(DiffLineKind.ADDED, null, rightStart + j + 1, rLine))
                j++
            }
        }
        while (i < m) {
            out.add(DiffLine(DiffLineKind.REMOVED, leftStart + i + 1, null, left[leftStart + i]))
            i++
        }
        while (j < n) {
            out.add(DiffLine(DiffLineKind.ADDED, null, rightStart + j + 1, right[rightStart + j]))
            j++
        }
    }

    /** 超大差异窗口的 O(N) 局部锚点贪心对齐降级算法。 */
    private fun emitGreedyAnchorDiff(
        left: List<String>,
        right: List<String>,
        leftStart: Int,
        m: Int,
        rightStart: Int,
        n: Int,
        out: MutableList<DiffLine>,
    ) {
        val rightPositions = HashMap<String, ArrayList<Int>>(minOf(n * 2, 4096))
        for (j in 0 until n) {
            val line = right[rightStart + j]
            rightPositions.getOrPut(line) { ArrayList(2) }.add(j)
        }

        var i = 0
        var j = 0
        while (i < m && j < n) {
            val lLine = left[leftStart + i]
            val rLine = right[rightStart + j]
            if (lLine == rLine) {
                out.add(DiffLine(DiffLineKind.EQUAL, leftStart + i + 1, rightStart + j + 1, lLine))
                i++
                j++
                continue
            }

            var bestI = -1
            var bestJ = -1
            var bestCost = Int.MAX_VALUE
            val maxDi = minOf(FALLBACK_LOOKAHEAD, m - i)
            for (di in 0 until maxDi) {
                if (di >= bestCost) break
                val candList = rightPositions[left[leftStart + i + di]] ?: continue
                val matchJ = findFirstAtOrAfter(candList, j)
                if (matchJ >= 0) {
                    val dj = matchJ - j
                    if (dj < FALLBACK_LOOKAHEAD) {
                        val cost = di + dj + abs(di - dj) / 4
                        if (cost < bestCost) {
                            bestCost = cost
                            bestI = i + di
                            bestJ = matchJ
                        }
                    }
                }
            }

            if (bestI >= 0 && bestJ >= 0) {
                while (i < bestI) {
                    out.add(DiffLine(DiffLineKind.REMOVED, leftStart + i + 1, null, left[leftStart + i]))
                    i++
                }
                while (j < bestJ) {
                    out.add(DiffLine(DiffLineKind.ADDED, null, rightStart + j + 1, right[rightStart + j]))
                    j++
                }
            } else {
                out.add(DiffLine(DiffLineKind.REMOVED, leftStart + i + 1, null, lLine))
                out.add(DiffLine(DiffLineKind.ADDED, null, rightStart + j + 1, rLine))
                i++
                j++
            }
        }
        while (i < m) {
            out.add(DiffLine(DiffLineKind.REMOVED, leftStart + i + 1, null, left[leftStart + i]))
            i++
        }
        while (j < n) {
            out.add(DiffLine(DiffLineKind.ADDED, null, rightStart + j + 1, right[rightStart + j]))
            j++
        }
    }

    private fun findFirstAtOrAfter(sorted: List<Int>, target: Int): Int {
        var lo = 0
        var hi = sorted.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] >= target) {
                ans = sorted[mid]
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        return ans
    }
}
