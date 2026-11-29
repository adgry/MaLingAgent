package cn.adgry.maling.m3l


enum class ContentType {
    MARKDOWN,
    TABLE,
    CODE_BLOCK,
    INLINE_CODE,
    LATEX_INLINE,
    LATEX_BLOCK,
    QUOTE,
    CALLOUT,
    DETAILS,
    HR
}

data class ContentSegment(
    val type: ContentType,
    val content: String,
    val info: String? = null
)

private data class MarkdownFence(
    val marker: Char,
    val length: Int,
    val info: String?,
    val indent: Int = 0
)

private data class ParsedFenceLine(
    val listPrefix: String?,
    val fence: MarkdownFence
)

internal data class InlineMathPart(val content: String, val isMath: Boolean)

private val LIST_PREFIX_REGEX = Regex("^(\\s*(?:[-*+]|\\d+[.)])\\s+)")
private val LIST_TABLE_PREFIX_REGEX = Regex("^(\\s*(?:[-*+]|\\d+[.)])\\s+)(?=\\|)")
private val CALLOUT_MARKER_REGEX = Regex("^\\s*\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*(.*)$", RegexOption.IGNORE_CASE)
private val DETAILS_OPEN_LINE_REGEX = Regex("^\\s*<details(?:\\s+[^<>]*)?>\\s*(.*)$", RegexOption.IGNORE_CASE)
private val DETAILS_CLOSE_REGEX = Regex("</details\\s*>", RegexOption.IGNORE_CASE)
private val SUMMARY_BLOCK_REGEX = Regex("(?is)<summary(?:\\s+[^<>]*)?>(.*?)</summary\\s*>")
private val HTML_TAG_STRIP_SIMPLE = Regex("<[^>]+>")

private fun markdownFenceAt(line: String, maxIndent: Int = 8): MarkdownFence? {
    val indent = line.takeWhile { it == ' ' || it == '\t' }.length
    if (indent > maxIndent) return null
    val fenceLine = line.drop(indent)
    if (fenceLine.isEmpty()) return null
    val marker = fenceLine.first()
    if (marker != '`' && marker != '~') return null
    val length = fenceLine.takeWhile { it == marker }.length
    if (length < 3) return null
    val info = fenceLine.drop(length).trim().takeIf { it.isNotEmpty() }
    if (marker == '`' && info?.contains('`') == true) return null
    if (marker == '~' && info?.contains("~~~") == true) return null
    return MarkdownFence(marker, length, info, indent = indent)
}

/**
 * Recognizes standard fenced code openers (including list-indented fences up to 8 spaces)
 * AND list-prefixed opening fences emitted by LLMs (e.g. `2. ```kotlin` or `- ```bash`).
 */
private fun parseFenceLine(line: String): ParsedFenceLine? {
    markdownFenceAt(line, maxIndent = 8)?.let { return ParsedFenceLine(null, it) }
    val listMatch = LIST_PREFIX_REGEX.find(line) ?: return null
    val rawPrefix = listMatch.groupValues[1]
    val rest = line.substring(rawPrefix.length)
    val fence = markdownFenceAt(rest, maxIndent = 4) ?: return null
    return ParsedFenceLine(
        listPrefix = rawPrefix.trimEnd(),
        fence = fence.copy(indent = rawPrefix.length + fence.indent)
    )
}

private fun isClosingFence(line: String, fence: MarkdownFence): Boolean {
    val indent = line.takeWhile { it == ' ' || it == '\t' }.length
    if (indent > maxOf(3, fence.indent + 4)) return false
    val fenceLine = line.drop(indent)
    if (fenceLine.firstOrNull() != fence.marker) return false
    val length = fenceLine.takeWhile { it == fence.marker }.length
    return length >= fence.length && fenceLine.drop(length).isBlank()
}

private fun dedentIndentedFenceBody(code: String, fenceIndent: Int): String {
    if (fenceIndent <= 0 || code.isEmpty()) return code
    val lines = code.split('\n')
    val minLeadingSpaces = lines
        .filter { it.isNotBlank() }
        .minOfOrNull { ln -> ln.takeWhile { it == ' ' }.length }
        ?: 0
    val stripCount = minLeadingSpaces.coerceAtMost(fenceIndent)
    if (stripCount <= 0) return code
    return lines.joinToString("\n") { ln ->
        if (ln.length >= stripCount && ln.substring(0, stripCount).all { it == ' ' }) {
            ln.substring(stripCount)
        } else {
            ln
        }
    }
}

private fun lineEnd(text: String, start: Int): Int =
    text.indexOf('\n', start).takeIf { it >= 0 } ?: text.length

private fun nextLineStart(text: String, end: Int): Int =
    if (end < text.length) end + 1 else end

private fun isQuoteLine(line: String): Boolean {
    val trimmed = line.trimStart(' ')
    return trimmed.startsWith('>')
}

private fun stripQuoteMarker(line: String): String {
    val trimmed = line.trimStart(' ')
    val afterMarker = trimmed.drop(1)
    return if (afterMarker.startsWith(' ')) afterMarker.drop(1) else afterMarker
}

private fun isHorizontalRule(line: String): Boolean {
    val trimmed = line.trim()
    if (trimmed.length < 3) return false
    val first = trimmed[0]
    if (first != '-' && first != '*' && first != '_') return false
    return trimmed.all { it == first }
}

private fun isStandaloneHorizontalRule(text: String, cursor: Int, line: String): Boolean {
    if (!isHorizontalRule(line)) return false
    if (cursor == 0) return true
    if (cursor < 2) return false
    if (text[cursor - 1] != '\n') return false
    val prev = text[cursor - 2]
    return prev == '\n' || prev == '\r'
}

private fun withoutFenceLineBreak(content: String): String = when {
    content.endsWith("\r\n") -> content.dropLast(2)
    content.endsWith('\n') || content.endsWith('\r') -> content.dropLast(1)
    else -> content
}

private fun findUnescaped(text: String, target: String, start: Int): Int {
    var index = start
    while (index <= text.length - target.length) {
        val found = text.indexOf(target, index)
        if (found < 0) return -1
        if (!isEscaped(text, found)) return found
        index = found + target.length
    }
    return -1
}

private fun isEscaped(text: String, index: Int): Boolean {
    var slashCount = 0
    var cursor = index - 1
    while (cursor >= 0 && text[cursor] == '\\') {
        slashCount++
        cursor--
    }
    return slashCount % 2 != 0
}

private val CURRENCY_PROSE_PREFIX = Regex("^\\d[\\d,.]*\\s+[A-Za-z\\u4e00-\\u9fff]{2,}")

/**
 * Pandoc-style boundary checks for single-dollar inline math `$ ... $`.
 * Rejects currency expressions such as `$10 to $20`, `$10-$20`, `USD $5, $8`
 * while preserving genuine formulas like `$x + y = z$`, `$E = mc^2$`, `$\frac{1}{2}$`.
 */
internal fun isValidInlineDollarSpan(line: String, openIndex: Int, closeIndex: Int): Boolean {
    if (closeIndex <= openIndex + 1) return false
    if (openIndex > 0 && line[openIndex - 1] == '$') return false
    if (closeIndex + 1 < line.length && line[closeIndex + 1] == '$') return false
    val inner = line.substring(openIndex + 1, closeIndex)
    if (inner.isEmpty()) return false
    // Pandoc rule: no whitespace right after opening `$`, nor right before closing `$`.
    if (inner.first().isWhitespace() || inner.last().isWhitespace()) return false
    // Pandoc rule: closing `$` cannot be immediately followed by an ASCII digit (e.g. `$10-$20`).
    if (closeIndex + 1 < line.length && line[closeIndex + 1] in '0'..'9') return false
    // Reject currency prose like `$10 to` or `$50 USD` if another `$` follows.
    if (CURRENCY_PROSE_PREFIX.containsMatchIn(inner)) return false
    return true
}

internal fun parseInlineMath(line: String): List<InlineMathPart>? {
    val parts = mutableListOf<InlineMathPart>()
    var plainStart = 0
    var cursor = 0
    var foundMath = false

    fun appendText(end: Int) {
        if (end > plainStart) parts += InlineMathPart(line.substring(plainStart, end), false)
    }

    while (cursor < line.length) {
        if (line[cursor] == '`') {
            val ticks = line.substring(cursor).takeWhile { it == '`' }.length
            val closing = line.indexOf("`".repeat(ticks), cursor + ticks)
            cursor = if (closing >= 0) closing + ticks else line.length
            continue
        }

        val isParen = line.startsWith("\\(", cursor) && !isEscaped(line, cursor)
        val isDollar = !isParen &&
            line[cursor] == '$' &&
            !line.startsWith("$$", cursor) &&
            !isEscaped(line, cursor) &&
            (cursor == 0 || line[cursor - 1] != '$')

        if (!isParen && !isDollar) {
            cursor++
            continue
        }

        if (isParen) {
            val closing = findUnescaped(line, "\\)", cursor + 2)
            if (closing < 0) {
                cursor += 2
                continue
            }
            val inner = line.substring(cursor + 2, closing)
            if (inner.isBlank()) {
                cursor = closing + 2
                continue
            }
            appendText(cursor)
            parts += InlineMathPart(inner, true)
            foundMath = true
            cursor = closing + 2
            plainStart = cursor
        } else {
            // Must not be followed immediately by whitespace
            if (cursor + 1 >= line.length || line[cursor + 1].isWhitespace()) {
                cursor++
                continue
            }
            val closing = findUnescaped(line, "$", cursor + 1)
            if (closing < 0 || !isValidInlineDollarSpan(line, cursor, closing)) {
                cursor++
                continue
            }
            appendText(cursor)
            parts += InlineMathPart(line.substring(cursor + 1, closing), true)
            foundMath = true
            cursor = closing + 1
            plainStart = cursor
        }
    }
    appendText(line.length)
    return parts.takeIf { foundMath }
}

/**
 * Some model responses escape Markdown emphasis delimiters (for example
 * `\\*\\*重点\\*\\*`). Treat paired escaped delimiters as emphasis while leaving
 * inline code untouched.
 */
internal fun normalizeEscapedEmphasis(markdown: String): String {
    val output = StringBuilder(markdown.length)
    var cursor = 0
    while (cursor < markdown.length) {
        if (markdown[cursor] == '`') {
            val ticks = markdown.substring(cursor).takeWhile { it == '`' }.length
            val delimiter = "`".repeat(ticks)
            val closing = markdown.indexOf(delimiter, cursor + ticks)
            val end = if (closing >= 0) closing + ticks else markdown.length
            output.append(markdown, cursor, end)
            cursor = end
            continue
        }
        when {
            markdown.startsWith("\\*\\*", cursor) -> {
                output.append("**")
                cursor += 4
            }
            markdown.startsWith("\\_\\_", cursor) -> {
                output.append("__")
                cursor += 4
            }
            else -> output.append(markdown[cursor++])
        }
    }
    return output.toString()
}

fun splitContent(text: String, allowUnclosedCodeFence: Boolean = false): List<ContentSegment> {
    val segments = mutableListOf<ContentSegment>()
    var plainStart = 0
    var cursor = 0

    fun appendMarkdown(end: Int) {
        if (end <= plainStart) return
        // Blank lines between independently rendered blocks must not become
        // their own TextView (or add height on top of block padding).
        val lines = text.substring(plainStart, end).lines()
        val firstContentLine = lines.indexOfFirst { it.isNotBlank() }
        if (firstContentLine < 0) return
        val lastContentLine = lines.indexOfLast { it.isNotBlank() }
        val markdown = lines.subList(firstContentLine, lastContentLine + 1).joinToString("\n")
        var lineStart = 0
        var index = 0
        while (index <= markdown.length) {
            val lineEnd = markdown.indexOf('\n', index).takeIf { it >= 0 } ?: markdown.length
            val line = markdown.substring(index, lineEnd).removeSuffix("\r")
            if (parseInlineMath(line) != null) {
                if (index > lineStart) {
                    segments += ContentSegment(ContentType.MARKDOWN, markdown.substring(lineStart, index))
                }
                segments += ContentSegment(ContentType.LATEX_INLINE, line)
                lineStart = if (lineEnd < markdown.length) lineEnd + 1 else lineEnd
            }
            if (lineEnd >= markdown.length) break
            index = lineEnd + 1
        }
        if (lineStart < markdown.length) {
            segments += ContentSegment(ContentType.MARKDOWN, markdown.substring(lineStart))
        }
    }

    while (cursor < text.length) {
        val openingEnd = lineEnd(text, cursor)
        val openingLine = text.substring(cursor, openingEnd).removeSuffix("\r")

        if (isQuoteLine(openingLine)) {
            appendMarkdown(cursor)
            var quoteEnd = cursor
            val builder = StringBuilder()
            var lineCount = 0
            while (quoteEnd < text.length) {
                val qLineEnd = lineEnd(text, quoteEnd)
                val rawLine = text.substring(quoteEnd, qLineEnd).removeSuffix("\r")
                val isBlank = rawLine.isBlank()
                if (!isBlank && !isQuoteLine(rawLine)) break
                val stripped = if (isBlank) "" else stripQuoteMarker(rawLine)
                // Break before a new `> [!TYPE]` header when already inside a quote/callout so consecutive
                // callouts (directly adjacent or separated by a bare `>` line) render as distinct cards (#450).
                if (lineCount > 0 && !isBlank && CALLOUT_MARKER_REGEX.matches(stripped)) {
                    break
                }
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(stripped)
                lineCount++
                quoteEnd = nextLineStart(text, qLineEnd)
            }
            val quoteText = builder.toString().trimEnd()
            val quoteLines = quoteText.split('\n')
            val calloutMatch = CALLOUT_MARKER_REGEX.matchEntire(quoteLines.firstOrNull().orEmpty())
            if (calloutMatch != null) {
                val calloutType = calloutMatch.groupValues[1].uppercase()
                val inlineRest = calloutMatch.groupValues[2].trim()
                val bodyTail = quoteLines.drop(1)
                    .dropWhile { it.isBlank() }
                    .joinToString("\n")
                    .trimEnd()
                val calloutBody = buildString {
                    if (inlineRest.isNotEmpty()) append(inlineRest)
                    if (bodyTail.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append(bodyTail)
                    }
                }
                segments += ContentSegment(ContentType.CALLOUT, calloutBody, info = calloutType)
            } else {
                segments += ContentSegment(ContentType.QUOTE, quoteText)
            }
            cursor = quoteEnd
            plainStart = quoteEnd
            continue
        }

        val followsRenderedBlock = when (segments.lastOrNull()?.type) {
            ContentType.CODE_BLOCK, ContentType.TABLE, ContentType.LATEX_BLOCK,
            ContentType.QUOTE, ContentType.CALLOUT, ContentType.DETAILS, ContentType.HR -> true
            else -> false
        }
        if (isHorizontalRule(openingLine) &&
            (isStandaloneHorizontalRule(text, cursor, openingLine) ||
                (followsRenderedBlock && text.substring(plainStart, cursor).isBlank()))
        ) {
            appendMarkdown(cursor)
            segments += ContentSegment(ContentType.HR, "")
            cursor = nextLineStart(text, openingEnd)
            plainStart = cursor
            continue
        }

        // Render tables separately so inline LaTeX inside a cell does not
        // turn the entire pipe-delimited row into one LaTeX block.
        // Also strip leading list prefixes (e.g. `1. | Item | Desc |`) so table columns stay aligned.
        val listTableMatch = LIST_TABLE_PREFIX_REGEX.find(openingLine)
        val tableHeaderLine = if (listTableMatch != null) {
            openingLine.substring(listTableMatch.groupValues[1].length)
        } else {
            openingLine
        }
        val tableDelimiterEnd = nextLineStart(text, openingEnd)
            .takeIf { it < text.length }
            ?.let { lineEnd(text, it) }
        if (
            isMarkdownTableRow(tableHeaderLine) &&
            tableDelimiterEnd != null &&
            isMarkdownTableDelimiter(text.substring(nextLineStart(text, openingEnd), tableDelimiterEnd))
        ) {
            appendMarkdown(cursor)
            if (listTableMatch != null) {
                val markerText = listTableMatch.groupValues[1].trimEnd()
                if (markerText.isNotEmpty()) {
                    segments += ContentSegment(ContentType.MARKDOWN, markerText)
                }
            }
            val delimiterStart = nextLineStart(text, openingEnd)
            var tableEnd = nextLineStart(text, tableDelimiterEnd)
            while (tableEnd < text.length) {
                val rowEnd = lineEnd(text, tableEnd)
                if (!isMarkdownTableRow(text.substring(tableEnd, rowEnd).removeSuffix("\r"))) break
                tableEnd = nextLineStart(text, rowEnd)
            }
            val tableContent = if (listTableMatch != null) {
                tableHeaderLine + "\n" + text.substring(delimiterStart, tableEnd)
            } else {
                text.substring(cursor, tableEnd)
            }
            segments += ContentSegment(ContentType.TABLE, tableContent)
            cursor = tableEnd
            plainStart = cursor
            continue
        }

        val parsedFence = parseFenceLine(openingLine)
        if (parsedFence != null) {
            val fence = parsedFence.fence
            val contentStart = nextLineStart(text, openingEnd)
            var closingStart = -1
            var closingEnd = -1
            var search = contentStart
            while (search < text.length) {
                val candidateEnd = lineEnd(text, search)
                val candidate = text.substring(search, candidateEnd).removeSuffix("\r")
                if (isClosingFence(candidate, fence)) {
                    closingStart = search
                    closingEnd = candidateEnd
                    break
                }
                search = nextLineStart(text, candidateEnd)
            }

            if (closingStart >= 0 || allowUnclosedCodeFence) {
                appendMarkdown(cursor)
                val listPrefix = parsedFence.listPrefix
                if (!listPrefix.isNullOrBlank()) {
                    segments += ContentSegment(ContentType.MARKDOWN, listPrefix)
                }
                val contentEnd = if (closingStart >= 0) closingStart else text.length
                val rawCode = withoutFenceLineBreak(text.substring(contentStart, contentEnd))
                val code = dedentIndentedFenceBody(rawCode, fence.indent)
                segments.add(ContentSegment(ContentType.CODE_BLOCK, code, fence.info))
                cursor = if (closingStart >= 0) nextLineStart(text, closingEnd) else text.length
                plainStart = cursor
                continue
            }
        }

        // Collapsible <details><summary>...</summary>...</details> outside fenced code blocks (#439 #1).
        val detailsOpenMatch = DETAILS_OPEN_LINE_REGEX.matchEntire(openingLine)
        if (detailsOpenMatch != null) {
            val openTagEnd = text.indexOf('>', cursor) + 1
            if (openTagEnd > cursor) {
                var closeMatchStart = -1
                var closeBlockEnd = -1
                var innerFence: MarkdownFence? = null
                var search = cursor
                while (search < text.length) {
                    val candEnd = lineEnd(text, search)
                    val candLine = text.substring(search, candEnd).removeSuffix("\r")
                    val activeInner = innerFence
                    if (activeInner == null) {
                        val closeInLine = DETAILS_CLOSE_REGEX.find(candLine)
                        if (closeInLine != null && (search > cursor || closeInLine.range.first >= (openTagEnd - cursor))) {
                            closeMatchStart = search + closeInLine.range.first
                            closeBlockEnd = nextLineStart(text, candEnd)
                            break
                        }
                        if (search > cursor) {
                            parseFenceLine(candLine)?.fence?.let { innerFence = it }
                        }
                    } else if (isClosingFence(candLine, activeInner)) {
                        innerFence = null
                    }
                    search = nextLineStart(text, candEnd)
                }
                if (closeMatchStart >= 0 || allowUnclosedCodeFence) {
                    appendMarkdown(cursor)
                    val innerEnd = if (closeMatchStart >= 0) closeMatchStart else text.length
                    val rawInner = text.substring(openTagEnd, innerEnd)
                    val summaryMatch = SUMMARY_BLOCK_REGEX.find(rawInner)
                    val summaryText: String
                    val bodyText: String
                    if (summaryMatch != null) {
                        summaryText = HTML_TAG_STRIP_SIMPLE.replace(summaryMatch.groupValues[1], "")
                            .replace(htmlEntityRegex, ::decodeHtmlEntity)
                            .trim()
                            .ifBlank { "展开详情" }
                        bodyText = rawInner.removeRange(summaryMatch.range).trim()
                    } else {
                        summaryText = "展开详情"
                        bodyText = rawInner.trim()
                    }
                    segments += ContentSegment(ContentType.DETAILS, bodyText, info = summaryText)
                    cursor = if (closeBlockEnd >= 0) closeBlockEnd else text.length
                    plainStart = cursor
                    continue
                }
            }
        }

        val trimmedOpeningLine = openingLine.trim()
        val blockClosingDelimiter = when (trimmedOpeningLine) {
            "\$\$" -> "\$\$"
            "\\[" -> "\\]"
            else -> null
        }
        if (blockClosingDelimiter != null) {
            val contentStart = nextLineStart(text, openingEnd)
            var closingStart = -1
            var closingEnd = -1
            var search = contentStart
            while (search < text.length) {
                val candidateEnd = lineEnd(text, search)
                if (text.substring(search, candidateEnd).removeSuffix("\r").trim() == blockClosingDelimiter) {
                    closingStart = search
                    closingEnd = candidateEnd
                    break
                }
                search = nextLineStart(text, candidateEnd)
            }
            if (closingStart >= 0) {
                appendMarkdown(cursor)
                val latex = withoutFenceLineBreak(text.substring(contentStart, closingStart))
                segments.add(ContentSegment(ContentType.LATEX_BLOCK, latex))
                cursor = nextLineStart(text, closingEnd)
                plainStart = cursor
                continue
            }
            // If unclosed during streaming, leave it in plain markdown preview rather than silently dropping it.
        } else if (trimmedOpeningLine.startsWith("\$\$") && trimmedOpeningLine.endsWith("\$\$") && trimmedOpeningLine.length > 4) {
            appendMarkdown(cursor)
            segments.add(ContentSegment(ContentType.LATEX_BLOCK, trimmedOpeningLine.substring(2, trimmedOpeningLine.length - 2)))
            cursor = nextLineStart(text, openingEnd)
            plainStart = cursor
            continue
        } else if (trimmedOpeningLine.startsWith("\\[") && trimmedOpeningLine.endsWith("\\]") && trimmedOpeningLine.length > 4) {
            appendMarkdown(cursor)
            segments.add(ContentSegment(ContentType.LATEX_BLOCK, trimmedOpeningLine.substring(2, trimmedOpeningLine.length - 2)))
            cursor = nextLineStart(text, openingEnd)
            plainStart = cursor
            continue
        }

        cursor = nextLineStart(text, openingEnd)
    }

    appendMarkdown(text.length)
    return segments
}

private fun isMarkdownTableRow(line: String): Boolean =
    line.isNotBlank() && line.count { it == '|' } >= 1

private val TABLE_DELIMITER_CELL = Regex("^:?-{1,}:?$")

internal fun isMarkdownTableDelimiter(line: String): Boolean {
    val trimmed = line.trim()
    if ('|' !in trimmed) return false
    val cells = trimmed.removePrefix("|").removeSuffix("|").split('|').map { it.trim() }
    return cells.isNotEmpty() && cells.all { it.matches(TABLE_DELIMITER_CELL) }
}

private fun markdownLineStart(text: String, lineIndex: Int): Int {
    var offset = 0
    repeat(lineIndex) {
        val end = text.indexOf('\n', offset)
        if (end < 0) return text.length
        offset = end + 1
    }
    return offset
}

private val PARTIAL_CURRENCY_REGEX = Regex("^\\$\\d[\\d,.]*(?:\\s|$)")

private fun unclosedMathStart(line: String): Int? {
    var cursor = 0
    while (cursor < line.length) {
        if (line[cursor] == '`') {
            val ticks = line.substring(cursor).takeWhile { it == '`' }.length
            val closing = line.indexOf("`".repeat(ticks), cursor + ticks)
            if (closing < 0) return null
            cursor = closing + ticks
            continue
        }
        val delimiter = when {
            line.startsWith("$$", cursor) && !isEscaped(line, cursor) -> "$$" to "$$"
            line.startsWith("\\[", cursor) && !isEscaped(line, cursor) -> "\\[" to "\\]"
            line.startsWith("\\(", cursor) && !isEscaped(line, cursor) -> "\\(" to "\\)"
            line[cursor] == '$' && !isEscaped(line, cursor) &&
                (cursor + 1 < line.length && !line[cursor + 1].isWhitespace()) &&
                !PARTIAL_CURRENCY_REGEX.containsMatchIn(line.substring(cursor)) -> "$" to "$"
            else -> null
        }
        if (delimiter == null) {
            cursor++
            continue
        }
        val closing = findUnescaped(line, delimiter.second, cursor + delimiter.first.length)
        if (closing < 0) return cursor
        if (delimiter.first == "$" && !isValidInlineDollarSpan(line, cursor, closing)) {
            cursor++
            continue
        }
        cursor = closing + delimiter.second.length
    }
    return null
}

private fun hasUnclosedCodeFence(text: String): Boolean {
    var activeFence: MarkdownFence? = null
    text.lineSequence().forEach { rawLine ->
        val line = rawLine.removeSuffix("\r")
        val currentFence = activeFence
        if (currentFence == null) {
            parseFenceLine(line)?.fence?.let { activeFence = it }
        } else if (isClosingFence(line, currentFence)) {
            activeFence = null
        }
    }
    return activeFence != null
}

private fun findUnclosedDetailsOpenOffset(text: String): Int {
    var activeFence: MarkdownFence? = null
    var unclosedOffset = -1
    var cursor = 0
    while (cursor < text.length) {
        val end = lineEnd(text, cursor)
        val line = text.substring(cursor, end).removeSuffix("\r")
        val currentFence = activeFence
        if (currentFence == null) {
            val fence = parseFenceLine(line)?.fence
            if (fence != null) {
                activeFence = fence
            } else {
                if (unclosedOffset < 0 && DETAILS_OPEN_LINE_REGEX.matches(line)) {
                    if (!DETAILS_CLOSE_REGEX.containsMatchIn(line)) {
                        unclosedOffset = cursor
                    }
                } else if (unclosedOffset >= 0 && DETAILS_CLOSE_REGEX.containsMatchIn(line)) {
                    unclosedOffset = -1
                }
            }
        } else if (isClosingFence(line, currentFence)) {
            activeFence = null
        }
        cursor = nextLineStart(text, end)
    }
    return unclosedOffset
}

/** Returns the still-open fenced code block (if any) in [text] starting the scan at [fromOffset]. */
private fun activeFenceAtTail(text: String, fromOffset: Int): MarkdownFence? {
    var activeFence: MarkdownFence? = null
    var cursor = fromOffset.coerceIn(0, text.length)
    while (cursor < text.length) {
        val end = lineEnd(text, cursor)
        val line = text.substring(cursor, end).removeSuffix("\r")
        val currentFence = activeFence
        if (currentFence == null) {
            parseFenceLine(line)?.fence?.let { activeFence = it }
        } else if (isClosingFence(line, currentFence)) {
            activeFence = null
        }
        cursor = nextLineStart(text, end)
    }
    return activeFence
}

internal fun stabilizeStreamingMarkdown(text: String): String {
    val unclosedDetailsAt = findUnclosedDetailsOpenOffset(text)
    if (unclosedDetailsAt >= 0) {
        val tail = text.substring(unclosedDetailsAt)
        val hasSummaryOpen = tail.contains("<summary", ignoreCase = true)
        val hasSummaryClose = tail.contains("</summary", ignoreCase = true)
        if (hasSummaryOpen && !hasSummaryClose) {
            // Hold back only the partial unclosed <summary> tag while streaming.
            return text.substring(0, unclosedDetailsAt).trimEnd()
        }
        // Gracefully close the live streaming <details> block so its summary & streamed body render cleanly.
        // If the streamed body currently sits inside an unclosed fenced code block, close that fence FIRST so
        // `</details>` never renders as literal code text.
        val openFence = activeFenceAtTail(text, unclosedDetailsAt)
        val builder = StringBuilder(text)
        if (!tail.endsWith('\n')) builder.append('\n')
        if (openFence != null) {
            builder.append(openFence.marker.toString().repeat(openFence.length)).append('\n')
        }
        builder.append("</details>")
        return builder.toString()
    }

    val lastLineBreak = text.lastIndexOf('\n')
    val partialLineStart = lastLineBreak + 1
    val partialLine = text.substring(partialLineStart).removeSuffix("\r")
    if (!hasUnclosedCodeFence(text)) {
        unclosedMathStart(partialLine)?.let { mathStart ->
            return text.substring(0, partialLineStart + mathStart)
        }
    }
    if (lastLineBreak < 0) return text

    val completedLines = text.substring(0, lastLineBreak)
        .split('\n')
        .map { it.removeSuffix("\r") }
    val delimiterIndex = completedLines.indexOfLast(::isMarkdownTableDelimiter)

    if (delimiterIndex > 0) {
        val headerIndex = delimiterIndex - 1
        val completedRows = completedLines.drop(delimiterIndex + 1)
        val tableStillOpen =
            isMarkdownTableRow(completedLines[headerIndex]) &&
                completedRows.all(::isMarkdownTableRow) &&
                partialLine.isNotEmpty() &&
                isMarkdownTableRow(partialLine)
        // Keep completed rows visible while streaming; only hold back the in-progress partial row.
        if (tableStillOpen) {
            return text.substring(0, lastLineBreak)
        }
    }

    val lastCompletedLine = completedLines.lastOrNull().orEmpty()
    if (
        isMarkdownTableRow(lastCompletedLine) &&
        partialLine.contains('|') &&
        partialLine.contains('-') &&
        !isMarkdownTableDelimiter(partialLine)
    ) {
        val headerStart = text.lastIndexOf('\n', lastLineBreak - 1).let { it + 1 }
        return text.substring(0, headerStart)
    }

    return text
}

/**
 * Normalizes simple structural HTML tags in Markdown prose while strictly preserving:
 * - fenced code blocks (``` / ~~~)
 * - inline code spans (`...`)
 * - programming generics (`List<String>`, `Map<K, V>`)
 * - C/C++ includes (`#include <iostream>`)
 * - comparison expressions (`a < b && c > d`)
 */
internal fun normalizeHtmlToMarkdown(html: String): String {
    val out = StringBuilder(html.length)
    var cursor = 0
    val proseBuf = StringBuilder()

    fun flushProse() {
        if (proseBuf.isNotEmpty()) {
            out.append(processBlockquotesPreservingCode(proseBuf.toString()))
            proseBuf.clear()
        }
    }

    while (cursor < html.length) {
        val lineEndIdx = lineEnd(html, cursor)
        val line = html.substring(cursor, lineEndIdx).removeSuffix("\r")
        val parsedFence = parseFenceLine(line)
        if (parsedFence != null) {
            val fence = parsedFence.fence
            flushProse()
            val nextStart = nextLineStart(html, lineEndIdx)
            var search = nextStart
            var blockEnd = html.length
            while (search < html.length) {
                val candEnd = lineEnd(html, search)
                val cand = html.substring(search, candEnd).removeSuffix("\r")
                if (isClosingFence(cand, fence)) {
                    blockEnd = nextLineStart(html, candEnd)
                    break
                }
                search = nextLineStart(html, candEnd)
            }
            out.append(html, cursor, blockEnd)
            cursor = blockEnd
            continue
        }
        val next = nextLineStart(html, lineEndIdx)
        proseBuf.append(html, cursor, next)
        cursor = next
    }
    flushProse()
    return out.toString()
}

private val htmlBrRegex = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
private val htmlPOpenRegex = Regex("<p(?:\\s+[^<>]*)?>", RegexOption.IGNORE_CASE)
private val htmlPCloseRegex = Regex("</p\\s*>", RegexOption.IGNORE_CASE)
private val htmlCommentRegex = Regex("<!--[\\s\\S]*?-->")
// Strictly match known structural/unsupported HTML tags only — NEVER generics like List<String>,
// Map<K, V>, #include <iostream>, or comparisons like a < b && c > d.
private val htmlStrippableTagRegex = Regex(
    "(?<![A-Za-z0-9_])</?(?:div|section|article|header|footer|nav|aside|main|figure|figcaption|" +
        "details|summary|center|font|html|head|body|meta|link|style|script|iframe|form|input|" +
        "button|label|select|option|textarea|table|thead|tbody|tfoot|tr|td|th|dl|dt|dd|hr|abbr|" +
        "cite|time|address|canvas|video|audio|source)(?:\\s+[^<>]*)?/?>",
    RegexOption.IGNORE_CASE
)
private val htmlEntityRegex = Regex("&(lt|gt|amp|quot|apos|nbsp|#39|#x27);", RegexOption.IGNORE_CASE)
private val htmlBlankRunRegex = Regex("\n{3,}")

private fun decodeHtmlEntity(match: MatchResult): String = when (match.value.lowercase()) {
    "&lt;" -> "<"
    "&gt;" -> ">"
    "&amp;" -> "&"
    "&quot;" -> "\""
    "&apos;", "&#39;", "&#x27;" -> "'"
    "&nbsp;" -> "\u00A0"
    else -> match.value
}

private fun htmlInlineToMarkdownPlain(html: String): String {
    return html
        .replace(htmlCommentRegex, "")
        .replace(htmlBrRegex, "\n")
        .replace(htmlPOpenRegex, "")
        .replace(htmlPCloseRegex, "\n\n")
        .replace(htmlStrippableTagRegex, "")
        .replace(htmlEntityRegex, ::decodeHtmlEntity)
        .replace(htmlBlankRunRegex, "\n\n")
}

/** Applies HTML inline normalization only outside inline code spans (`...`). */
private fun htmlInlineToMarkdown(text: String): String {
    if ('`' !in text) return htmlInlineToMarkdownPlain(text)
    val sb = StringBuilder(text.length)
    var cursor = 0
    var plainStart = 0
    while (cursor < text.length) {
        if (text[cursor] == '`') {
            if (cursor > plainStart) {
                sb.append(htmlInlineToMarkdownPlain(text.substring(plainStart, cursor)))
            }
            val ticks = text.substring(cursor).takeWhile { it == '`' }.length
            val delimiter = "`".repeat(ticks)
            val closing = text.indexOf(delimiter, cursor + ticks)
            val end = if (closing >= 0) closing + ticks else text.length
            sb.append(text, cursor, end)
            cursor = end
            plainStart = end
            continue
        }
        cursor++
    }
    if (plainStart < text.length) {
        sb.append(htmlInlineToMarkdownPlain(text.substring(plainStart)))
    }
    return sb.toString()
}

private fun findBlockquoteOpenOutsideCode(text: String, fromIndex: Int): Int {
    var cursor = fromIndex
    while (cursor < text.length) {
        if (text[cursor] == '`') {
            val ticks = text.substring(cursor).takeWhile { it == '`' }.length
            val closing = text.indexOf("`".repeat(ticks), cursor + ticks)
            cursor = if (closing >= 0) closing + ticks else text.length
            continue
        }
        if (text.regionMatches(cursor, "<blockquote", 0, "<blockquote".length, ignoreCase = true)) {
            val after = cursor + "<blockquote".length
            if (after >= text.length || text[after] == '>' || text[after].isWhitespace()) {
                return cursor
            }
        }
        cursor++
    }
    return -1
}

private fun findBlockquoteOpenEnd(html: String, openStart: Int): Int {
    var i = openStart + "<blockquote".length
    var inSingleQuote = false
    var inDoubleQuote = false
    while (i < html.length) {
        val c = html[i]
        when {
            c == '"' && !inSingleQuote -> inDoubleQuote = !inDoubleQuote
            c == '\'' && !inDoubleQuote -> inSingleQuote = !inSingleQuote
            c == '>' && !inSingleQuote && !inDoubleQuote -> return i + 1
        }
        i++
    }
    return html.length
}

private fun extractBlockquoteContent(html: String, startAt: Int): Pair<String, Int> {
    var depth = 1
    var i = startAt
    while (i < html.length) {
        val nextOpen = findBlockquoteOpenOutsideCode(html, i)
        val nextClose = html.indexOf("</blockquote>", i, ignoreCase = true)
        if (nextClose < 0) return html.substring(startAt) to html.length
        if (nextOpen >= 0 && nextOpen < nextClose) {
            depth++
            i = nextOpen + "<blockquote".length
        } else {
            depth--
            if (depth == 0) {
                return html.substring(startAt, nextClose) to nextClose + "</blockquote>".length
            }
            i = nextClose + "</blockquote>".length
        }
    }
    return html.substring(startAt) to html.length
}

private fun processBlockquotesPreservingCode(html: String, level: Int = 0): String {
    val sb = StringBuilder()
    var i = 0

    fun appendWithPrefix(text: String) {
        if (level == 0) {
            sb.append(text)
            return
        }
        val prefix = "> ".repeat(level)
        text.lineSequence().forEach { line ->
            sb.append(prefix)
            if (line.isNotBlank()) sb.append(line)
            sb.append('\n')
        }
    }

    while (i < html.length) {
        val openStart = findBlockquoteOpenOutsideCode(html, i)
        if (openStart < 0) {
            appendWithPrefix(htmlInlineToMarkdown(html.substring(i)))
            break
        }
        if (openStart > i) {
            appendWithPrefix(htmlInlineToMarkdown(html.substring(i, openStart)))
        }
        val openEnd = findBlockquoteOpenEnd(html, openStart)
        val (content, closeEnd) = extractBlockquoteContent(html, openEnd)
        sb.append(processBlockquotesPreservingCode(content, level + 1))
        i = closeEnd
    }
    return if (level == 0) sb.toString() else sb.toString().trimEnd()
}

private val ALLOWED_MARKWON_HTML_TAGS = setOf(
    "b", "i", "u", "s", "em", "strong", "code", "pre", "br", "p", "a",
    "ul", "ol", "li", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote",
    "sup", "sub", "span", "div", "table", "tr", "td", "th", "hr", "img",
    "details", "summary", "mark", "del", "ins"
)

private val HTML_TAG_AT_START = Regex("^<(/?)([A-Za-z][A-Za-z0-9-]*)(?:\\s+[^<>]*)?/?>")
private val AUTOLINK_AT_START = Regex(
    "^<(?:(?:https?://|ftp://|mailto:)[^<>\\s]+|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})>",
    RegexOption.IGNORE_CASE
)

/**
 * Escapes non-HTML angle-bracket expressions (such as Kotlin/Java/C++/TS generics `<T>`, `<String>`,
 * `Map<String, List<T>>`, `<K, V>`, `#include <iostream>`) before passing prose to Markwon's
 * `HtmlPlugin`, while preserving genuine HTML formatting tags (`<b>`, `<i>`, `<sup>`, `<a>`, etc.),
 * CommonMark autolinks (`<https://...>`), and inline code spans (`` `...` ``).
 */
internal fun escapeNonHtmlAngleBrackets(markdown: String): String {
    if ('<' !in markdown) return markdown
    val out = StringBuilder(markdown.length + 16)
    var i = 0
    while (i < markdown.length) {
        val ch = markdown[i]
        // Never touch inline code spans (`...`) because CommonMark does not decode entities inside code.
        if (ch == '`') {
            val ticks = markdown.substring(i).takeWhile { it == '`' }.length
            val delimiter = "`".repeat(ticks)
            val closing = markdown.indexOf(delimiter, i + ticks)
            val end = if (closing >= 0) closing + ticks else markdown.length
            out.append(markdown, i, end)
            i = end
            continue
        }
        if (ch == '<' && !isEscaped(markdown, i)) {
            val rest = markdown.substring(i)
            val autoLink = AUTOLINK_AT_START.find(rest)
            if (autoLink != null) {
                out.append(autoLink.value)
                i += autoLink.value.length
                continue
            }
            val tagMatch = HTML_TAG_AT_START.find(rest)
            if (tagMatch != null) {
                val isClosing = tagMatch.groupValues[1] == "/"
                val rawName = tagMatch.groupValues[2]
                val lowerName = rawName.lowercase()
                val isSingleLetter = rawName.length == 1
                val precededByAsciiIdent = i > 0 && (
                    (markdown[i - 1].code < 128 && markdown[i - 1].isLetterOrDigit()) ||
                        markdown[i - 1] == '_'
                    )
                // Treat opening uppercase single-letter tags like <T>/<S>/<A>/<B> or opening single-letter tags
                // glued to an ASCII identifier (e.g. List<S>, Option<I>) as type generics, never closing tags like </b>.
                val treatAsGeneric = !isClosing && isSingleLetter && (rawName[0].isUpperCase() || precededByAsciiIdent)
                if (lowerName in ALLOWED_MARKWON_HTML_TAGS && !treatAsGeneric) {
                    out.append(tagMatch.value)
                    i += tagMatch.value.length
                    continue
                }
            }
            val next = markdown.getOrNull(i + 1)
            if (next != null && (next.isLetter() || next == '/' || next == '!' || next == '?')) {
                out.append("&lt;")
                i++
                continue
            }
        }
        out.append(ch)
        i++
    }
    return out.toString()
}
