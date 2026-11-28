package cn.adgry.maling.ui.components

import java.net.URI
import java.util.Locale

/**
 * 单条网页参考来源（完全离线提取，零外部 Favicon CDN 依赖）。
 */
data class WebSource(
    val index: Int,
    val title: String,
    val url: String,
    val host: String,
    val snippet: String = "",
    val toolName: String = "",
)

private const val MAX_WEB_SOURCES_PER_TURN = 24
private const val MAX_PROSE_SCAN_CHARS = 128_000
private val SEARCH_BLOCK_HEADER_REGEX = Regex("""^【\d+】\s*(.*)$""")
private val INLINE_CODE_SPAN_REGEX = Regex("""`[^`\r\n]+`""")
private val MARKDOWN_LINK_REGEX = Regex("""\[([^\]\r\n]{1,140})\]\(([^()\r\n]+(?:\([^()\r\n]*\)[^()\r\n]*)*)\)""")
private val BARE_HTTP_URL_REGEX = Regex("""https?://[^\s<>"'`]+""", RegexOption.IGNORE_CASE)
private val WHITESPACE_RUN_REGEX = Regex("""\s+""")
private val TRAILING_URL_PUNCT = setOf(
    '.', ',', ';', ':', '!', '?', '"', '\'', '>', ']', '}',
    '，', '。', '；', '：', '！', '？', '】', '」', '』', '》', '）', '、',
)

private class MutableWebSource(
    var title: String,
    var hasExplicitTitle: Boolean,
    val url: String,
    val host: String,
    var snippet: String,
    val toolName: String,
)

/**
 * 从单个 [ChatRenderItem.AssistantTurn] 的工具步骤（`web_search`、`browser_render`、`http_request`、`open_url`）
 * 与最终正文 Markdown 链接 `[title](https://...)` 中提取去重后的网页参考来源（严格仅允许 `http` / `https`）。
 */
fun extractTurnWebSources(turn: ChatRenderItem.AssistantTurn): List<WebSource> {
    val dedup = LinkedHashMap<String, MutableWebSource>()

    fun addCandidate(title: String, rawUrl: String, snippet: String, toolName: String) {
        val cleanUrl = sanitizeHttpUrl(rawUrl) ?: return
        val host = extractCleanHost(cleanUrl) ?: return
        val key = canonicalUrlKey(cleanUrl)
        val cleanTitle = cleanInlineText(title, maxChars = 120)
        val cleanSnippet = cleanInlineText(snippet, maxChars = 220)
        // 先查已有键，确保即使已达上限也能用正文中的显式标题/摘要升级此前仅含裸域名的记录
        val existing = dedup[key]
        if (existing != null) {
            if (!existing.hasExplicitTitle && cleanTitle.isNotBlank()) {
                existing.title = cleanTitle
                existing.hasExplicitTitle = true
            }
            if (existing.snippet.isBlank() && cleanSnippet.isNotBlank()) {
                existing.snippet = cleanSnippet
            }
            return
        }
        if (dedup.size >= MAX_WEB_SOURCES_PER_TURN) return
        dedup[key] = MutableWebSource(
            title = cleanTitle.ifBlank { host },
            hasExplicitTitle = cleanTitle.isNotBlank(),
            url = cleanUrl,
            host = host,
            snippet = cleanSnippet,
            toolName = toolName,
        )
    }

    // 1. 工具步骤中的网页来源（web_search 【n】 结果块 / browser_render / http_request / open_url）
    for (step in turn.processSteps) {
        if (step !is ProcessStep.ToolStep) continue
        if (step.isError || step.isAborted) continue
        val normTool = step.call.name.trim().lowercase(Locale.ROOT)
        val resText = step.resultMsg?.toolResult.orEmpty()
        when (normTool) {
            "web_search" -> {
                for (parsed in parseWebSearchResultBlocks(resText, toolName = step.call.name)) {
                    addCandidate(parsed.title, parsed.url, parsed.snippet, parsed.toolName)
                }
            }
            "browser_render", "http_request", "open_url" -> {
                val args = parseClaudeToolArgs(step.call.argsJson)
                val argUrl = args["url"] ?: args["uri"] ?: args["link"]
                if (!argUrl.isNullOrBlank()) {
                    val snippet = extractPreviewSnippet(resText)
                    addCandidate(title = "", rawUrl = argUrl, snippet = snippet, toolName = step.call.name)
                }
            }
        }
    }

    // 2. 正文中的 Markdown 链接 [title](https://...)（线性 O(N) 剔除代码块、掩码行内代码并跳过 ![alt](url) 图片嵌入）
    val prose = turn.anchorMessage.content
    if (prose.isNotBlank() && prose.contains("](")) {
        val cappedProse = if (prose.length > MAX_PROSE_SCAN_CHARS) prose.substring(0, MAX_PROSE_SCAN_CHARS) else prose
        val stripped = stripFencedCodeBlocksLinear(cappedProse)
        val masked = if (stripped.contains('`')) {
            INLINE_CODE_SPAN_REGEX.replace(stripped) { " ".repeat(it.value.length) }
        } else {
            stripped
        }
        for (m in MARKDOWN_LINK_REGEX.findAll(masked)) {
            // 跳过 Markdown 图片嵌入 ![alt](https://...)
            if (m.range.first > 0 && masked[m.range.first - 1] == '!') continue
            val label = m.groupValues[1].trim()
            val rawHref = m.groupValues[2].trim().substringBefore(' ')
            addCandidate(title = label, rawUrl = rawHref, snippet = "", toolName = "markdown")
        }
    }

    return dedup.values.mapIndexed { idx, src ->
        WebSource(
            index = idx + 1,
            title = src.title,
            url = src.url,
            host = src.host,
            snippet = src.snippet,
            toolName = src.toolName,
        )
    }
}

/**
 * 统计 `web_search` 工具结果文本中解析出的有效独立 `http`/`https` 来源条数（用于时间线微标）。
 */
fun countWebSourcesInResult(resultText: String): Int {
    if (resultText.isBlank()) return 0
    val seen = HashSet<String>()
    for (src in parseWebSearchResultBlocks(resultText)) {
        seen.add(canonicalUrlKey(src.url))
    }
    return seen.size
}

/**
 * 解析 `ExtraTools.parseDuckDuckGoHtml` 输出的 `【n】标题\n  https://...\n  摘要` 文本块。
 */
internal fun parseWebSearchResultBlocks(
    resultText: String,
    toolName: String = "web_search",
): List<WebSource> {
    if (resultText.isBlank()) return emptyList()
    val lines = resultText.lines()
    val results = ArrayList<WebSource>()
    var curTitle: String? = null
    var curUrl: String? = null
    val curSnippet = StringBuilder()

    fun flushBlock() {
        val u = curUrl?.let { sanitizeHttpUrl(it) }
        val h = u?.let { extractCleanHost(it) }
        if (u != null && h != null) {
            results.add(
                WebSource(
                    index = results.size + 1,
                    title = cleanInlineText(curTitle.orEmpty(), 120).ifBlank { h },
                    url = u,
                    host = h,
                    snippet = cleanInlineText(curSnippet.toString(), 220),
                    toolName = toolName,
                ),
            )
        }
        curTitle = null
        curUrl = null
        curSnippet.setLength(0)
    }

    for (rawLine in lines) {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) continue
        val headerMatch = SEARCH_BLOCK_HEADER_REGEX.matchEntire(trimmed)
        if (headerMatch != null) {
            flushBlock()
            curTitle = headerMatch.groupValues[1].trim()
            continue
        }
        if (curTitle != null) {
            if (curUrl == null) {
                val urlMatch = BARE_HTTP_URL_REGEX.find(trimmed)
                if (urlMatch != null) {
                    curUrl = urlMatch.value
                    continue
                }
            }
            if (curSnippet.isNotEmpty()) curSnippet.append(' ')
            curSnippet.append(trimmed)
        }
    }
    flushBlock()
    return results
}

/**
 * 严格校验并清理 URL：仅放行 `http` / `https` 且存在合法 host，安全剥离末尾标点并保留成对括号。
 */
internal fun sanitizeHttpUrl(raw: String): String? {
    var s = raw.trim()
    if (s.isEmpty()) return null
    if (s.startsWith("<") && s.endsWith(">") && s.length > 2) {
        s = s.substring(1, s.length - 1).trim()
    }
    if (s.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null

    while (s.isNotEmpty()) {
        val last = s.last()
        if (last in TRAILING_URL_PUNCT) {
            s = s.dropLast(1)
        } else if (last == ')' && s.count { it == ')' } > s.count { it == '(' }) {
            s = s.dropLast(1)
        } else {
            break
        }
    }

    val uri = runCatching { URI(s) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.trim()
    if (host.isNullOrEmpty()) return null
    val isBracketedIpv6 = host.startsWith("[") && host.endsWith("]")
    if (!isBracketedIpv6 && !host.contains('.')) return null
    return s
}

/**
 * 线性 O(N) 按行剔除围栏代码块（含未闭合尾部围栏），避免正则回溯与流式半截代码块中的示例链接泄漏。
 */
internal fun stripFencedCodeBlocksLinear(text: String): String {
    if (!text.contains("```") && !text.contains("~~~")) return text
    val out = StringBuilder(text.length)
    var fenceChar: Char? = null
    var fenceLen = 0
    for (line in text.lineSequence()) {
        val leadSpaces = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }
        val rest = if (leadSpaces <= 3 && leadSpaces < line.length) line.substring(leadSpaces) else null
        if (fenceChar == null) {
            if (rest != null && (rest.startsWith("```") || rest.startsWith("~~~"))) {
                val ch = rest[0]
                var count = 0
                while (count < rest.length && rest[count] == ch) count++
                // CommonMark: 反引号围栏 info string 中不得包含反引号
                val info = rest.substring(count)
                if (count >= 3 && (ch == '~' || !info.contains('`'))) {
                    fenceChar = ch
                    fenceLen = count
                    continue
                }
            }
            out.append(line).append('\n')
        } else {
            if (rest != null && rest.isNotEmpty() && rest[0] == fenceChar) {
                var count = 0
                while (count < rest.length && rest[count] == fenceChar) count++
                if (count >= fenceLen && rest.substring(count).isBlank()) {
                    fenceChar = null
                    fenceLen = 0
                }
            }
        }
    }
    return out.toString()
}

private fun extractCleanHost(url: String): String? {
    val host = runCatching { URI(url).host }.getOrNull()?.trim()?.lowercase(Locale.ROOT)
    if (host.isNullOrEmpty()) return null
    return host.removePrefix("www.")
}

private fun canonicalUrlKey(url: String): String {
    val uri = runCatching { URI(url) }.getOrNull() ?: return url.lowercase(Locale.ROOT)
    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
    val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
    val port = uri.port.takeIf {
        it > 0 && !((scheme == "http" && it == 80) || (scheme == "https" && it == 443))
    }
    val path = (uri.rawPath ?: "").trimEnd('/')
    val query = uri.rawQuery?.let { "?$it" }.orEmpty()
    return buildString {
        append(scheme).append("://").append(host)
        if (port != null) append(':').append(port)
        append(path).append(query)
    }
}

private fun extractPreviewSnippet(resultText: String): String {
    if (resultText.isBlank()) return ""
    val trimmed = resultText.trim()
    if (trimmed.startsWith("ERROR:", ignoreCase = true)) return ""
    val joined = trimmed.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("http://", ignoreCase = true) && !it.startsWith("https://", ignoreCase = true) }
        .take(3)
        .joinToString(" ")
    return cleanInlineText(joined, maxChars = 180)
}

private fun cleanInlineText(raw: String, maxChars: Int): String {
    val single = raw.replace(WHITESPACE_RUN_REGEX, " ").trim()
    if (single.length <= maxChars) return single
    var end = (maxChars - 1).coerceAtLeast(0)
    if (end > 0 && Character.isHighSurrogate(single[end - 1])) end--
    return single.substring(0, end) + "…"
}
