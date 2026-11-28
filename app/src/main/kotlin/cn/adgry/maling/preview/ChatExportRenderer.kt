package cn.adgry.maling.preview

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.data.WorkspaceConfig
import cn.adgry.maling.util.AppConfig
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** Offline export theme styles for standalone HTML & print-ready PDF output. */
enum class ExportHtmlTheme { LIGHT, DARK, PAPER }

/** Claude Mobile editorial palette presets for native PNG share cards. */
enum class ShareCardTheme { PARCHMENT, CHARCOAL, AMOLED }

/** Headless-testable hex color palette for [ShareCardTheme]. */
internal data class ShareCardPalette(
    val outerBgHex: String,
    val cardBgHex: String,
    val cardStrokeHex: String,
    val accentHex: String,
    val titleHex: String,
    val bodyHex: String,
    val mutedHex: String,
    val dividerHex: String,
    val overflowBgHex: String,
    val overflowFgHex: String,
)

/** Options controlling what sections and visual style appear in exported artifacts. */
data class ChatExportOptions(
    val includeThinking: Boolean = false,
    val includeToolSummary: Boolean = true,
    val theme: ExportHtmlTheme = ExportHtmlTheme.PAPER,
    val appName: String = AppConfig.APP_NAME,
)

/**
 * Wave 6A 100% offline, zero-CDN conversation exporter:
 * - Self-contained HTML5 + `@page` print CSS (strict XSS escaping, zero `<script>`, zero external URLs)
 * - Native Android `StaticLayout` + `Canvas` bounded PNG share cards (`<= 8000px`, zero OOM)
 * - Clean Markdown & JSON exporters + traversal-safe filename sanitization
 */
object ChatExportRenderer {

    const val DEFAULT_SHARE_CARD_WIDTH_PX = 1080
    const val DEFAULT_SHARE_CARD_MAX_HEIGHT_PX = 8000
    const val MAX_SHARE_CARD_BODY_CHARS = 20_000
    const val MAX_QUOTE_DEPTH = 16
    const val OVERFLOW_FOOTER_TEXT = "…内容过长已截断，完整内容请导出 HTML/PDF"
    private const val SHARE_DIR_NAME = "preview_share"

    private val exportJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val HEADING_REGEX = Regex("^(#{1,6})\\s+(.*)$")
    private val HR_REGEX = Regex("^\\s*(?:[-*_]\\s*){3,}$")
    private val UL_ITEM_REGEX = Regex("^\\s*[-*+]\\s+(.*)$")
    private val OL_ITEM_REGEX = Regex("^\\s*\\d+\\.\\s+(.*)$")
    private val TASK_ITEM_REGEX = Regex("^\\[([ xX])\\]\\s+(.*)$")
    private val FENCE_START_REGEX = Regex("^\\s*```\\s*([a-zA-Z0-9_+.#-]*).*$")
    private val FENCE_END_REGEX = Regex("^\\s*```\\s*$")
    private val TABLE_SEP_CELL_REGEX = Regex("^:?-{3,}:?$")

    private val INLINE_LINK_REGEX = Regex("\\[([^\\]]+)]\\(([^)\\s]+)\\)")
    private val INLINE_BOLD_REGEX = Regex("\\*\\*(.+?)\\*\\*")
    private val INLINE_STRIKE_REGEX = Regex("~~(.+?)~~")
    private val INLINE_ITALIC_REGEX = Regex("(?<!\\*)\\*(?!\\*)([^*\\n]+?)(?<!\\*)\\*(?!\\*)")

    /** Strictly escapes HTML metacharacters (`& < > " '`) to prevent XSS injection. */
    fun escapeHtml(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Produces a safe filename inside `preview_share/` free of traversal or control characters.
     * Optional [suffix] (e.g. session ID / timestamp) is sanitized and appended AFTER truncating
     * the title stem to 36 chars so long titles never collide or overwrite active shared files.
     */
    fun sanitizeExportFileName(
        rawTitle: String,
        ext: String,
        suffix: String = "",
    ): String {
        val cleanExt = ext.trim().trimStart('.').replace(Regex("[^A-Za-z0-9]"), "").ifBlank { "txt" }.take(12)
        val leaf = rawTitle.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace('\u0000', '_')
        val stem = leaf
            .replace(Regex("[^\\p{L}\\p{N}_-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '-')
            .take(36)
            .ifBlank { "maling_export" }
        val cleanSuffix = suffix.trim()
            .replace(Regex("[^A-Za-z0-9_-]"), "")
            .trim('_', '-')
            .take(24)
        return if (cleanSuffix.isNotEmpty()) {
            "${stem}_${cleanSuffix}.$cleanExt"
        } else {
            "$stem.$cleanExt"
        }
    }

    /**
     * Converts Markdown text to strict-escaped, zero-script, offline-safe HTML.
     * Supports fenced code blocks, headings, GFM tables, lists/checklists, blockquotes
     * (recursion capped at [MAX_QUOTE_DEPTH]), horizontal rules, inline code,
     * bold/italic/strikethrough, and scheme-filtered links.
     */
    fun markdownToSafeHtml(rawMarkdown: String, depth: Int = 0): String {
        if (rawMarkdown.isBlank()) return ""
        val lines = rawMarkdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = StringBuilder(rawMarkdown.length + 128)
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }

            // 1. Fenced code block
            val fenceMatch = FENCE_START_REGEX.matchEntire(line)
            if (fenceMatch != null) {
                val lang = fenceMatch.groupValues[1].trim()
                i++
                val codeBuf = StringBuilder()
                while (i < lines.size && !FENCE_END_REGEX.matches(lines[i])) {
                    if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                    codeBuf.append(lines[i])
                    i++
                }
                if (i < lines.size) i++ // consume closing fence
                out.append("<div class=\"code-wrap\">")
                if (lang.isNotEmpty()) {
                    out.append("<div class=\"code-lang\">").append(escapeHtml(lang)).append("</div>")
                }
                out.append("<pre><code>").append(escapeHtml(codeBuf.toString())).append("</code></pre></div>\n")
                continue
            }

            // 2. Horizontal rule
            if (HR_REGEX.matches(line)) {
                out.append("<hr />\n")
                i++
                continue
            }

            // 3. ATX Heading
            val headingMatch = HEADING_REGEX.matchEntire(trimmed)
            if (headingMatch != null) {
                val level = headingMatch.groupValues[1].length.coerceIn(1, 6)
                out.append("<h").append(level).append(">")
                    .append(renderInlineSafeHtml(headingMatch.groupValues[2].trim()))
                    .append("</h").append(level).append(">\n")
                i++
                continue
            }

            // 4. GFM Table (header + separator row)
            if (i + 1 < lines.size && isTableHeaderAndSeparator(lines[i], lines[i + 1])) {
                val headers = splitTableCells(lines[i])
                val alignments = parseTableAlignments(lines[i + 1], headers.size)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].contains('|') && lines[i].trim().isNotEmpty()) {
                    if (FENCE_START_REGEX.matches(lines[i])) break
                    rows.add(splitTableCells(lines[i]))
                    i++
                }
                out.append("<div class=\"table-wrap\"><table><thead><tr>")
                headers.forEachIndexed { col, cell ->
                    val alignAttr = alignments.getOrNull(col)?.let { " style=\"text-align:$it\"" }.orEmpty()
                    out.append("<th").append(alignAttr).append(">").append(renderInlineSafeHtml(cell)).append("</th>")
                }
                out.append("</tr></thead>")
                if (rows.isNotEmpty()) {
                    out.append("<tbody>")
                    rows.forEach { row ->
                        out.append("<tr>")
                        for (col in 0 until headers.size) {
                            val cell = row.getOrElse(col) { "" }
                            val alignAttr = alignments.getOrNull(col)?.let { " style=\"text-align:$it\"" }.orEmpty()
                            out.append("<td").append(alignAttr).append(">").append(renderInlineSafeHtml(cell)).append("</td>")
                        }
                        out.append("</tr>")
                    }
                    out.append("</tbody>")
                }
                out.append("</table></div>\n")
                continue
            }

            // 5. Blockquote (capped at MAX_QUOTE_DEPTH to prevent StackOverflowError on hostile `>>>>...`)
            if (trimmed.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines.add(lines[i].trim().removePrefix(">").removePrefix(" "))
                    i++
                }
                if (depth >= MAX_QUOTE_DEPTH) {
                    out.append("<p>")
                        .append(quoteLines.joinToString("<br />") { renderInlineSafeHtml(it) })
                        .append("</p>\n")
                } else {
                    out.append("<blockquote>")
                        .append(markdownToSafeHtml(quoteLines.joinToString("\n"), depth + 1))
                        .append("</blockquote>\n")
                }
                continue
            }

            // 6. Unordered list (including task list items)
            if (UL_ITEM_REGEX.matches(line)) {
                out.append("<ul>\n")
                while (i < lines.size) {
                    val m = UL_ITEM_REGEX.matchEntire(lines[i]) ?: break
                    val rawItem = m.groupValues[1].trim()
                    val taskMatch = TASK_ITEM_REGEX.matchEntire(rawItem)
                    if (taskMatch != null) {
                        val checked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
                        val box = if (checked) "☑" else "☐"
                        out.append("<li class=\"task-item\"><span class=\"task-box\">")
                            .append(box)
                            .append("</span> ")
                            .append(renderInlineSafeHtml(taskMatch.groupValues[2]))
                            .append("</li>\n")
                    } else {
                        out.append("<li>").append(renderInlineSafeHtml(rawItem)).append("</li>\n")
                    }
                    i++
                }
                out.append("</ul>\n")
                continue
            }

            // 7. Ordered list
            if (OL_ITEM_REGEX.matches(line)) {
                out.append("<ol>\n")
                while (i < lines.size) {
                    val m = OL_ITEM_REGEX.matchEntire(lines[i]) ?: break
                    out.append("<li>").append(renderInlineSafeHtml(m.groupValues[1].trim())).append("</li>\n")
                    i++
                }
                out.append("</ol>\n")
                continue
            }

            // 8. Paragraph (collect until blank line or structural block)
            val paraLines = mutableListOf<String>()
            while (i < lines.size) {
                val cur = lines[i]
                val curTrim = cur.trim()
                if (curTrim.isEmpty()) break
                if (paraLines.isNotEmpty() && isBlockStart(lines, i)) break
                paraLines.add(cur)
                i++
            }
            out.append("<p>")
                .append(paraLines.joinToString("<br />") { renderInlineSafeHtml(it) })
                .append("</p>\n")
        }
        return out.toString()
    }

    /** Renders an entire [ChatSession] into a standalone, offline, print-ready HTML5 document. */
    fun renderSessionHtml(
        session: ChatSession,
        options: ChatExportOptions = ChatExportOptions(),
    ): String {
        val safeTitle = session.title.ifBlank { "未命名对话" }
        val toolResultsByCallId = session.messages
            .filter { it.role == "tool" && !it.toolCallId.isNullOrBlank() }
            .associateBy { it.toolCallId!! }
        val pairedToolIds = mutableSetOf<String>()
        val bodyHtml = StringBuilder()

        if (!session.summary.isNullOrBlank()) {
            bodyHtml.append("<section class=\"summary-banner\"><div class=\"banner-label\">会话摘要</div><div class=\"md-body\">")
                .append(markdownToSafeHtml(session.summary))
                .append("</div></section>\n")
        }

        val visibleTurns = session.messages.count { it.role == "user" || it.role == "assistant" }
        session.messages.forEach { msg ->
            when (msg.role) {
                "user" -> bodyHtml.append(renderMessageCardHtml(msg, options, toolResultsByCallId, pairedToolIds))
                "assistant" -> bodyHtml.append(renderMessageCardHtml(msg, options, toolResultsByCallId, pairedToolIds))
                "tool" -> {
                    val callId = msg.toolCallId
                    if (options.includeToolSummary && (callId == null || callId !in pairedToolIds)) {
                        bodyHtml.append(renderStandaloneToolHtml(msg))
                    }
                }
                "system" -> {
                    if (msg.content.isNotBlank()) {
                        bodyHtml.append("<div class=\"system-pill\">")
                            .append(escapeHtml(msg.content.take(240)))
                            .append("</div>\n")
                    }
                }
            }
        }

        if (bodyHtml.isEmpty()) {
            bodyHtml.append("<div class=\"empty-state\">该会话暂无消息内容</div>\n")
        }

        val metaParts = buildList {
            session.modelId?.takeIf { it.isNotBlank() }?.let { add("模型：$it") }
            add("消息数：$visibleTurns")
            add("导出时间：${formatExportTimestamp(System.currentTimeMillis())}")
        }
        return wrapHtmlDocument(
            title = safeTitle,
            subtitle = metaParts.joinToString(" · "),
            bodyHtml = bodyHtml.toString(),
            options = options,
        )
    }

    /** Renders a single [Message] into a standalone, offline, print-ready HTML5 document. */
    fun renderMessageHtml(
        title: String,
        message: Message,
        options: ChatExportOptions = ChatExportOptions(),
    ): String {
        val safeTitle = title.ifBlank { "单条消息导出" }
        val cardHtml = renderMessageCardHtml(
            msg = message,
            options = options,
            toolResultsByCallId = emptyMap(),
            pairedToolIds = mutableSetOf(),
        )
        val metaParts = buildList {
            message.model?.takeIf { it.isNotBlank() }?.let { add("模型：$it") }
            if (message.timestamp > 0L) add("时间：${formatExportTimestamp(message.timestamp)}")
            if (message.outputTokens > 0L) add("输出：${message.outputTokens} tokens")
        }.ifEmpty { listOf("导出时间：${formatExportTimestamp(System.currentTimeMillis())}") }

        return wrapHtmlDocument(
            title = safeTitle,
            subtitle = metaParts.joinToString(" · "),
            bodyHtml = cardHtml,
            options = options,
        )
    }

    /** Formats a full [ChatSession] into clean Markdown respecting [options]. */
    fun renderSessionMarkdown(
        session: ChatSession,
        options: ChatExportOptions = ChatExportOptions(),
    ): String = buildString {
        appendLine("# ${session.title.ifBlank { "未命名对话" }}")
        appendLine()
        val meta = buildList {
            session.modelId?.takeIf { it.isNotBlank() }?.let { add("模型: `$it`") }
            add("导出时间: ${formatExportTimestamp(System.currentTimeMillis())}")
        }
        appendLine("> ${meta.joinToString(" · ")}")
        appendLine()
        if (!session.summary.isNullOrBlank()) {
            appendLine("## 会话摘要")
            appendLine(session.summary.trim())
            appendLine()
        }
        session.messages.forEach { msg ->
            when (msg.role) {
                "user" -> {
                    appendLine("## 我")
                    if (msg.imagePaths.isNotEmpty()) {
                        appendLine("_附带图片：${msg.imagePaths.joinToString(", ")}_")
                        appendLine()
                    }
                    appendLine(msg.content.trim())
                    appendLine()
                }
                "assistant" -> {
                    val label = msg.model?.takeIf { it.isNotBlank() } ?: options.appName
                    appendLine("## $label")
                    if (options.includeThinking && !msg.thinking.isNullOrBlank()) {
                        appendLine("<details><summary>思考过程</summary>")
                        appendLine()
                        appendLine(msg.thinking.trim())
                        appendLine()
                        appendLine("</details>")
                        appendLine()
                    }
                    if (options.includeToolSummary && msg.toolCalls.isNotEmpty()) {
                        appendLine("_调用工具：${msg.toolCalls.joinToString(", ") { it.name }}_")
                        appendLine()
                    }
                    if (msg.content.isNotBlank()) {
                        appendLine(msg.content.trim())
                        appendLine()
                    }
                }
                "tool" -> {
                    if (options.includeToolSummary) {
                        val status = formatToolStatus(msg.toolStatus)
                        val name = msg.toolName.orEmpty().ifBlank { "tool" }
                        val preview = (msg.toolResult ?: msg.content).trim().take(240)
                        appendLine("> 工具 `$name` ($status)${if (preview.isNotEmpty()) ": $preview" else ""}")
                        appendLine()
                    }
                }
            }
        }
    }.trimEnd() + "\n"

    /** Formats a single [Message] into clean Markdown respecting [options]. */
    fun renderMessageMarkdown(
        title: String,
        message: Message,
        options: ChatExportOptions = ChatExportOptions(),
    ): String = buildString {
        appendLine("# ${title.ifBlank { "单条消息导出" }}")
        appendLine()
        val speaker = when (message.role) {
            "user" -> "我"
            "assistant" -> message.model?.takeIf { it.isNotBlank() } ?: options.appName
            else -> message.role
        }
        appendLine("> 来源: $speaker")
        appendLine()
        if (options.includeThinking && !message.thinking.isNullOrBlank()) {
            appendLine("## 思考过程")
            appendLine(message.thinking.trim())
            appendLine()
        }
        if (options.includeToolSummary && message.toolCalls.isNotEmpty()) {
            appendLine("_调用工具：${message.toolCalls.joinToString(", ") { it.name }}_")
            appendLine()
        }
        appendLine(message.content.trim())
    }.trimEnd() + "\n"

    /** Serializes a [ChatSession] into pretty UTF-8 JSON. */
    fun renderSessionJson(session: ChatSession): String =
        exportJson.encodeToString(ChatSession.serializer(), session)

    /** Serializes a single [Message] into pretty UTF-8 JSON. */
    fun renderMessageJson(message: Message): String =
        exportJson.encodeToString(Message.serializer(), message)

    /** Converts Markdown into crisp plain text suitable for `StaticLayout` share cards. */
    fun stripMarkdownForCard(raw: String): String {
        if (raw.isBlank()) return ""
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = StringBuilder(raw.length)
        var inFence = false
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                inFence = !inFence
                if (inFence) {
                    val lang = trimmed.removePrefix("```").trim()
                    if (out.isNotEmpty()) out.append('\n')
                    out.append(if (lang.isNotEmpty()) "── $lang ──" else "── 代码 ──")
                } else {
                    out.append("\n────────")
                }
                continue
            }
            if (out.isNotEmpty()) out.append('\n')
            if (inFence) {
                out.append("  ").append(line)
            } else {
                var clean = line
                val heading = HEADING_REGEX.matchEntire(trimmed)
                if (heading != null) {
                    clean = heading.groupValues[2].trim()
                } else if (trimmed.startsWith(">")) {
                    clean = "▎ " + trimmed.removePrefix(">").trim()
                } else {
                    val ul = UL_ITEM_REGEX.matchEntire(line)
                    if (ul != null) {
                        val item = ul.groupValues[1].trim()
                        val task = TASK_ITEM_REGEX.matchEntire(item)
                        clean = if (task != null) {
                            val box = if (task.groupValues[1].equals("x", ignoreCase = true)) "☑" else "☐"
                            "$box ${task.groupValues[2]}"
                        } else {
                            "• $item"
                        }
                    }
                }
                clean = INLINE_LINK_REGEX.replace(clean) { it.groupValues[1] }
                clean = INLINE_BOLD_REGEX.replace(clean) { it.groupValues[1] }
                clean = INLINE_STRIKE_REGEX.replace(clean) { it.groupValues[1] }
                clean = INLINE_ITALIC_REGEX.replace(clean) { it.groupValues[1] }
                clean = clean.replace("`", "")
                out.append(clean)
            }
        }
        return out.toString().trim()
    }

    /** Builds a clean plain-text digest of a full session for long-image PNG sharing. */
    fun buildSessionCardDigest(
        session: ChatSession,
        options: ChatExportOptions = ChatExportOptions(),
    ): String = buildString {
        session.messages.forEach { msg ->
            when (msg.role) {
                "user" -> {
                    if (isNotEmpty()) append("\n\n")
                    append("【我】\n")
                    append(stripMarkdownForCard(msg.content).ifBlank { "[图片消息]" })
                }
                "assistant" -> {
                    if (isNotEmpty()) append("\n\n")
                    val speaker = msg.model?.takeIf { it.isNotBlank() } ?: options.appName
                    append("【$speaker】\n")
                    if (options.includeThinking && !msg.thinking.isNullOrBlank()) {
                        append("思考：").append(stripMarkdownForCard(msg.thinking).take(400)).append("\n\n")
                    }
                    if (options.includeToolSummary && msg.toolCalls.isNotEmpty()) {
                        append("工具：").append(msg.toolCalls.joinToString(" · ") { it.name }).append("\n\n")
                    }
                    append(stripMarkdownForCard(msg.content))
                }
            }
        }
    }.ifBlank { "（该会话暂无可分享文本内容）" }

    /** Resolves exact Claude Mobile hex palette for [theme] (JVM-testable without Android Color stubs). */
    internal fun resolveShareCardPalette(theme: ShareCardTheme): ShareCardPalette = when (theme) {
        ShareCardTheme.PARCHMENT -> ShareCardPalette(
            outerBgHex = "#FAF9F5",
            cardBgHex = "#FFFFFF",
            cardStrokeHex = "#E5E1D6",
            accentHex = "#B85635",
            titleHex = "#141413",
            bodyHex = "#262624",
            mutedHex = "#6E6A63",
            dividerHex = "#E5E1D6",
            overflowBgHex = "#F6EDE7",
            overflowFgHex = "#9A4224",
        )
        ShareCardTheme.CHARCOAL -> ShareCardPalette(
            outerBgHex = "#1F1E1D",
            cardBgHex = "#262624",
            cardStrokeHex = "#3E3D3A",
            accentHex = "#D97757",
            titleHex = "#ECEBE6",
            bodyHex = "#DEDCD5",
            mutedHex = "#9E9C96",
            dividerHex = "#383733",
            overflowBgHex = "#362720",
            overflowFgHex = "#E9A288",
        )
        ShareCardTheme.AMOLED -> ShareCardPalette(
            outerBgHex = "#000000",
            cardBgHex = "#121210",
            cardStrokeHex = "#292826",
            accentHex = "#D97757",
            titleHex = "#F2F1EC",
            bodyHex = "#E0DED7",
            mutedHex = "#96948E",
            dividerHex = "#262522",
            overflowBgHex = "#2C1E18",
            overflowFgHex = "#E9A288",
        )
    }

    /**
     * Renders a crisp native Android share card [Bitmap] using `StaticLayout` + `Canvas`.
     * Bounded strictly by [maxHeightPx] (`<= 8000px`) with clean line-boundary clipping and
     * [OVERFLOW_FOOTER_TEXT] when content exceeds the height budget so it never OOMs.
     */
    fun renderShareCardBitmap(
        title: String,
        model: String?,
        content: String,
        darkTheme: Boolean,
        widthPx: Int = DEFAULT_SHARE_CARD_WIDTH_PX,
        maxHeightPx: Int = DEFAULT_SHARE_CARD_MAX_HEIGHT_PX,
        cardTheme: ShareCardTheme = if (darkTheme) ShareCardTheme.CHARCOAL else ShareCardTheme.PARCHMENT,
        editorialTypeface: Typeface? = null,
        monoTypeface: Typeface? = null,
    ): Bitmap {
        val safeW = widthPx.coerceIn(480, 1440)
        val safeMaxH = maxHeightPx.coerceIn(640, DEFAULT_SHARE_CARD_MAX_HEIGHT_PX)
        val scale = safeW / 1080f

        val outerPad = (44f * scale).roundToIntCompat()
        val cardPad = (48f * scale).roundToIntCompat()
        val innerWidth = (safeW - outerPad * 2 - cardPad * 2).coerceAtLeast(200)

        val palette = resolveShareCardPalette(cardTheme)
        val outerBg = Color.parseColor(palette.outerBgHex)
        val cardBg = Color.parseColor(palette.cardBgHex)
        val cardStroke = Color.parseColor(palette.cardStrokeHex)
        val accentColor = Color.parseColor(palette.accentHex)
        val titleColor = Color.parseColor(palette.titleHex)
        val bodyColor = Color.parseColor(palette.bodyHex)
        val mutedColor = Color.parseColor(palette.mutedHex)
        val dividerColor = Color.parseColor(palette.dividerHex)
        val overflowBg = Color.parseColor(palette.overflowBgHex)
        val overflowFg = Color.parseColor(palette.overflowFgHex)

        val resolvedEditorial = editorialTypeface ?: Typeface.SERIF
        val resolvedMono = monoTypeface ?: Typeface.MONOSPACE

        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = 28f * scale
            typeface = Typeface.create(resolvedEditorial, Typeface.BOLD)
        }
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = mutedColor
            textSize = 22f * scale
            typeface = resolvedMono
        }
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = titleColor
            textSize = 40f * scale
            typeface = Typeface.create(resolvedEditorial, Typeface.BOLD)
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bodyColor
            textSize = 31f * scale
            typeface = resolvedEditorial
        }
        val overflowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = overflowFg
            textSize = 24f * scale
            typeface = Typeface.create(resolvedEditorial, Typeface.BOLD)
        }

        val displayTitle = title.ifBlank { AppConfig.APP_NAME }
        val metaText = buildList {
            model?.takeIf { it.isNotBlank() }?.let { add(it) }
            add(formatExportTimestamp(System.currentTimeMillis()))
        }.joinToString(" · ")
        val rawCleanBody = stripMarkdownForCard(content).ifBlank { "（无文本内容）" }
        val wasCharCapped = rawCleanBody.length > MAX_SHARE_CARD_BODY_CHARS
        val cleanBody = if (wasCharCapped) rawCleanBody.take(MAX_SHARE_CARD_BODY_CHARS) else rawCleanBody

        val titleLayout = StaticLayout.Builder
            .obtain(displayTitle, 0, displayTitle.length, titlePaint, innerWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(6f * scale, 1.15f)
            .setMaxLines(3)
            .build()

        val accentBarH = (8f * scale).roundToIntCompat()
        val brandRowH = (42f * scale).roundToIntCompat()
        val gapSm = (16f * scale).roundToIntCompat()
        val gapMd = (26f * scale).roundToIntCompat()
        val footerH = (48f * scale).roundToIntCompat()
        val overflowBannerH = (74f * scale).roundToIntCompat()

        val headerHeight = accentBarH + cardPad + brandRowH + gapSm + titleLayout.height + gapSm +
            (32f * scale).roundToIntCompat() + gapMd + 2 + gapMd
        val bottomChromeHeight = gapMd + 2 + gapSm + footerH + cardPad

        val maxPossibleBodyH = (safeMaxH - outerPad * 2 - headerHeight - bottomChromeHeight)
            .coerceAtLeast((120f * scale).roundToIntCompat())
        val approxLineH = (bodyPaint.fontSpacing * 1.25f + 10f * scale).coerceAtLeast(16f * scale)
        val maxTextLines = (ceil(maxPossibleBodyH / approxLineH).toInt() + 4).coerceIn(8, 300)

        val bodyLayout = StaticLayout.Builder
            .obtain(cleanBody, 0, cleanBody.length, bodyPaint, innerWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(10f * scale, 1.25f)
            .setMaxLines(maxTextLines)
            .build()

        val wasLineCapped = bodyLayout.lineCount >= maxTextLines &&
            bodyLayout.getLineEnd(bodyLayout.lineCount - 1) < cleanBody.length
        val naturalTotalH = outerPad * 2 + headerHeight + bodyLayout.height + bottomChromeHeight
        val isTruncated = wasCharCapped || wasLineCapped || naturalTotalH > safeMaxH

        val maxBodyH = if (isTruncated) {
            (safeMaxH - outerPad * 2 - headerHeight - bottomChromeHeight - gapSm - overflowBannerH)
                .coerceAtLeast((120f * scale).roundToIntCompat())
        } else {
            bodyLayout.height
        }

        var visibleBodyH = bodyLayout.height
        if (isTruncated && bodyLayout.height > maxBodyH) {
            var lastFitLine = 0
            for (lineIdx in 0 until bodyLayout.lineCount) {
                if (bodyLayout.getLineBottom(lineIdx) <= maxBodyH) {
                    lastFitLine = lineIdx + 1
                } else {
                    break
                }
            }
            visibleBodyH = if (lastFitLine > 0) bodyLayout.getLineBottom(lastFitLine - 1) else maxBodyH
        }

        val finalCardH = headerHeight + visibleBodyH +
            (if (isTruncated) gapSm + overflowBannerH else 0) + bottomChromeHeight
        val finalBitmapH = (outerPad * 2 + finalCardH).coerceIn(320, safeMaxH)

        val bitmap = Bitmap.createBitmap(safeW, finalBitmapH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(outerBg)

        val cardRect = RectF(
            outerPad.toFloat(),
            outerPad.toFloat(),
            (safeW - outerPad).toFloat(),
            (finalBitmapH - outerPad).toFloat(),
        )
        val cornerR = 32f * scale
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = cardBg
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * scale
            color = cardStroke
        }
        canvas.drawRoundRect(cardRect, cornerR, cornerR, fillPaint)
        canvas.drawRoundRect(cardRect, cornerR, cornerR, strokePaint)

        // Top accent strip clipped inside card bounds
        canvas.save()
        val clipPath = android.graphics.Path().apply {
            addRoundRect(cardRect, cornerR, cornerR, android.graphics.Path.Direction.CW)
        }
        canvas.clipPath(clipPath)
        fillPaint.color = accentColor
        canvas.drawRect(cardRect.left, cardRect.top, cardRect.right, cardRect.top + accentBarH, fillPaint)

        val contentLeft = (outerPad + cardPad).toFloat()
        var cursorY = outerPad + accentBarH + cardPad

        // Brand row with crisp vector 12-ray Terracotta Starburst
        val starRadius = 15f * scale
        val starCx = contentLeft + starRadius
        val starCy = cursorY + brandRowH * 0.52f
        drawClaudeStarburst(canvas, starCx, starCy, starRadius, accentColor)
        val brandTextLeft = contentLeft + starRadius * 2f + 12f * scale
        val brandAvailW = (innerWidth - (brandTextLeft - contentLeft)).coerceAtLeast(80f)
        val ellipsizedBrand = TextUtils.ellipsize(
            AppConfig.APP_NAME,
            brandPaint,
            brandAvailW,
            TextUtils.TruncateAt.END,
        ).toString()
        val brandBaseline = starCy - (brandPaint.descent() + brandPaint.ascent()) / 2f
        canvas.drawText(ellipsizedBrand, brandTextLeft, brandBaseline, brandPaint)
        cursorY += brandRowH + gapSm

        // Title
        canvas.save()
        canvas.translate(contentLeft, cursorY.toFloat())
        titleLayout.draw(canvas)
        canvas.restore()
        cursorY += titleLayout.height + gapSm

        // Meta row (ellipsized to innerWidth so long model names never overflow right edge)
        val ellipsizedMeta = TextUtils.ellipsize(
            metaText,
            metaPaint,
            innerWidth.toFloat(),
            TextUtils.TruncateAt.END,
        ).toString()
        canvas.drawText(ellipsizedMeta, contentLeft, cursorY + metaPaint.textSize, metaPaint)
        cursorY += (32f * scale).roundToIntCompat() + gapMd

        // Header divider
        fillPaint.color = dividerColor
        canvas.drawRect(contentLeft, cursorY.toFloat(), contentLeft + innerWidth, cursorY + 2f, fillPaint)
        cursorY += 2 + gapMd

        // Body text (strictly clipped at whole line boundary if truncated)
        canvas.save()
        canvas.translate(contentLeft, cursorY.toFloat())
        canvas.clipRect(0, 0, innerWidth, visibleBodyH)
        bodyLayout.draw(canvas)
        canvas.restore()
        cursorY += visibleBodyH

        // Overflow truncation banner if needed
        if (isTruncated) {
            cursorY += gapSm
            val bannerRect = RectF(
                contentLeft,
                cursorY.toFloat(),
                contentLeft + innerWidth,
                (cursorY + overflowBannerH).toFloat(),
            )
            fillPaint.color = overflowBg
            canvas.drawRoundRect(bannerRect, 16f * scale, 16f * scale, fillPaint)
            val textY = bannerRect.centerY() - (overflowPaint.descent() + overflowPaint.ascent()) / 2f
            val overflowAvailW = (innerWidth - 48f * scale).coerceAtLeast(80f)
            val ellipsizedOverflow = TextUtils.ellipsize(
                OVERFLOW_FOOTER_TEXT,
                overflowPaint,
                overflowAvailW,
                TextUtils.TruncateAt.END,
            ).toString()
            canvas.drawText(ellipsizedOverflow, contentLeft + 24f * scale, textY, overflowPaint)
            cursorY += overflowBannerH
        }

        // Footer divider & attribution
        cursorY += gapMd
        fillPaint.color = dividerColor
        canvas.drawRect(contentLeft, cursorY.toFloat(), contentLeft + innerWidth, cursorY + 2f, fillPaint)
        cursorY += 2 + gapSm
        val footerLabel = "由 ${AppConfig.APP_NAME} 本地生成 · 离线长图卡片"
        val ellipsizedFooter = TextUtils.ellipsize(
            footerLabel,
            metaPaint,
            innerWidth.toFloat(),
            TextUtils.TruncateAt.END,
        ).toString()
        canvas.drawText(ellipsizedFooter, contentLeft, cursorY + metaPaint.textSize, metaPaint)

        canvas.restore()
        return bitmap
    }

    /**
     * Renders and compresses a PNG share card atomically into `cacheDir/preview_share/`,
     * recycling the temporary [Bitmap] safely in `finally`.
     */
    fun saveShareCardPng(
        context: Context,
        title: String,
        model: String?,
        content: String,
        darkTheme: Boolean,
        widthPx: Int = DEFAULT_SHARE_CARD_WIDTH_PX,
        maxHeightPx: Int = DEFAULT_SHARE_CARD_MAX_HEIGHT_PX,
        cardTheme: ShareCardTheme = if (darkTheme) ShareCardTheme.CHARCOAL else ShareCardTheme.PARCHMENT,
        editorialTypeface: Typeface? = null,
        monoTypeface: Typeface? = null,
    ): File {
        val shareDir = File(context.cacheDir, SHARE_DIR_NAME).apply { mkdirs() }
        val suffix = "${System.currentTimeMillis() % 1_000_000L}_${System.nanoTime() % 10_000L}"
        val fileName = sanitizeExportFileName("card_$title", "png", suffix = suffix)
        val outFile = File(shareDir, fileName)
        val tmpFile = File(shareDir, ".$fileName.tmp")

        var bitmap: Bitmap? = null
        var succeeded = false
        try {
            bitmap = renderShareCardBitmap(
                title = title,
                model = model,
                content = content,
                darkTheme = darkTheme,
                widthPx = widthPx,
                maxHeightPx = maxHeightPx,
                cardTheme = cardTheme,
                editorialTypeface = editorialTypeface,
                monoTypeface = monoTypeface,
            )
            FileOutputStream(tmpFile).use { fos ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    throw IOException("PNG 压缩失败")
                }
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmpFile.renameTo(outFile)) {
                if (outFile.exists()) outFile.delete()
                if (!tmpFile.renameTo(outFile)) {
                    throw IOException("保存长图文件失败")
                }
            }
            succeeded = true
            return outFile
        } finally {
            if (bitmap != null && !bitmap.isRecycled) {
                bitmap.recycle()
            }
            if (!succeeded) {
                if (tmpFile.exists()) runCatching { tmpFile.delete() }
                if (outFile.exists()) runCatching { outFile.delete() }
            }
        }
    }

    /** Resolves a canonical, traversal-safe `<title>_card.png` file inside `<workspaceDir>/exports/`. */
    internal fun resolveSafeWorkspaceCardFile(
        workspaceDir: File,
        title: String,
        suffix: String = "${System.currentTimeMillis() % 100_000L}",
    ): Result<File> = runCatching {
        val exportsCanonical = File(workspaceDir, "exports").canonicalFile
        val cleanSuffix = suffix.trim().replace(Regex("[^A-Za-z0-9_-]"), "").take(16)
        val combinedSuffix = if (cleanSuffix.isNotEmpty()) "${cleanSuffix}_card" else "card"
        val fileName = sanitizeExportFileName(rawTitle = title, ext = "png", suffix = combinedSuffix)
        val target = File(exportsCanonical, fileName).canonicalFile
        val prefix = exportsCanonical.path.trimEnd(File.separatorChar) + File.separator
        if (!target.path.startsWith(prefix)) {
            throw SecurityException("导出路径越界：$fileName")
        }
        target
    }

    /**
     * Saves a rendered share card [Bitmap] atomically into `<workspaceDir>/exports/<title>_card.png`
     * with strict canonical containment so users can preview it directly inside `WorkspaceScreen`.
     */
    fun saveShareCardToWorkspace(
        workspaceDir: File,
        bitmap: Bitmap,
        title: String,
    ): Result<String> = runCatching {
        if (bitmap.isRecycled) throw IllegalStateException("长图位图已释放")
        val target = resolveSafeWorkspaceCardFile(workspaceDir, title).getOrThrow()
        val parent = target.parentFile ?: throw IOException("无法解析工作区导出目录")
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw IOException("无法创建工作区导出目录")
        }
        val tmpFile = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        var moved = false
        try {
            FileOutputStream(tmpFile).use { fos ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    throw IOException("PNG 压缩失败")
                }
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmpFile.renameTo(target)) {
                if (target.exists()) target.delete()
                if (!tmpFile.renameTo(target)) {
                    throw IOException("保存工作区长图失败")
                }
            }
            moved = true
            "exports/${target.name}"
        } finally {
            if (!moved && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    /**
     * Saves a rendered share card [Bitmap] to the system Gallery via scoped `MediaStore` (`Pictures/MaLing`)
     * on API 29+ (zero Manifest storage permissions required), falling back cleanly to `workspaceDir/exports/`
     * on API 26–28 or restricted environments.
     */
    fun saveShareCardToGallery(
        context: Context,
        bitmap: Bitmap,
        title: String,
    ): Result<String> = runCatching {
        if (bitmap.isRecycled) throw IllegalStateException("长图位图已释放")
        val configuredWs = WorkspaceConfig.dir.trim()
        val fallbackWsDir = if (configuredWs.isNotEmpty()) File(configuredWs) else File(context.filesDir, "workspace")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val rel = saveShareCardToWorkspace(fallbackWsDir, bitmap, title).getOrThrow()
            return@runCatching "工作区/$rel"
        }
        val suffix = "${System.currentTimeMillis() % 100_000L}_card"
        val fileName = sanitizeExportFileName(rawTitle = title, ext = "png", suffix = suffix)
        val resolver = context.contentResolver
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MaLing")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("无法创建相册条目")
            var committed = false
            try {
                val outStream = resolver.openOutputStream(uri)
                    ?: throw IOException("无法打开相册写入流")
                outStream.use { os ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, os)) {
                        throw IOException("PNG 压缩失败")
                    }
                    os.flush()
                }
                val doneValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                committed = true
                "相册/Pictures/MaLing/$fileName"
            } finally {
                if (!committed) {
                    runCatching { resolver.delete(uri, null, null) }
                }
            }
        }.recoverCatching {
            val rel = saveShareCardToWorkspace(fallbackWsDir, bitmap, title).getOrThrow()
            "工作区/$rel"
        }
    }

    private fun drawClaudeStarburst(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        outerRadius: Float,
        color: Int,
    ) {
        val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = (outerRadius * 0.17f).coerceAtLeast(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        val innerStart = outerRadius * 0.28f
        for (i in 0 until 12) {
            val angle = i * (2.0 * PI / 12.0) - PI / 2.0
            val rayLen = if (i % 2 == 0) outerRadius else outerRadius * 0.78f
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            canvas.drawLine(
                cx + cosA * innerStart,
                cy + sinA * innerStart,
                cx + cosA * rayLen,
                cy + sinA * rayLen,
                rayPaint,
            )
        }
        val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, outerRadius * 0.25f, corePaint)
    }

    // ============ Internal HTML Helpers ============

    private fun renderMessageCardHtml(
        msg: Message,
        options: ChatExportOptions,
        toolResultsByCallId: Map<String, Message>,
        pairedToolIds: MutableSet<String>,
    ): String {
        val isUser = msg.role == "user"
        val roleClass = if (isUser) "msg-user" else "msg-assistant"
        val speaker = if (isUser) {
            "我"
        } else {
            msg.model?.takeIf { it.isNotBlank() } ?: options.appName
        }

        val sb = StringBuilder()
        sb.append("<article class=\"msg-card ").append(roleClass).append("\">\n")
        sb.append("<header class=\"msg-head\"><span class=\"msg-role\">")
            .append(escapeHtml(speaker))
            .append("</span>")
        val stats = buildList {
            if (msg.timestamp > 0L) add(formatExportTimestamp(msg.timestamp))
            if (!isUser && msg.outputTokens > 0L) add("${msg.outputTokens} tok")
            if (!isUser && msg.totalMs > 0L) add(String.format(Locale.US, "%.1fs", msg.totalMs / 1000.0))
        }
        if (stats.isNotEmpty()) {
            sb.append("<span class=\"msg-meta\">").append(escapeHtml(stats.joinToString(" · "))).append("</span>")
        }
        sb.append("</header>\n")

        if (msg.imagePaths.isNotEmpty()) {
            sb.append("<div class=\"attach-row\">")
            msg.imagePaths.forEach { path ->
                sb.append("<span class=\"attach-chip\">🖼 ").append(escapeHtml(path)).append("</span>")
            }
            sb.append("</div>\n")
        }

        if (!isUser && options.includeThinking && !msg.thinking.isNullOrBlank()) {
            val thinkSec = if (msg.thinkingMs > 0L) {
                String.format(Locale.US, " (%.1fs)", msg.thinkingMs / 1000.0)
            } else ""
            sb.append("<details class=\"thinking-box\" open><summary>思考过程")
                .append(escapeHtml(thinkSec))
                .append("</summary><div class=\"thinking-body\">")
                .append(markdownToSafeHtml(msg.thinking))
                .append("</div></details>\n")
        }

        if (!isUser && options.includeToolSummary && msg.toolCalls.isNotEmpty()) {
            sb.append("<div class=\"tool-summary\"><div class=\"tool-summary-title\">工具调用摘要 (")
                .append(msg.toolCalls.size)
                .append(")</div><ul class=\"tool-list\">")
            msg.toolCalls.forEach { call ->
                val resultMsg = toolResultsByCallId[call.id]
                if (resultMsg != null) pairedToolIds.add(call.id)
                val statusLabel = resultMsg?.let { formatToolStatus(it.toolStatus) } ?: "已调用"
                val msLabel = resultMsg?.takeIf { it.toolMs > 0L }?.let { " · ${it.toolMs}ms" }.orEmpty()
                val snippet = resultMsg?.let { (it.toolResult ?: it.content).trim().replace("\n", " ").take(120) }.orEmpty()
                sb.append("<li><code>").append(escapeHtml(call.name)).append("</code>")
                    .append(" <span class=\"tool-status\">").append(escapeHtml(statusLabel + msLabel)).append("</span>")
                if (snippet.isNotEmpty()) {
                    sb.append("<div class=\"tool-snippet\">").append(escapeHtml(snippet)).append("</div>")
                }
                sb.append("</li>")
            }
            sb.append("</ul></div>\n")
        }

        if (msg.content.isNotBlank()) {
            sb.append("<div class=\"md-body\">")
                .append(markdownToSafeHtml(msg.content))
                .append("</div>\n")
        }

        sb.append("</article>\n")
        return sb.toString()
    }

    private fun renderStandaloneToolHtml(msg: Message): String {
        val name = msg.toolName.orEmpty().ifBlank { "tool" }
        val status = formatToolStatus(msg.toolStatus)
        val snippet = (msg.toolResult ?: msg.content).trim().take(200)
        return buildString {
            append("<div class=\"tool-standalone\"><code>").append(escapeHtml(name)).append("</code>")
            append(" <span class=\"tool-status\">").append(escapeHtml(status)).append("</span>")
            if (snippet.isNotEmpty()) {
                append("<div class=\"tool-snippet\">").append(escapeHtml(snippet)).append("</div>")
            }
            append("</div>\n")
        }
    }

    private fun wrapHtmlDocument(
        title: String,
        subtitle: String,
        bodyHtml: String,
        options: ChatExportOptions,
    ): String {
        val css = buildOfflineCss(options.theme)
        return buildString(bodyHtml.length + css.length + 512) {
            append("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n")
            append("<meta charset=\"utf-8\" />\n")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\" />\n")
            append("<title>").append(escapeHtml(title)).append("</title>\n")
            append("<style>\n").append(css).append("\n</style>\n")
            append("</head>\n<body>\n<main class=\"page\">\n")
            append("<header class=\"doc-header\">\n")
            append("<div class=\"brand-tag\">").append(escapeHtml(options.appName)).append("</div>\n")
            append("<h1 class=\"doc-title\">").append(escapeHtml(title)).append("</h1>\n")
            append("<div class=\"doc-subtitle\">").append(escapeHtml(subtitle)).append("</div>\n")
            append("</header>\n")
            append(bodyHtml)
            append("<footer class=\"doc-footer\">由 ").append(escapeHtml(options.appName))
                .append(" 离线导出 · 零外部依赖</footer>\n")
            append("</main>\n</body>\n</html>\n")
        }
    }

    private fun buildOfflineCss(theme: ExportHtmlTheme): String {
        val (bg, card, userCard, text, muted, border, accent, codeBg, quoteBg) = when (theme) {
            ExportHtmlTheme.LIGHT -> ThemeVars(
                bg = "#F8FAFC", card = "#FFFFFF", userCard = "#EFF6FF", text = "#0F172A",
                muted = "#64748B", border = "#E2E8F0", accent = "#2563EB", codeBg = "#F1F5F9", quoteBg = "#F8FAFC",
            )
            ExportHtmlTheme.DARK -> ThemeVars(
                bg = "#1F1E1D", card = "#262624", userCard = "#2F2E2B", text = "#ECEBE6",
                muted = "#9E9C96", border = "#3E3D3A", accent = "#D97757", codeBg = "#181716", quoteBg = "#2B2A27",
            )
            ExportHtmlTheme.PAPER -> ThemeVars(
                bg = "#FAF9F5", card = "#FFFFFF", userCard = "#F3F1E8", text = "#141413",
                muted = "#6E6A63", border = "#E5E1D6", accent = "#B85635", codeBg = "#F2EFE7", quoteBg = "#F7F5EE",
            )
        }
        return """
            :root {
              --bg: $bg; --card: $card; --user-card: $userCard; --text: $text;
              --muted: $muted; --border: $border; --accent: $accent;
              --code-bg: $codeBg; --quote-bg: $quoteBg;
            }
            @page { size: A4; margin: 14mm; }
            * { box-sizing: border-box; }
            body {
              margin: 0; padding: 20px 14px; background: var(--bg); color: var(--text);
              font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "HarmonyOS Sans SC", "Noto Sans CJK SC", "Segoe UI", sans-serif;
              font-size: 15px; line-height: 1.68; -webkit-font-smoothing: antialiased;
            }
            .page { max-width: 820px; margin: 0 auto; }
            .doc-header {
              background: var(--card); border: 1px solid var(--border); border-top: 4px solid var(--accent);
              border-radius: 14px; padding: 20px 22px; margin-bottom: 18px;
            }
            .brand-tag { font-size: 12px; font-weight: 700; color: var(--accent); letter-spacing: 0.04em; margin-bottom: 6px; }
            .doc-title { margin: 0 0 8px 0; font-size: 22px; line-height: 1.35; word-break: break-word; }
            .doc-subtitle { font-size: 12.5px; color: var(--muted); }
            .summary-banner {
              background: var(--quote-bg); border: 1px solid var(--border); border-radius: 12px;
              padding: 14px 16px; margin-bottom: 16px;
            }
            .banner-label { font-size: 12px; font-weight: 700; color: var(--accent); margin-bottom: 6px; }
            .msg-card {
              background: var(--card); border: 1px solid var(--border); border-radius: 14px;
              padding: 16px 18px; margin-bottom: 14px;
            }
            .msg-user { background: var(--user-card); }
            .msg-head {
              display: flex; justify-content: space-between; align-items: baseline; gap: 10px;
              border-bottom: 1px solid var(--border); padding-bottom: 8px; margin-bottom: 10px;
              break-after: avoid;
            }
            .msg-role { font-weight: 700; font-size: 13.5px; color: var(--accent); }
            .msg-meta { font-size: 11.5px; color: var(--muted); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
            .attach-row { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 10px; }
            .attach-chip {
              font-size: 12px; padding: 2px 8px; border-radius: 999px;
              background: var(--code-bg); border: 1px solid var(--border); color: var(--muted);
            }
            .thinking-box {
              background: var(--quote-bg); border: 1px dashed var(--border); border-radius: 10px;
              padding: 10px 12px; margin-bottom: 12px; font-size: 13.5px; color: var(--muted);
            }
            .thinking-box summary { cursor: pointer; font-weight: 600; color: var(--muted); }
            .thinking-body { margin-top: 8px; }
            .tool-summary, .tool-standalone {
              background: var(--code-bg); border: 1px solid var(--border); border-radius: 10px;
              padding: 10px 12px; margin-bottom: 12px; font-size: 13px;
            }
            .tool-summary-title { font-weight: 600; font-size: 12px; color: var(--muted); margin-bottom: 6px; }
            .tool-list { margin: 0; padding-left: 18px; }
            .tool-list li { margin-bottom: 4px; }
            .tool-status { font-size: 11.5px; color: var(--muted); }
            .tool-snippet { font-size: 12px; color: var(--muted); margin-top: 2px; word-break: break-word; }
            .system-pill {
              text-align: center; font-size: 12px; color: var(--muted);
              margin: 10px auto; padding: 4px 12px; border-radius: 999px; border: 1px solid var(--border);
            }
            .md-body > :first-child { margin-top: 0; }
            .md-body > :last-child { margin-bottom: 0; }
            .md-body h1, .md-body h2, .md-body h3, .md-body h4 { margin: 14px 0 8px; line-height: 1.35; }
            .md-body p { margin: 0 0 10px; word-break: break-word; }
            .md-body ul, .md-body ol { margin: 6px 0 10px; padding-left: 22px; }
            .md-body li { margin-bottom: 4px; }
            .md-body li.task-item { list-style: none; margin-left: -18px; }
            .md-body blockquote {
              margin: 8px 0 10px; padding: 8px 14px; border-left: 3px solid var(--accent);
              background: var(--quote-bg); border-radius: 0 8px 8px 0; color: var(--muted);
            }
            .md-body hr { border: none; border-top: 1px solid var(--border); margin: 14px 0; }
            .md-body a { color: var(--accent); text-decoration: underline; word-break: break-all; }
            .inline-code {
              font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
              font-size: 0.9em; padding: 1px 5px; border-radius: 5px;
              background: var(--code-bg); border: 1px solid var(--border);
            }
            .code-wrap {
              margin: 10px 0; border-radius: 10px; overflow: hidden;
              border: 1px solid var(--border); background: var(--code-bg); break-inside: avoid;
            }
            .code-lang {
              font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
              font-size: 11px; color: var(--muted); padding: 4px 12px; border-bottom: 1px solid var(--border);
            }
            .code-wrap pre {
              margin: 0; padding: 12px; overflow-x: auto; font-size: 13px; line-height: 1.55;
              font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; white-space: pre-wrap; word-break: break-word;
            }
            .table-wrap { overflow-x: auto; margin: 10px 0; break-inside: avoid; }
            table { width: 100%; border-collapse: collapse; font-size: 13.5px; }
            th, td { border: 1px solid var(--border); padding: 7px 10px; text-align: left; vertical-align: top; }
            th { background: var(--code-bg); font-weight: 600; }
            .empty-state { text-align: center; padding: 36px 12px; color: var(--muted); }
            .doc-footer { text-align: center; font-size: 12px; color: var(--muted); margin-top: 22px; }
            @media print {
              :root {
                --bg: #FFFFFF;
                --card: #FFFFFF;
                --user-card: #EEF2FF;
                --text: #111827;
                --muted: #4B5563;
                --border: #E5E7EB;
                --accent: #1D4ED8;
                --code-bg: #F8FAFC;
                --quote-bg: #F9FAFB;
              }
              body { background: #FFFFFF; color: #111827; padding: 0; font-size: 11pt; }
              .doc-header, .summary-banner { box-shadow: none; break-inside: avoid; }
              .msg-card { box-shadow: none; }
              .msg-head { break-after: avoid; }
              .page { max-width: none; }
            }
        """.trimIndent()
    }

    private data class ThemeVars(
        val bg: String,
        val card: String,
        val userCard: String,
        val text: String,
        val muted: String,
        val border: String,
        val accent: String,
        val codeBg: String,
        val quoteBg: String,
    )

    private fun renderInlineSafeHtml(rawLine: String): String {
        if (rawLine.isEmpty()) return ""
        val sb = StringBuilder(rawLine.length + 16)
        var pos = 0
        while (pos < rawLine.length) {
            val tick = rawLine.indexOf('`', pos)
            if (tick == -1) {
                sb.append(formatPlainInlineSegment(rawLine.substring(pos)))
                break
            }
            val endTick = rawLine.indexOf('`', tick + 1)
            if (endTick == -1) {
                sb.append(formatPlainInlineSegment(rawLine.substring(pos)))
                break
            }
            if (tick > pos) {
                sb.append(formatPlainInlineSegment(rawLine.substring(pos, tick)))
            }
            val codeText = rawLine.substring(tick + 1, endTick)
            sb.append("<code class=\"inline-code\">").append(escapeHtml(codeText)).append("</code>")
            pos = endTick + 1
        }
        return sb.toString()
    }

    private fun formatPlainInlineSegment(rawText: String): String {
        val sb = StringBuilder(rawText.length + 16)
        var lastEnd = 0
        for (match in INLINE_LINK_REGEX.findAll(rawText)) {
            if (match.range.first > lastEnd) {
                sb.append(applyBasicInlineStyles(escapeHtml(rawText.substring(lastEnd, match.range.first))))
            }
            val label = escapeHtml(match.groupValues[1])
            val url = match.groupValues[2].trim()
            if (isSafeHrefScheme(url)) {
                sb.append("<a href=\"").append(escapeHtml(url)).append("\" rel=\"noopener noreferrer\">")
                    .append(label).append("</a>")
            } else {
                sb.append("<span class=\"unsafe-link\">").append(label).append("</span>")
            }
            lastEnd = match.range.last + 1
        }
        if (lastEnd < rawText.length) {
            sb.append(applyBasicInlineStyles(escapeHtml(rawText.substring(lastEnd))))
        }
        return sb.toString()
    }

    private fun applyBasicInlineStyles(escaped: String): String {
        var s = INLINE_BOLD_REGEX.replace(escaped) { "<strong>${it.groupValues[1]}</strong>" }
        s = INLINE_STRIKE_REGEX.replace(s) { "<del>${it.groupValues[1]}</del>" }
        s = INLINE_ITALIC_REGEX.replace(s) { "<em>${it.groupValues[1]}</em>" }
        return s
    }

    private fun isSafeHrefScheme(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        if (lower.any { it.isISOControl() || it.isWhitespace() }) return false
        return lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("mailto:")
    }

    private fun isBlockStart(lines: List<String>, index: Int): Boolean {
        val line = lines[index]
        val trimmed = line.trim()
        return FENCE_START_REGEX.matches(line) ||
            HR_REGEX.matches(line) ||
            HEADING_REGEX.matches(trimmed) ||
            trimmed.startsWith(">") ||
            UL_ITEM_REGEX.matches(line) ||
            OL_ITEM_REGEX.matches(line) ||
            (index + 1 < lines.size && isTableHeaderAndSeparator(lines[index], lines[index + 1]))
    }

    private fun isTableHeaderAndSeparator(headerLine: String, sepLine: String): Boolean {
        if (!headerLine.contains('|') || !sepLine.contains('|')) return false
        val headers = splitTableCells(headerLine)
        val seps = splitTableCells(sepLine)
        if (headers.isEmpty() || seps.size < headers.size) return false
        return seps.all { TABLE_SEP_CELL_REGEX.matches(it) }
    }

    private fun splitTableCells(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    private fun parseTableAlignments(sepLine: String, columnCount: Int): List<String?> {
        val cells = splitTableCells(sepLine)
        return List(columnCount) { idx ->
            val cell = cells.getOrNull(idx).orEmpty()
            when {
                cell.startsWith(":") && cell.endsWith(":") -> "center"
                cell.endsWith(":") -> "right"
                cell.startsWith(":") -> "left"
                else -> null
            }
        }
    }

    private fun formatToolStatus(status: ToolStatus): String = when (status) {
        ToolStatus.DONE -> "完成"
        ToolStatus.ERROR -> "失败"
        ToolStatus.DENIED -> "已拒绝"
        ToolStatus.RUNNING -> "运行中"
        ToolStatus.AWAITING_APPROVAL -> "待审批"
        ToolStatus.PENDING -> "等待中"
    }

    private fun formatExportTimestamp(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ts))

    private fun Float.roundToIntCompat(): Int = ceil(this.toDouble()).toInt()
}
