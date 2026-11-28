package cn.adgry.maling.preview

import cn.adgry.maling.data.Message
import java.security.SecureRandom
import java.util.Locale

enum class ArtifactKind(val displayLabel: String, val defaultExt: String) {
    HTML("HTML", "html"),
    SVG("SVG", "svg"),
    MERMAID("Mermaid", "mmd"),
    MARKDOWN("Markdown", "md"),
    CODE("代码", "txt"),
}

data class ChatArtifact(
    val id: String,
    val groupKey: String,
    val title: String,
    val kind: ArtifactKind,
    val language: String,
    val content: String,
    val messageId: String,
    val versionNumber: Int,
    val totalVersions: Int,
    val timestamp: Long,
)

/**
 * Wave 10 统一 Artifact 提取与严格离线沙箱 HTML 预览构造器（纯 JVM，零外部依赖）。
 *
 * - 从助手消息中提取 `html`、`svg`、`mermaid`、长篇 `markdown` 与多行 `code`（支持列表/引用前缀围栏与 `~~~` 围栏）；
 * - 自动推导高辨识度标题并按 `groupKey` 生成 `v1 -> v2 -> v3` 版本链；
 * - 所有预览 HTML 100% 离线零 CDN，每次渲染注入独立 128-bit `SecureRandom` CSP `'nonce-...'` 且严禁内联放行。
 */
object ArtifactExtractor {

    const val MIN_MARKDOWN_CHARS = 200
    const val MIN_CODE_LINES = 8

    private val SECURE_RANDOM = SecureRandom()
    private val HEX_CHARS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    private val OPEN_FENCE_REGEX = Regex("^([ \\t]*(?:(?:[-*+]|\\d+[.)])[ \\t]+|>[ \\t]*)*)(`{3,}|~{3,})([^`\\r\\n]*)$")
    private val MD_HEADING_REGEX = Regex("(?m)^#{1,6}[ \\t]+(.+?)\\s*$")
    private val HTML_TITLE_REGEX = Regex("(?is)<title\\b[^>]*>(.*?)</title\\s*>")
    private val HTML_H1_REGEX = Regex("(?is)<h[12]\\b[^>]*>(.*?)</h[12]\\s*>")
    private val HTML_TAG_STRIP_REGEX = Regex("(?s)<[^>]+>")
    private val INFO_TITLE_ATTR_REGEX = Regex("(?i)(?:title|name|file)\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)'|([^\\s]+))")
    private val VERSION_SUFFIX_REGEX = Regex("(?i)(?:\\s*[-_]?\\s*[\\[(]?v\\d+[\\])]?)+$")
    private val CODE_SYMBOL_REGEX = Regex("(?m)^(?:export\\s+)?(?:public\\s+|private\\s+|internal\\s+|async\\s+)?(?:class|interface|object|struct|enum|fun|def|function|fn)\\s+([A-Za-z_][A-Za-z0-9_]*)")
    private val UNSAFE_FILENAME_REGEX = Regex("[^\\p{L}\\p{N}_-]+")

    // HTML 离线净化与 Nonce 注入正则
    private val EXISTING_CSP_META_REGEX = Regex("(?is)<meta\\b[^>]*http-equiv\\s*=\\s*['\"]?content-security-policy['\"]?[^>]*>")
    private val EXTERNAL_SCRIPT_TAG_REGEX = Regex("(?is)<script\\b[^>]*\\bsrc\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+)[^>]*>.*?</script\\s*>|<script\\b[^>]*\\bsrc\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+)[^>]*/?>")
    private val EXTERNAL_LINK_TAG_REGEX = Regex("(?is)<link\\b[^>]*\\bhref\\s*=\\s*['\"]?\\s*(?:https?:|//)[^>]*>")
    private val EXTERNAL_MEDIA_ATTR_REGEX = Regex("(?is)\\b(src|poster|srcset|action|formaction)\\s*=\\s*(?:\"([^\"]*(?:https?:|//)[^\"]*)\"|'([^']*(?:https?:|//)[^']*)')")
    private val DANGEROUS_EMBED_BLOCK_REGEX = Regex("(?is)<(iframe|object|embed|applet|base)\\b[^>]*>.*?</\\1\\s*>")
    private val DANGEROUS_EMBED_SINGLE_REGEX = Regex("(?is)</?(iframe|object|embed|applet|base)\\b[^>]*>")
    private val CSS_EXTERNAL_URL_REGEX = Regex("(?is)@import\\b[^;]*;?|expression\\s*\\([^)]*\\)|url\\s*\\(\\s*['\"]?\\s*(?:https?:|//|javascript:|vbscript:|file:)[^)]*\\)")
    private val INLINE_SCRIPT_OPEN_REGEX = Regex("(?is)<script\\b([^>]*)>")
    private val INLINE_STYLE_OPEN_REGEX = Regex("(?is)<style\\b([^>]*)>")
    private val INLINE_STYLE_BLOCK_REGEX = Regex("(?is)(<style\\b[^>]*>)(.*?)(</style\\s*>)")
    private val INLINE_STYLE_ATTR_TAG_REGEX = Regex("(?is)<([a-zA-Z][a-zA-Z0-9:-]*)\\b([^>]*?)\\sstyle\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')([^>]*)>")
    private val CLASS_ATTR_REGEX = Regex("(?is)\\bclass\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    private val NONCE_ATTR_REGEX = Regex("(?is)\\bnonce\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+)")
    private val HEAD_OPEN_REGEX = Regex("(?is)<head\\b[^>]*>")
    private val HTML_OPEN_REGEX = Regex("(?is)<html\\b[^>]*>")

    private val CODE_EXT_MAP = mapOf(
        "kt" to "kt", "kotlin" to "kt",
        "java" to "java",
        "py" to "py", "python" to "py", "python3" to "py",
        "js" to "js", "javascript" to "js", "mjs" to "js", "cjs" to "js",
        "ts" to "ts", "typescript" to "ts",
        "tsx" to "tsx", "jsx" to "jsx",
        "go" to "go", "golang" to "go",
        "rs" to "rs", "rust" to "rs",
        "c" to "c", "h" to "h",
        "cpp" to "cpp", "cc" to "cpp", "cxx" to "cpp", "hpp" to "hpp",
        "cs" to "cs", "csharp" to "cs",
        "sh" to "sh", "bash" to "sh", "zsh" to "sh", "shell" to "sh",
        "sql" to "sql",
        "json" to "json",
        "yaml" to "yaml", "yml" to "yaml",
        "toml" to "toml",
        "xml" to "xml",
        "css" to "css", "scss" to "scss",
        "csv" to "csv",
        "swift" to "swift",
        "dart" to "dart",
        "rb" to "rb", "ruby" to "rb",
        "php" to "php",
        "dockerfile" to "dockerfile",
    )

    private data class RawArtifact(
        val id: String,
        val groupKey: String,
        val title: String,
        val kind: ArtifactKind,
        val language: String,
        val content: String,
        val messageId: String,
        val timestamp: Long,
    )

    private data class FencedBlock(
        val infoString: String,
        val content: String,
    )

    /**
     * 扫描会话中的助手消息，提取所有有效 Artifact 并按 `groupKey` 自动编排 `v1 -> v2 -> v3` 版本号。
     */
    fun extractFromMessages(messages: List<Message>): List<ChatArtifact> {
        val rawList = ArrayList<RawArtifact>()
        for (msg in messages) {
            if (!msg.role.equals("assistant", ignoreCase = true)) continue
            if (msg.content.isBlank()) continue
            val blocks = parseFencedBlocks(msg.content)
            blocks.forEachIndexed { blockIdx, block ->
                val trimmed = block.content.trim()
                if (trimmed.isEmpty()) return@forEachIndexed
                val (langToken, explicitTitle) = parseInfoString(block.infoString)
                val kind = classifyBlock(langToken, trimmed) ?: return@forEachIndexed
                val title = deriveTitle(kind, langToken, explicitTitle, trimmed)
                val groupKey = buildGroupKey(kind, langToken, title)
                val effectiveLang = when {
                    langToken.isNotEmpty() -> langToken
                    kind == ArtifactKind.SVG -> "svg"
                    kind == ArtifactKind.HTML -> "html"
                    kind == ArtifactKind.MERMAID -> "mermaid"
                    kind == ArtifactKind.MARKDOWN -> "markdown"
                    else -> "text"
                }
                rawList.add(
                    RawArtifact(
                        id = "${msg.id}_art_$blockIdx",
                        groupKey = groupKey,
                        title = title,
                        kind = kind,
                        language = effectiveLang,
                        content = block.content.trimEnd(),
                        messageId = msg.id,
                        timestamp = msg.timestamp,
                    ),
                )
            }
        }
        if (rawList.isEmpty()) return emptyList()

        val totals = HashMap<String, Int>()
        for (item in rawList) {
            totals[item.groupKey] = (totals[item.groupKey] ?: 0) + 1
        }
        val seen = HashMap<String, Int>()
        return rawList.map { item ->
            val v = (seen[item.groupKey] ?: 0) + 1
            seen[item.groupKey] = v
            ChatArtifact(
                id = item.id,
                groupKey = item.groupKey,
                title = item.title,
                kind = item.kind,
                language = item.language,
                content = item.content,
                messageId = item.messageId,
                versionNumber = v,
                totalVersions = totals[item.groupKey] ?: 1,
                timestamp = item.timestamp,
            )
        }
    }

    /**
     * 为任意 [ChatArtifact] 构建 100% 离线自包含、每次渲染独立 128-bit `'nonce-...'` CSP（严格无内联放行、零外链 CDN）的 HTML 文档。
     */
    fun buildPreviewHtml(artifact: ChatArtifact, isDark: Boolean): String = when (artifact.kind) {
        ArtifactKind.SVG -> DiagramPreviewRenderer.renderSvgHtml(
            rawSvg = artifact.content,
            darkTheme = isDark,
            title = artifact.title,
        )
        ArtifactKind.MERMAID -> DiagramPreviewRenderer.renderMermaidHtml(
            mermaidSource = artifact.content,
            darkTheme = isDark,
            title = artifact.title,
        )
        ArtifactKind.HTML -> buildOfflineHtmlArtifact(artifact.content, artifact.title, isDark)
        ArtifactKind.MARKDOWN -> buildOfflineMarkdownHtml(artifact.content, artifact.title, isDark)
        ArtifactKind.CODE -> buildOfflineCodeHtml(artifact.content, artifact.title, artifact.language, isDark)
    }

    /**
     * 生成安全、可写入工作区的建议文件名（`versionNumber > 1` 时自动追加 `_vN` 后缀）。
     */
    fun suggestedFileName(artifact: ChatArtifact): String {
        val ext = when (artifact.kind) {
            ArtifactKind.HTML -> "html"
            ArtifactKind.SVG -> "svg"
            ArtifactKind.MERMAID -> "mmd"
            ArtifactKind.MARKDOWN -> "md"
            ArtifactKind.CODE -> CODE_EXT_MAP[artifact.language.lowercase(Locale.ROOT)] ?: "txt"
        }
        val rawLeaf = artifact.title
            .replace('\\', '/')
            .substringAfterLast('/')
        val withoutExt = rawLeaf.substringBeforeLast(".$ext", rawLeaf)
        val withoutVersion = VERSION_SUFFIX_REGEX.replace(withoutExt.trim(), "").trim()
        val cleanStem = UNSAFE_FILENAME_REGEX.replace(withoutVersion, "_")
            .replace(Regex("_+"), "_")
            .trim('_', '-', '.')
            .take(40)
            .ifBlank { artifact.kind.name.lowercase(Locale.ROOT) }
        val versionSuffix = if (artifact.versionNumber > 1) "_v${artifact.versionNumber}" else ""
        return "${cleanStem}${versionSuffix}.$ext"
    }

    // ============ Fenced Block Scanner ============

    private fun parseFencedBlocks(markdown: String): List<FencedBlock> {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<FencedBlock>()
        var inFence = false
        var fenceChar = '`'
        var fenceLen = 0
        var infoStr = ""
        var quoteDepth = 0
        var baseIndent = 0
        val bodyLines = ArrayList<String>()

        for (line in lines) {
            if (!inFence) {
                val m = OPEN_FENCE_REGEX.matchEntire(line)
                if (m != null) {
                    val prefix = m.groupValues[1]
                    val fence = m.groupValues[2]
                    val info = m.groupValues[3].trim()
                    if (fence[0] == '`' && info.contains('`')) continue
                    inFence = true
                    fenceChar = fence[0]
                    fenceLen = fence.length
                    infoStr = info
                    quoteDepth = prefix.count { it == '>' }
                    baseIndent = if (quoteDepth == 0) countListBodyIndent(prefix) else 0
                    bodyLines.clear()
                }
            } else {
                val stripped = stripPrefixFromBodyLine(line, quoteDepth, baseIndent)
                if (isClosingFenceLine(stripped, fenceChar, fenceLen)) {
                    out.add(FencedBlock(infoString = infoStr, content = bodyLines.joinToString("\n")))
                    inFence = false
                    bodyLines.clear()
                } else {
                    bodyLines.add(stripped)
                }
            }
        }
        if (inFence && bodyLines.isNotEmpty()) {
            out.add(FencedBlock(infoString = infoStr, content = bodyLines.joinToString("\n")))
        }
        return out
    }

    private fun countListBodyIndent(prefix: String): Int {
        if (prefix.isEmpty()) return 0
        var len = 0
        for (ch in prefix) {
            len += if (ch == '\t') 4 else 1
        }
        return len
    }

    private fun stripPrefixFromBodyLine(line: String, quoteDepth: Int, baseIndent: Int): String {
        var cur = line
        if (quoteDepth > 0) {
            var remaining = quoteDepth
            var idx = 0
            while (remaining > 0 && idx < cur.length) {
                while (idx < cur.length && (cur[idx] == ' ' || cur[idx] == '\t')) idx++
                if (idx < cur.length && cur[idx] == '>') {
                    idx++
                    if (idx < cur.length && cur[idx] == ' ') idx++
                    remaining--
                } else {
                    break
                }
            }
            cur = cur.substring(idx)
        } else if (baseIndent > 0 && cur.isNotEmpty()) {
            var cols = 0
            var idx = 0
            while (idx < cur.length && cols < baseIndent) {
                when (cur[idx]) {
                    ' ' -> { cols++; idx++ }
                    '\t' -> { cols += 4; idx++ }
                    else -> break
                }
            }
            cur = cur.substring(idx)
        }
        return cur
    }

    private fun isClosingFenceLine(line: String, fenceChar: Char, minLen: Int): Boolean {
        val trimmed = line.trim()
        if (trimmed.length < minLen) return false
        return trimmed.all { it == fenceChar }
    }

    private fun parseInfoString(info: String): Pair<String, String?> {
        val trimmed = info.trim()
        if (trimmed.isEmpty()) return "" to null
        val firstToken = trimmed.substringBefore(' ').substringBefore('\t')
        val rest = trimmed.substringAfter(firstToken, "").trim()

        var lang = firstToken
        var explicitTitle: String? = null
        if (':' in firstToken) {
            val parts = firstToken.split(':', limit = 2)
            lang = parts[0]
            explicitTitle = parts[1].trim().takeIf { it.isNotEmpty() }
        }
        if (explicitTitle == null && rest.isNotEmpty()) {
            val attrMatch = INFO_TITLE_ATTR_REGEX.find(rest)
            if (attrMatch != null) {
                explicitTitle = attrMatch.groupValues[1]
                    .ifEmpty { attrMatch.groupValues[2] }
                    .ifEmpty { attrMatch.groupValues[3] }
                    .trim()
                    .takeIf { it.isNotEmpty() }
            } else if (!rest.contains('=') && rest.length <= 60) {
                explicitTitle = rest.trim('"', '\'', ' ')
            }
        }
        return lang.lowercase(Locale.ROOT) to explicitTitle
    }

    private fun classifyBlock(langToken: String, trimmedContent: String): ArtifactKind? {
        if (langToken == "svg") return ArtifactKind.SVG
        if (langToken in setOf("", "xml", "html") && looksLikeRawSvg(trimmedContent)) return ArtifactKind.SVG
        if (langToken == "mermaid" || langToken == "mmd") return ArtifactKind.MERMAID
        if (langToken in setOf("html", "htm", "xhtml")) return ArtifactKind.HTML
        if (langToken.isEmpty() && looksLikeHtmlDocument(trimmedContent)) return ArtifactKind.HTML
        if (langToken in setOf("md", "markdown", "gfm")) {
            val hasHeading = MD_HEADING_REGEX.containsMatchIn(trimmedContent)
            return if (trimmedContent.length >= MIN_MARKDOWN_CHARS || hasHeading) ArtifactKind.MARKDOWN else null
        }
        val lineCount = trimmedContent.lines().size
        return if (lineCount >= MIN_CODE_LINES) ArtifactKind.CODE else null
    }

    private fun looksLikeRawSvg(s: String): Boolean {
        val head = s.trimStart()
        return head.startsWith("<svg", ignoreCase = true) ||
            (head.startsWith("<?xml", ignoreCase = true) && head.contains("<svg", ignoreCase = true))
    }

    private fun looksLikeHtmlDocument(s: String): Boolean {
        val head = s.trimStart()
        return head.startsWith("<!doctype html", ignoreCase = true) ||
            head.startsWith("<html", ignoreCase = true)
    }

    private fun deriveTitle(
        kind: ArtifactKind,
        langToken: String,
        explicitTitle: String?,
        content: String,
    ): String {
        if (!explicitTitle.isNullOrBlank()) {
            return cleanDisplayTitle(explicitTitle)
        }
        val extracted = when (kind) {
            ArtifactKind.HTML -> {
                HTML_TITLE_REGEX.find(content)?.groupValues?.getOrNull(1)
                    ?: HTML_H1_REGEX.find(content)?.groupValues?.getOrNull(1)
                        ?.let { HTML_TAG_STRIP_REGEX.replace(it, "") }
                    ?: "HTML 交互页面"
            }
            ArtifactKind.SVG -> {
                HTML_TITLE_REGEX.find(content)?.groupValues?.getOrNull(1) ?: "SVG 矢量图形"
            }
            ArtifactKind.MERMAID -> deriveMermaidTitle(content)
            ArtifactKind.MARKDOWN -> {
                MD_HEADING_REGEX.find(content)?.groupValues?.getOrNull(1)
                    ?.replace(Regex("[*_`~]"), "")
                    ?: "Markdown 文档"
            }
            ArtifactKind.CODE -> {
                val sym = CODE_SYMBOL_REGEX.find(content)?.groupValues?.getOrNull(1)
                val langLabel = langToken.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT) ?: "CODE"
                if (!sym.isNullOrBlank()) "$sym ($langLabel)" else "$langLabel 代码片段"
            }
        }
        return cleanDisplayTitle(extracted).ifBlank { kind.displayLabel }
    }

    private fun deriveMermaidTitle(source: String): String {
        val lines = source.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val first = lines.firstOrNull()?.lowercase(Locale.ROOT).orEmpty()
        val pieTitle = lines.firstOrNull { it.startsWith("title ", ignoreCase = true) }
            ?.substringAfter("title ", "")?.trim()
        if (!pieTitle.isNullOrBlank()) return pieTitle
        return when {
            first.startsWith("flowchart") || first.startsWith("graph") -> "Mermaid 流程图"
            first.startsWith("sequencediagram") -> "Mermaid 时序图"
            first.startsWith("pie") -> "Mermaid 饼图"
            first.startsWith("classdiagram") -> "Mermaid 类图"
            first.startsWith("statediagram") -> "Mermaid 状态图"
            first.startsWith("erdiagram") -> "Mermaid ER 图"
            else -> "Mermaid 图表"
        }
    }

    private fun cleanDisplayTitle(raw: String): String = raw
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(48)

    private fun buildGroupKey(kind: ArtifactKind, langToken: String, title: String): String {
        val normalized = VERSION_SUFFIX_REGEX.replace(title.trim(), "")
            .trim()
            .lowercase(Locale.ROOT)
            .ifBlank { kind.name.lowercase(Locale.ROOT) }
        return if (kind == ArtifactKind.CODE) {
            "${kind.name}:${langToken.ifBlank { "text" }}:$normalized"
        } else {
            "${kind.name}:$normalized"
        }
    }

    // ============ Offline Strict Nonce-CSP HTML Builders ============

    private fun generateCspNonce(): String {
        val bytes = ByteArray(16)
        SECURE_RANDOM.nextBytes(bytes)
        val sb = StringBuilder(32)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun buildOfflineHtmlArtifact(rawHtml: String, title: String, isDark: Boolean): String {
        val nonce = generateCspNonce()
        var doc = rawHtml.replace('\u0000', ' ')

        // 1. 清除原有 CSP、外部脚本/样式链接、外部媒体 URL 与危险嵌套标签
        doc = EXISTING_CSP_META_REGEX.replace(doc, "")
        doc = EXTERNAL_SCRIPT_TAG_REGEX.replace(doc, "")
        doc = EXTERNAL_LINK_TAG_REGEX.replace(doc, "")
        doc = DANGEROUS_EMBED_BLOCK_REGEX.replace(doc, "")
        doc = DANGEROUS_EMBED_SINGLE_REGEX.replace(doc, "")
        doc = EXTERNAL_MEDIA_ATTR_REGEX.replace(doc) { m -> "${m.groupValues[1]}=\"\"" }

        // 2. 清洗 <style> 内的外链 @import / url(http...)
        doc = INLINE_STYLE_BLOCK_REGEX.replace(doc) { m ->
            val cleanCss = CSS_EXTERNAL_URL_REGEX.replace(m.groupValues[2], "")
            "${m.groupValues[1]}$cleanCss${m.groupValues[3]}"
        }

        // 3. 将元素上的静态 style="..." 提取至带 nonce 的 <style> 中，实现严格无内联放行 CSP 且保持原样排版
        val hoistedRules = StringBuilder()
        var styleCounter = 0
        doc = INLINE_STYLE_ATTR_TAG_REGEX.replace(doc) { m ->
            val tag = m.groupValues[1]
            val before = m.groupValues[2]
            val rawStyle = m.groupValues[3].ifEmpty { m.groupValues[4] }
            val rawAfter = m.groupValues[5]
            val trimmedAfter = rawAfter.trimEnd()
            val selfClosing = trimmedAfter.endsWith("/")
            val after = if (selfClosing) trimmedAfter.dropLast(1) else rawAfter
            val closeSuffix = if (selfClosing) " />" else ">"
            val cleanDecl = CSS_EXTERNAL_URL_REGEX.replace(rawStyle, "").trim()
            if (cleanDecl.isEmpty()) {
                "<$tag$before$after$closeSuffix"
            } else {
                val cls = "ml-st-${styleCounter++}"
                hoistedRules.append('.').append(cls).append('{').append(cleanDecl).append("}\n")
                val combinedAttrs = "$before$after"
                val classMatch = CLASS_ATTR_REGEX.find(combinedAttrs)
                if (classMatch != null) {
                    val existing = classMatch.groupValues[1].ifEmpty { classMatch.groupValues[2] }
                    val replaced = combinedAttrs.replaceRange(classMatch.range, "class=\"$existing $cls\"")
                    "<$tag$replaced$closeSuffix"
                } else {
                    "<$tag$combinedAttrs class=\"$cls\"$closeSuffix"
                }
            }
        }

        // 4. 给所有内联 <script> 与 <style> 统一注入当次随机 nonce
        doc = INLINE_SCRIPT_OPEN_REGEX.replace(doc) { m ->
            val attrs = NONCE_ATTR_REGEX.replace(m.groupValues[1], "").trim()
            if (attrs.isEmpty()) "<script nonce=\"$nonce\">" else "<script $attrs nonce=\"$nonce\">"
        }
        doc = INLINE_STYLE_OPEN_REGEX.replace(doc) { m ->
            val attrs = NONCE_ATTR_REGEX.replace(m.groupValues[1], "").trim()
            if (attrs.isEmpty()) "<style nonce=\"$nonce\">" else "<style $attrs nonce=\"$nonce\">"
        }

        val cspMeta =
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'nonce-$nonce'; style-src 'nonce-$nonce'; img-src data: blob:; font-src data:; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none';\">"
        val hoistedStyleTag = if (hoistedRules.isNotEmpty()) {
            "\n<style nonce=\"$nonce\">\n$hoistedRules</style>"
        } else {
            ""
        }

        val headMatch = HEAD_OPEN_REGEX.find(doc)
        if (headMatch != null) {
            return doc.replaceRange(
                headMatch.range,
                "${headMatch.value}\n<meta charset=\"utf-8\">\n$cspMeta$hoistedStyleTag",
            )
        }
        val htmlMatch = HTML_OPEN_REGEX.find(doc)
        if (htmlMatch != null) {
            return doc.replaceRange(
                htmlMatch.range,
                "${htmlMatch.value}\n<head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">$cspMeta$hoistedStyleTag</head>",
            )
        }

        val bg = if (isDark) "#0D1117" else "#FFFFFF"
        val fg = if (isDark) "#E6EDF3" else "#0F172A"
        return """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=3,user-scalable=yes">
$cspMeta
<title>${escapeHtml(title)}</title>
<style nonce="$nonce">
  * { box-sizing: border-box; }
  html, body { margin: 0; padding: 14px; background: $bg; color: $fg; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", sans-serif; line-height: 1.6; }
</style>$hoistedStyleTag
</head>
<body>
$doc
</body>
</html>
""".trimIndent()
    }

    private fun buildOfflineMarkdownHtml(markdown: String, title: String, isDark: Boolean): String {
        val nonce = generateCspNonce()
        val bg = if (isDark) "#0B0E14" else "#FFFFFF"
        val surface = if (isDark) "#141923" else "#F8FAFC"
        val border = if (isDark) "#2D3648" else "#CBD5E1"
        val fg = if (isDark) "#E6EDF3" else "#0F172A"
        val muted = if (isDark) "#94A3B8" else "#475569"
        val accent = if (isDark) "#60A5FA" else "#2563EB"
        val bodyHtml = renderMarkdownToSafeHtml(markdown)

        return """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=3,user-scalable=yes">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-$nonce'; img-src data:; base-uri 'none';">
<title>${escapeHtml(title)}</title>
<style nonce="$nonce">
  * { box-sizing: border-box; }
  body {
    margin: 0; padding: 18px 16px 36px 16px;
    background: $bg; color: $fg;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", sans-serif;
    font-size: 14.5px; line-height: 1.7; word-break: break-word;
  }
  h1, h2, h3, h4, h5, h6 { margin: 1.15em 0 0.45em; line-height: 1.3; font-weight: 700; }
  h1 { font-size: 1.55em; border-bottom: 1px solid $border; padding-bottom: 6px; }
  h2 { font-size: 1.3em; border-bottom: 1px solid $border; padding-bottom: 4px; }
  h3 { font-size: 1.12em; }
  p { margin: 0.6em 0; }
  ul, ol { margin: 0.5em 0; padding-left: 22px; }
  li { margin: 0.25em 0; }
  blockquote {
    margin: 0.75em 0; padding: 8px 12px;
    border-left: 3px solid $accent; background: $surface; color: $muted; border-radius: 0 8px 8px 0;
  }
  code {
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 0.9em; background: $surface; padding: 1px 5px; border-radius: 5px; border: 1px solid $border;
  }
  pre {
    background: $surface; border: 1px solid $border; border-radius: 10px;
    padding: 12px; overflow-x: auto; line-height: 1.5;
  }
  pre code { background: transparent; border: none; padding: 0; font-size: 12.5px; }
  table { border-collapse: collapse; width: 100%; margin: 12px 0; font-size: 13px; display: block; overflow-x: auto; }
  th, td { border: 1px solid $border; padding: 7px 10px; text-align: left; }
  th { background: $surface; font-weight: 600; }
  hr { border: none; border-top: 1px solid $border; margin: 16px 0; }
  a { color: $accent; text-decoration: none; }
</style>
</head>
<body>
$bodyHtml
</body>
</html>
""".trimIndent()
    }

    private fun buildOfflineCodeHtml(code: String, title: String, language: String, isDark: Boolean): String {
        val nonce = generateCspNonce()
        val bg = if (isDark) "#0B0E14" else "#F8FAFC"
        val surface = if (isDark) "#141923" else "#FFFFFF"
        val border = if (isDark) "#2D3648" else "#CBD5E1"
        val fg = if (isDark) "#E6EDF3" else "#0F172A"
        val muted = if (isDark) "#64748B" else "#64748B"
        val lines = code.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val rows = StringBuilder(code.length + lines.size * 32)
        for (i in lines.indices) {
            rows.append("<tr><td class=\"ln\">").append(i + 1).append("</td><td class=\"cd\">")
                .append(escapeHtml(lines[i]).ifEmpty { " " })
                .append("</td></tr>\n")
        }
        return """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=3,user-scalable=yes">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-$nonce'; base-uri 'none';">
<title>${escapeHtml(title)}</title>
<style nonce="$nonce">
  * { box-sizing: border-box; }
  body {
    margin: 0; padding: 12px;
    background: $bg; color: $fg;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", sans-serif;
  }
  .hdr {
    display: flex; align-items: center; justify-content: space-between;
    padding: 8px 12px; background: $surface; border: 1px solid $border;
    border-radius: 10px 10px 0 0; font-size: 12px; color: $muted;
  }
  .wrap {
    background: $surface; border: 1px solid $border; border-top: none;
    border-radius: 0 0 10px 10px; overflow-x: auto;
  }
  table { border-collapse: collapse; width: 100%; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 12.5px; line-height: 1.6; }
  td.ln {
    width: 44px; padding: 0 10px; text-align: right; color: $muted;
    user-select: none; border-right: 1px solid $border; vertical-align: top;
  }
  td.cd { padding: 0 12px; white-space: pre; }
</style>
</head>
<body>
<div class="hdr"><span>${escapeHtml(title)}</span><span>${escapeHtml(language.uppercase(Locale.ROOT))} · ${lines.size} 行</span></div>
<div class="wrap"><table><tbody>
$rows</tbody></table></div>
</body>
</html>
""".trimIndent()
    }

    // ============ Pure-Kotlin Safe Markdown -> HTML ============

    private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
    private val BOLD_REGEX = Regex("\\*\\*(.+?)\\*\\*")
    private val ITALIC_REGEX = Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)")
    private val STRIKE_REGEX = Regex("~~(.+?)~~")
    private val LINK_REGEX = Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)")

    private fun renderMarkdownToSafeHtml(markdown: String): String {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = StringBuilder(markdown.length + 256)
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            // Fenced code block
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                val fence = trimmed.take(3)
                val codeBuf = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                    codeBuf.append(lines[i]).append('\n')
                    i++
                }
                if (i < lines.size) i++
                out.append("<pre><code>").append(escapeHtml(codeBuf.toString().trimEnd('\n'))).append("</code></pre>\n")
                continue
            }
            // Heading
            val hm = Regex("^(#{1,6})\\s+(.+)$").matchEntire(trimmed)
            if (hm != null) {
                val lvl = hm.groupValues[1].length
                out.append("<h$lvl>").append(formatInlineMarkdown(hm.groupValues[2])).append("</h$lvl>\n")
                i++
                continue
            }
            // Horizontal rule
            if (Regex("^(?:-{3,}|\\*{3,}|_{3,})$").matches(trimmed)) {
                out.append("<hr>\n")
                i++
                continue
            }
            // Blockquote
            if (trimmed.startsWith(">")) {
                val qLines = ArrayList<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    qLines.add(lines[i].trim().removePrefix(">").trimStart())
                    i++
                }
                out.append("<blockquote>").append(qLines.joinToString("<br>") { formatInlineMarkdown(it) }).append("</blockquote>\n")
                continue
            }
            // Markdown Table
            if (trimmed.contains('|') && i + 1 < lines.size && Regex("^\\|?[\\s:-]+\\|[\\s|:-]+$").matches(lines[i + 1].trim())) {
                val headers = splitTableRow(trimmed)
                i += 2
                out.append("<table><thead><tr>")
                for (h in headers) out.append("<th>").append(formatInlineMarkdown(h)).append("</th>")
                out.append("</tr></thead><tbody>")
                while (i < lines.size && lines[i].trim().contains('|')) {
                    val cells = splitTableRow(lines[i].trim())
                    out.append("<tr>")
                    for (c in headers.indices) {
                        out.append("<td>").append(formatInlineMarkdown(cells.getOrNull(c).orEmpty())).append("</td>")
                    }
                    out.append("</tr>")
                    i++
                }
                out.append("</tbody></table>\n")
                continue
            }
            // Unordered list
            if (Regex("^[-*+]\\s+.+$").matches(trimmed)) {
                out.append("<ul>")
                while (i < lines.size && Regex("^[-*+]\\s+(.+)$").matches(lines[i].trim())) {
                    val item = lines[i].trim().replaceFirst(Regex("^[-*+]\\s+"), "")
                    out.append("<li>").append(formatInlineMarkdown(item)).append("</li>")
                    i++
                }
                out.append("</ul>\n")
                continue
            }
            // Ordered list
            if (Regex("^\\d+\\.\\s+.+$").matches(trimmed)) {
                out.append("<ol>")
                while (i < lines.size && Regex("^\\d+\\.\\s+(.+)$").matches(lines[i].trim())) {
                    val item = lines[i].trim().replaceFirst(Regex("^\\d+\\.\\s+"), "")
                    out.append("<li>").append(formatInlineMarkdown(item)).append("</li>")
                    i++
                }
                out.append("</ol>\n")
                continue
            }
            // Paragraph
            val para = ArrayList<String>()
            while (i < lines.size) {
                val cur = lines[i].trim()
                if (cur.isEmpty() || cur.startsWith("#") || cur.startsWith(">") ||
                    cur.startsWith("```") || cur.startsWith("~~~") ||
                    Regex("^[-*+]\\s+").containsMatchIn(cur) ||
                    Regex("^\\d+\\.\\s+").containsMatchIn(cur)
                ) {
                    break
                }
                para.add(cur)
                i++
            }
            out.append("<p>").append(para.joinToString("<br>") { formatInlineMarkdown(it) }).append("</p>\n")
        }
        return out.toString()
    }

    private fun splitTableRow(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    private fun formatInlineMarkdown(raw: String): String {
        val codeSpans = ArrayList<String>()
        var s = INLINE_CODE_REGEX.replace(raw) { m ->
            val token = "\u0000CODE${codeSpans.size}\u0000"
            codeSpans.add("<code>${escapeHtml(m.groupValues[1])}</code>")
            token
        }
        s = escapeHtml(s)
        s = LINK_REGEX.replace(s) { m ->
            val label = m.groupValues[1]
            val href = m.groupValues[2].trim()
            val safeHref = isSafeMarkdownHref(href)
            if (safeHref) "<a href=\"$href\">$label</a>" else label
        }
        s = BOLD_REGEX.replace(s, "<strong>$1</strong>")
        s = STRIKE_REGEX.replace(s, "<del>$1</del>")
        s = ITALIC_REGEX.replace(s, "<em>$1</em>")
        for (idx in codeSpans.indices) {
            s = s.replace("\u0000CODE$idx\u0000", codeSpans[idx])
        }
        return s
    }

    private fun isSafeMarkdownHref(escapedHref: String): Boolean {
        val lower = escapedHref.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        return lower.startsWith("#") ||
            lower.startsWith("mailto:") ||
            lower.startsWith("tel:")
    }
}
