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

    // HTML 离线净化与 Nonce 注入正则（按 HTML5 原文块规则同步掩码注释、<script> 与 <style>）
    private val RAW_BLOCK_OR_COMMENT_REGEX = Regex(
        "(?is)<!--.*?-->|<script\\b([^>]*)>(.*?)</script\\s*>|<style\\b([^>]*)>(.*?)</style\\s*>",
    )
    private val STRAY_SCRIPT_OR_STYLE_TAG_REGEX = Regex("(?is)</?(?:script|style)\\b[^>]*>")
    private val SCRIPT_SRC_ATTR_REGEX = Regex("(?is)\\bsrc\\s*=")
    private val EXISTING_CSP_OR_REFRESH_META_REGEX = Regex(
        "(?is)<meta\\b[^>]*http-equiv\\s*=\\s*['\"]?\\s*(?:content-security-policy|refresh)\\b[^>]*>",
    )
    private val EXTERNAL_LINK_TAG_REGEX = Regex(
        "(?is)<link\\b[^>]*\\bhref\\s*=\\s*(?:\"\\s*(?:https?:|//)[^\"]*\"|'\\s*(?:https?:|//)[^']*'|\\s*(?:https?:|//)[^\\s>]+)[^>]*>",
    )
    private val URI_ATTR_REGEX = Regex(
        "(?is)\\b((?:xlink:)?href|src|poster|srcset|action|formaction)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
    )
    private val DANGEROUS_EMBED_BLOCK_REGEX = Regex("(?is)<(iframe|object|embed|applet|base)\\b[^>]*>.*?</\\1\\s*>")
    private val DANGEROUS_EMBED_SINGLE_REGEX = Regex("(?is)</?(iframe|object|embed|applet|base)\\b[^>]*>")
    private val CSS_DANGEROUS_REGEX = Regex(
        "(?is)@import\\b[^;]*;?|expression\\s*\\([^)]*\\)|behavior\\s*:[^;\"']+|url\\s*\\(\\s*['\"]?\\s*(?:https?:|//|javascript:|vbscript:|file:|data\\s*:\\s*text/html|data\\s*:\\s*image/svg\\+xml)[^)]*\\)",
    )
    private val INLINE_STYLE_ATTR_TAG_REGEX = Regex("(?is)<([a-zA-Z][a-zA-Z0-9:-]*)\\b([^>]*?)\\sstyle\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')([^>]*)>")
    private val CLASS_ATTR_REGEX = Regex("(?is)\\bclass\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    private val NONCE_ATTR_REGEX = Regex("(?is)\\bnonce\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+)")
    private val HEAD_OPEN_REGEX = Regex("(?is)<head\\b[^>]*>")
    private val HEAD_CLOSE_REGEX = Regex("(?is)</head\\s*>")
    private val BODY_CLOSE_REGEX = Regex("(?is)</body\\s*>")
    private val HTML_OPEN_REGEX = Regex("(?is)<html\\b[^>]*>")
    private val VIEWPORT_META_REGEX = Regex("(?is)<meta\\b[^>]*\\bname\\s*=\\s*['\"]?\\s*viewport\\b[^>]*>")
    private val HTML_ENTITY_DEC_REGEX = Regex("&#(\\d+);?")
    private val HTML_ENTITY_HEX_REGEX = Regex("&#[xX]([0-9a-fA-F]+);?")
    private val DANGEROUS_URI_SCHEME_REGEX = Regex(
        "(?i)^\\s*(?:javascript|vbscript|livescript|mocha|file|https?|data\\s*:\\s*text/html|data\\s*:\\s*image/svg\\+xml)\\s*:|^\\s*//",
    )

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
    fun buildPreviewHtml(artifact: ChatArtifact, isDark: Boolean, amoled: Boolean = false): String = when (artifact.kind) {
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
        ArtifactKind.HTML -> buildOfflineHtmlArtifact(artifact.content, artifact.title, isDark, amoled)
        ArtifactKind.MARKDOWN -> buildOfflineMarkdownHtml(artifact.content, artifact.title, isDark, amoled)
        ArtifactKind.CODE -> buildOfflineCodeHtml(artifact.content, artifact.title, artifact.language, isDark, amoled)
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

    private fun decodeUriEntities(input: String): String {
        var out = HTML_ENTITY_HEX_REGEX.replace(input) { m ->
            val cp = m.groupValues[1].toIntOrNull(16) ?: return@replace ""
            if (cp in 1..0x10FFFF) String(Character.toChars(cp)) else ""
        }
        out = HTML_ENTITY_DEC_REGEX.replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(10) ?: return@replace ""
            if (cp in 1..0x10FFFF) String(Character.toChars(cp)) else ""
        }
        return out
            .replace("&colon;", ":", ignoreCase = true)
            .replace("&tab;", "\t", ignoreCase = true)
            .replace("&newline;", "\n", ignoreCase = true)
    }

    private fun isDangerousOrExternalUri(raw: String): Boolean {
        val decoded = decodeUriEntities(raw)
            .filter { it.code >= 0x20 && it != '\u007F' }
            .replace(" ", "")
            .replace("\t", "")
            .trim()
        if (decoded.isEmpty()) return false
        return DANGEROUS_URI_SCHEME_REGEX.containsMatchIn(decoded)
    }

    private fun buildOfflineHtmlArtifact(
        rawHtml: String,
        title: String,
        isDark: Boolean,
        amoled: Boolean = false,
    ): String {
        val nonce = generateCspNonce()
        var doc = rawHtml.replace('\u0000', ' ')

        // 1. 先单遍左至右掩码所有 HTML 注释、内联 <script> 与 <style>（外链 <script src=...> 直接移除）：
        //    - 防止 <!-- <head> --> 欺骗 CSP 注入；
        //    - 防止 style="..." 提升误改写 <script> 内的 JS 字符串引发 SyntaxError；
        //    - 防止 <style> 内部的伪 <script> 文本被误当成脚本授予 nonce。
        val placeholders = ArrayList<Pair<String, String>>()
        doc = RAW_BLOCK_OR_COMMENT_REGEX.replace(doc) { m ->
            val full = m.value
            when {
                full.startsWith("<!--") -> {
                    val token = "\u0000MLPH_${nonce}_${placeholders.size}\u0000"
                    placeholders.add(token to full)
                    token
                }
                full.startsWith("<script", ignoreCase = true) -> {
                    val rawAttrs = m.groupValues[1]
                    val body = m.groupValues[2]
                    if (SCRIPT_SRC_ATTR_REGEX.containsMatchIn(rawAttrs)) {
                        ""
                    } else {
                        val cleanAttrs = NONCE_ATTR_REGEX.replace(rawAttrs, "").trim()
                        val openTag = if (cleanAttrs.isEmpty()) {
                            "<script nonce=\"$nonce\">"
                        } else {
                            "<script $cleanAttrs nonce=\"$nonce\">"
                        }
                        val token = "\u0000MLPH_${nonce}_${placeholders.size}\u0000"
                        placeholders.add(token to "$openTag$body</script>")
                        token
                    }
                }
                else -> {
                    val rawAttrs = m.groupValues[3]
                    val cleanCss = CSS_DANGEROUS_REGEX.replace(m.groupValues[4], "")
                    val cleanAttrs = NONCE_ATTR_REGEX.replace(rawAttrs, "").trim()
                    val openTag = if (cleanAttrs.isEmpty()) {
                        "<style nonce=\"$nonce\">"
                    } else {
                        "<style $cleanAttrs nonce=\"$nonce\">"
                    }
                    val token = "\u0000MLPH_${nonce}_${placeholders.size}\u0000"
                    placeholders.add(token to "$openTag$cleanCss</style>")
                    token
                }
            }
        }
        // 移除任何未闭合的孤立 <script> / <style> 标签
        doc = STRAY_SCRIPT_OR_STYLE_TAG_REGEX.replace(doc, "")

        // 2. 清除原有 CSP / meta refresh、外部样式表链接、危险嵌套标签及危险/外链 URI 属性（含无引号形式）
        doc = EXISTING_CSP_OR_REFRESH_META_REGEX.replace(doc, "")
        doc = EXTERNAL_LINK_TAG_REGEX.replace(doc, "")
        doc = DANGEROUS_EMBED_BLOCK_REGEX.replace(doc, "")
        doc = DANGEROUS_EMBED_SINGLE_REGEX.replace(doc, "")
        doc = URI_ATTR_REGEX.replace(doc) { m ->
            val attrName = m.groupValues[1]
            val rawVal = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
            if (isDangerousOrExternalUri(rawVal)) "$attrName=\"\"" else m.value
        }

        // 3. 将元素上的静态 style="..." 安全提升至带 nonce 的 <style>（严禁 </style> / < > { } 逃逸）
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
            val truncatedStyle = rawStyle
                .substringBefore('<')
                .substringBefore('>')
                .substringBefore('{')
                .substringBefore('}')
            val cleanDecl = CSS_DANGEROUS_REGEX.replace(truncatedStyle, "")
                .replace(Regex("(?i)</?style"), "")
                .replace(Regex("[<>{}]"), "")
                .trim()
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

        val useAmoled = isDark && amoled
        val bg = when {
            useAmoled -> "#000000"
            isDark -> "#262624"
            else -> "#FAF9F5"
        }
        val fg = if (isDark) "#ECEBE6" else "#141413"

        val cspMeta =
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'nonce-$nonce'; style-src 'nonce-$nonce'; img-src data: blob:; font-src data:; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none';\">"
        val viewportMeta = if (VIEWPORT_META_REGEX.containsMatchIn(doc)) {
            ""
        } else {
            "\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">"
        }
        // 零特异性兜底：仅在作者未声明 html/body 背景与文字颜色时提供 Claude 主题默认色，绝不覆盖作者样式
        val fallbackThemeStyle = "\n<style nonce=\"$nonce\">:where(html, body) { background: $bg; color: $fg; }</style>"
        val hoistedStyleTag = if (hoistedRules.isNotEmpty()) {
            "\n<style nonce=\"$nonce\">\n$hoistedRules</style>"
        } else {
            ""
        }

        val headMatch = HEAD_OPEN_REGEX.find(doc)
        var assembled = when {
            headMatch != null -> {
                val withHeadTop = doc.replaceRange(
                    headMatch.range,
                    "${headMatch.value}\n<meta charset=\"utf-8\">$viewportMeta\n$cspMeta$fallbackThemeStyle",
                )
                if (hoistedStyleTag.isEmpty()) {
                    withHeadTop
                } else {
                    val headCloseMatch = HEAD_CLOSE_REGEX.find(withHeadTop)
                    if (headCloseMatch != null) {
                        withHeadTop.replaceRange(
                            headCloseMatch.range,
                            "$hoistedStyleTag\n${headCloseMatch.value}",
                        )
                    } else {
                        val bodyCloseMatch = BODY_CLOSE_REGEX.find(withHeadTop)
                        if (bodyCloseMatch != null) {
                            withHeadTop.replaceRange(
                                bodyCloseMatch.range,
                                "$hoistedStyleTag\n${bodyCloseMatch.value}",
                            )
                        } else {
                            withHeadTop + hoistedStyleTag
                        }
                    }
                }
            }
            else -> {
                val htmlMatch = HTML_OPEN_REGEX.find(doc)
                if (htmlMatch != null) {
                    val withHead = doc.replaceRange(
                        htmlMatch.range,
                        "${htmlMatch.value}\n<head><meta charset=\"utf-8\">$viewportMeta\n$cspMeta$fallbackThemeStyle</head>",
                    )
                    if (hoistedStyleTag.isEmpty()) {
                        withHead
                    } else {
                        val bodyCloseMatch = BODY_CLOSE_REGEX.find(withHead)
                        if (bodyCloseMatch != null) {
                            withHead.replaceRange(
                                bodyCloseMatch.range,
                                "$hoistedStyleTag\n${bodyCloseMatch.value}",
                            )
                        } else {
                            withHead + hoistedStyleTag
                        }
                    }
                } else {
                    """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3, user-scalable=yes">
$cspMeta
<title>${escapeHtml(title)}</title>
<style nonce="$nonce">
  * { box-sizing: border-box; }
  html, body { margin: 0; padding: 14px; background: $bg; color: $fg; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", sans-serif; line-height: 1.65; }
</style>$hoistedStyleTag
</head>
<body>
$doc
</body>
</html>
""".trimIndent()
                }
            }
        }

        // 6. 还原掩码后的 HTML 注释与已注入 nonce 的内联脚本
        for ((token, original) in placeholders) {
            assembled = assembled.replace(token, original)
        }
        return assembled
    }

    private fun buildOfflineMarkdownHtml(
        markdown: String,
        title: String,
        isDark: Boolean,
        amoled: Boolean = false,
    ): String {
        val nonce = generateCspNonce()
        val useAmoled = isDark && amoled
        val bg = when { useAmoled -> "#000000"; isDark -> "#262624"; else -> "#FAF9F5" }
        val surface = when { useAmoled -> "#121210"; isDark -> "#2F2E2B"; else -> "#FFFFFF" }
        val border = when { useAmoled -> "#292826"; isDark -> "#3E3D3A"; else -> "#E5E1D6" }
        val fg = if (isDark) "#ECEBE6" else "#141413"
        val muted = when { useAmoled -> "#96948E"; isDark -> "#9E9C96"; else -> "#6E6A63" }
        val accent = if (isDark) "#D97757" else "#B85635"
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

    private fun buildOfflineCodeHtml(
        code: String,
        title: String,
        language: String,
        isDark: Boolean,
        amoled: Boolean = false,
    ): String {
        val nonce = generateCspNonce()
        val useAmoled = isDark && amoled
        val bg = when { useAmoled -> "#000000"; isDark -> "#262624"; else -> "#FAF9F5" }
        val surface = when { useAmoled -> "#121210"; isDark -> "#2F2E2B"; else -> "#FFFFFF" }
        val border = when { useAmoled -> "#292826"; isDark -> "#3E3D3A"; else -> "#E5E1D6" }
        val fg = if (isDark) "#ECEBE6" else "#141413"
        val muted = when { useAmoled -> "#96948E"; isDark -> "#9E9C96"; else -> "#6E6A63" }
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
    private val MD_HEADING_LINE_REGEX = Regex("^(#{1,6})\\s+(.+)$")
    private val MD_HR_LINE_REGEX = Regex("^(?:-{3,}|\\*{3,}|_{3,})$")
    private val MD_UL_LINE_REGEX = Regex("^[-*+]\\s+.+$")
    private val MD_UL_PREFIX_REGEX = Regex("^[-*+]\\s+")
    private val MD_OL_LINE_REGEX = Regex("^\\d+\\.\\s+.+$")
    private val MD_OL_PREFIX_REGEX = Regex("^\\d+\\.\\s+")
    private val MD_TABLE_SEP_REGEX = Regex("^\\|?[\\s:-]+\\|[\\s|:-]+$")

    private fun isMarkdownBlockStart(lines: List<String>, idx: Int): Boolean {
        val cur = lines[idx].trim()
        if (cur.isEmpty()) return true
        if (cur.startsWith("```") || cur.startsWith("~~~")) return true
        if (MD_HEADING_LINE_REGEX.matches(cur)) return true
        if (MD_HR_LINE_REGEX.matches(cur)) return true
        if (cur.startsWith(">")) return true
        if (cur.contains('|') && idx + 1 < lines.size && MD_TABLE_SEP_REGEX.matches(lines[idx + 1].trim())) return true
        if (MD_UL_LINE_REGEX.matches(cur)) return true
        if (MD_OL_LINE_REGEX.matches(cur)) return true
        return false
    }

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
            val hm = MD_HEADING_LINE_REGEX.matchEntire(trimmed)
            if (hm != null) {
                val lvl = hm.groupValues[1].length
                out.append("<h$lvl>").append(formatInlineMarkdown(hm.groupValues[2])).append("</h$lvl>\n")
                i++
                continue
            }
            // Horizontal rule
            if (MD_HR_LINE_REGEX.matches(trimmed)) {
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
            if (trimmed.contains('|') && i + 1 < lines.size && MD_TABLE_SEP_REGEX.matches(lines[i + 1].trim())) {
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
            if (MD_UL_LINE_REGEX.matches(trimmed)) {
                out.append("<ul>")
                while (i < lines.size && MD_UL_LINE_REGEX.matches(lines[i].trim())) {
                    val item = lines[i].trim().replaceFirst(MD_UL_PREFIX_REGEX, "")
                    out.append("<li>").append(formatInlineMarkdown(item)).append("</li>")
                    i++
                }
                out.append("</ul>\n")
                continue
            }
            // Ordered list
            if (MD_OL_LINE_REGEX.matches(trimmed)) {
                out.append("<ol>")
                while (i < lines.size && MD_OL_LINE_REGEX.matches(lines[i].trim())) {
                    val item = lines[i].trim().replaceFirst(MD_OL_PREFIX_REGEX, "")
                    out.append("<li>").append(formatInlineMarkdown(item)).append("</li>")
                    i++
                }
                out.append("</ol>\n")
                continue
            }
            // Paragraph: 始终至少消费首行，且仅在 para 非空且遇到与外层完全一致的块起始时中止，杜绝死循环
            val para = ArrayList<String>()
            while (i < lines.size) {
                if (para.isNotEmpty() && isMarkdownBlockStart(lines, i)) break
                para.add(lines[i].trim())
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
