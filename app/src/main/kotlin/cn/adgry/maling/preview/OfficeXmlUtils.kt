package cn.adgry.maling.preview

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.EntityResolver
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Office 文档转自包含 HTML 的转换结果。
 */
data class ConvertedHtml(
    val html: String,
    val truncated: Boolean = false,
    val summary: String = "",
)

/**
 * OOXML 转换公共安全工具与基础 DOM/样式辅助方法。
 *
 * 仅依赖 JDK 标准库（ZipFile + DocumentBuilderFactory + Base64），
 * 保证 Android API 26+ 与 JVM JUnit 4 行为完全一致。
 */
object OfficeXmlUtils {

    const val MAX_XML_ENTRY_BYTES = 12 * 1024 * 1024
    const val MAX_SINGLE_IMAGE_BYTES = 4 * 1024 * 1024
    const val MAX_TOTAL_IMAGE_BYTES = 24 * 1024 * 1024
    const val MAX_SPREADSHEET_SHEETS = 30
    const val MAX_SPREADSHEET_ROWS = 5_000
    const val MAX_SPREADSHEET_COLS = 100
    const val MAX_PPTX_SLIDES = 120
    const val NS_RELATIONSHIPS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    const val NS_STRICT_RELATIONSHIPS = "http://purl.oclc.org/ooxml/officeDocument/relationships"

    private val HEX_COLOR_REGEX = Regex("^[0-9a-fA-F]{6}$")

    private val IMAGE_MIME_BY_EXT = mapOf(
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "bmp" to "image/bmp",
    )

    sealed interface EntryReadResult {
        data class Found(val bytes: ByteArray) : EntryReadResult
        data object NotFound : EntryReadResult
        data object TooLarge : EntryReadResult
        data object InvalidPath : EntryReadResult
    }

    data class RelationshipInfo(
        val id: String,
        val type: String,
        val resolvedZipPath: String?,
        val isExternal: Boolean,
    )

    /**
     * 按文档作用域跟踪图片总字节数与去重缓存，防止超大内嵌媒体耗尽 WebView 内存。
     */
    class ImageBudget(
        private val maxSingleBytes: Int = MAX_SINGLE_IMAGE_BYTES,
        private val maxTotalBytes: Int = MAX_TOTAL_IMAGE_BYTES,
    ) {
        private val cache = mutableMapOf<String, String?>()
        var totalLoadedBytes: Int = 0
            private set
        var loadedCount: Int = 0
            private set
        var limitExceeded: Boolean = false
            private set

        fun loadDataUri(zip: ZipFile, entryPath: String): String? {
            if (entryPath in cache) return cache[entryPath]
            val readResult = readEntryWithStatus(zip, entryPath, maxSingleBytes)
            val dataUri = when (readResult) {
                is EntryReadResult.Found -> {
                    val bytes = readResult.bytes
                    if (totalLoadedBytes + bytes.size > maxTotalBytes) {
                        limitExceeded = true
                        null
                    } else {
                        val uri = imageDataUri(entryPath, bytes)
                        if (uri != null) {
                            totalLoadedBytes += bytes.size
                            loadedCount++
                        }
                        uri
                    }
                }
                EntryReadResult.TooLarge -> {
                    limitExceeded = true
                    null
                }
                EntryReadResult.NotFound, EntryReadResult.InvalidPath -> null
            }
            cache[entryPath] = dataUri
            return dataUri
        }
    }

    /**
     * 按流字节限额安全读取 ZIP 条目；拒绝包含 `..` 的路径与超过 [maxBytes] 的解压流（防 Zip 炸弹）。
     */
    fun safeReadEntryBytes(zip: ZipFile, entryPath: String, maxBytes: Int = MAX_XML_ENTRY_BYTES): ByteArray? =
        (readEntryWithStatus(zip, entryPath, maxBytes) as? EntryReadResult.Found)?.bytes

    /**
     * 读取 ZIP 条目并区分「缺失」「路径非法」「超限」，便于上层给出精确错误或截断标记。
     */
    fun readEntryWithStatus(
        zip: ZipFile,
        entryPath: String,
        maxBytes: Int = MAX_XML_ENTRY_BYTES,
    ): EntryReadResult {
        if (maxBytes <= 0) return EntryReadResult.TooLarge
        val cleanPath = sanitizeZipEntryPath(entryPath) ?: return EntryReadResult.InvalidPath
        val entry = findZipEntry(zip, cleanPath) ?: return EntryReadResult.NotFound
        if (entry.isDirectory) return EntryReadResult.NotFound
        // 先检查声明大小作快速拦截，但仍必须在流拷贝阶段按实际字节计数（ZIP 头部 size 可被伪造）
        if (entry.size > maxBytes.toLong()) return EntryReadResult.TooLarge

        zip.getInputStream(entry).use { input ->
            val initialCap = if (entry.size in 1..65536) entry.size.toInt() else 4096
            val out = ByteArrayOutputStream(initialCap)
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    return EntryReadResult.TooLarge
                }
                out.write(buf, 0, n)
            }
            return EntryReadResult.Found(out.toByteArray())
        }
    }

    /**
     * 将 `.rels` 中的相对或绝对 Target 安全解析为 ZIP 根相对路径，禁止向上逃逸出 ZIP 根。
     */
    fun resolveZipTarget(baseDir: String, target: String): String? {
        if (target.isBlank() || target.contains('\u0000')) return null
        val normalized = target.replace('\\', '/').trim()
        val lower = normalized.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("file:") || lower.startsWith("javascript:")) {
            return null
        }

        val stack = if (normalized.startsWith("/")) {
            mutableListOf()
        } else {
            baseDir.replace('\\', '/')
                .split('/')
                .filter { it.isNotEmpty() && it != "." }
                .toMutableList()
        }

        for (seg in normalized.trimStart('/').split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> {
                    if (stack.isEmpty()) return null
                    stack.removeAt(stack.lastIndex)
                }
                else -> stack.add(seg)
            }
        }
        return if (stack.isEmpty()) null else stack.joinToString("/")
    }

    /**
     * 使用防 XXE 加固的 [DocumentBuilderFactory] 解析 XML 字节数组。
     *
     * 为兼容 JVM Xerces 与 Android Harmony/Expat 解析器差异，逐项尝试安全特性，
     * 同时显式拦截 prolog 中的 `<!DOCTYPE`/`<!ENTITY` 并屏蔽外部实体解析器。
     */
    fun parseXml(bytes: ByteArray): Document {
        val cleanBytes = stripUtf8Bom(bytes)
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isValidating = false
        factory.isExpandEntityReferences = false
        runCatching { factory.isXIncludeAware = false }

        runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        runCatching { factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
        runCatching { factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }

        // Android Harmony 等部分实现不支持 disallow-doctype-decl，预先阻断 prolog 中的 DTD/实体声明
        if (hasDtdOrEntityInProlog(cleanBytes)) {
            throw SAXException("检测到被禁止的 XML DOCTYPE 或 ENTITY 声明")
        }

        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver(
            EntityResolver { _, systemId ->
                throw SAXException("已阻止外部 XML 实体解析: ${systemId ?: ""}")
            },
        )
        builder.setErrorHandler(
            object : ErrorHandler {
                override fun warning(exception: SAXParseException) = Unit
                override fun error(exception: SAXParseException) {
                    throw exception
                }
                override fun fatalError(exception: SAXParseException) {
                    throw exception
                }
            },
        )
        return builder.parse(ByteArrayInputStream(cleanBytes))
    }

    /**
     * 解析 OOXML `.rels` 关系表。
     */
    fun parseRelationships(zip: ZipFile, relsPath: String, baseDir: String): Map<String, RelationshipInfo> {
        val readResult = readEntryWithStatus(zip, relsPath, MAX_XML_ENTRY_BYTES)
        val bytes = when (readResult) {
            is EntryReadResult.Found -> readResult.bytes
            EntryReadResult.NotFound -> return emptyMap()
            EntryReadResult.TooLarge -> throw IllegalArgumentException("关系描述文件超出 12 MB 安全上限")
            EntryReadResult.InvalidPath -> return emptyMap()
        }
        val doc = parseXml(bytes)
        val result = mutableMapOf<String, RelationshipInfo>()
        for (el in descendantsByLocalName(doc.documentElement, "Relationship")) {
            val id = attr(el, "Id") ?: continue
            val type = attr(el, "Type").orEmpty()
            val target = attr(el, "Target").orEmpty()
            val isExternal = attr(el, "TargetMode").equals("External", ignoreCase = true)
            val resolved = if (isExternal) target else resolveZipTarget(baseDir, target)
            result[id] = RelationshipInfo(
                id = id,
                type = type,
                resolvedZipPath = resolved,
                isExternal = isExternal,
            )
        }
        return result
    }

    /**
     * 转义全部 HTML 特殊字符（含单双引号），防止文档内容引发 XSS。
     */
    fun escapeHtml(text: String): String {
        if (text.isEmpty()) return ""
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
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
     * 将支持的图片字节编码为 `data:<mime>;base64,...`，超出 4 MB 或不支持格式返回 null。
     */
    fun imageDataUri(entryName: String, bytes: ByteArray): String? {
        if (bytes.isEmpty() || bytes.size > MAX_SINGLE_IMAGE_BYTES) return null
        val ext = entryName.substringAfterLast('.', "").lowercase()
        val mime = IMAGE_MIME_BY_EXT[ext] ?: return null
        val encoded = Base64.getEncoder().encodeToString(bytes)
        return "data:$mime;base64,$encoded"
    }

    /**
     * 校验 6 位十六进制颜色，在暗色主题下过滤近黑字体以免不可读。
     */
    fun sanitizeHexColor(raw: String?, darkTheme: Boolean = false): String? {
        val hex = raw?.trim()?.removePrefix("#") ?: return null
        if (!HEX_COLOR_REGEX.matches(hex)) return null
        if (darkTheme) {
            val r = hex.substring(0, 2).toInt(16)
            val g = hex.substring(2, 4).toInt(16)
            val b = hex.substring(4, 6).toInt(16)
            if (r < 0x38 && g < 0x38 && b < 0x38) return null
        }
        return "#${hex.uppercase()}"
    }

    /**
     * 安全映射文本对齐方式（仅允许已知安全值）。
     */
    fun sanitizeAlign(raw: String?): String? = when (raw?.lowercase()) {
        "center", "ctr" -> "center"
        "right", "end", "r" -> "right"
        "both", "distribute", "just", "justify" -> "justify"
        "left", "start", "l" -> "left"
        else -> null
    }

    /**
     * 生成统一移动端响应式 HTML 文档外壳（按需附带局部脚本，DOCX/CSV/PPTX 传入空脚本）。
     */
    fun wrapHtmlDocument(
        title: String,
        darkTheme: Boolean,
        extraCss: String = "",
        bodyHtml: String,
        extraScript: String = "",
        amoled: Boolean = false,
    ): String {
        val baseCss = sharedMobileCss(darkTheme = darkTheme, amoled = amoled)
        val scriptBlock = if (extraScript.isNotBlank()) "\n<script>\n$extraScript\n</script>" else ""
        return """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0, user-scalable=yes"/>
<title>${escapeHtml(title)}</title>
<style>
$baseCss
$extraCss
</style>
</head>
<body>
$bodyHtml$scriptBlock
</body>
</html>"""
    }

    fun truncationBannerHtml(message: String): String =
        "<div class=\"truncation-notice\">${escapeHtml(message)}</div>"

    fun localNameOf(node: Node): String = node.localName ?: node.nodeName.substringAfter(':')

    fun attr(el: Element, localName: String, preferredPrefix: String? = null): String? {
        val attrs = el.attributes
        var prefixedFallback: String? = null
        var unprefixedFallback: String? = null
        for (i in 0 until attrs.length) {
            val node = attrs.item(i)
            val nodeName = node.nodeName
            val local = node.localName ?: nodeName.substringAfter(':')
            if (local == localName) {
                if (preferredPrefix == null) return node.nodeValue
                val ns = node.namespaceURI
                if (preferredPrefix == "r" && (ns == NS_RELATIONSHIPS || ns == NS_STRICT_RELATIONSHIPS)) {
                    return node.nodeValue
                }
                if (nodeName.startsWith("$preferredPrefix:")) return node.nodeValue
                if (nodeName.contains(':') || ns != null) {
                    if (prefixedFallback == null) prefixedFallback = node.nodeValue
                } else {
                    if (unprefixedFallback == null) unprefixedFallback = node.nodeValue
                }
            }
        }
        return prefixedFallback ?: unprefixedFallback
    }

    fun childElements(parent: Element): List<Element> {
        val result = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element) result.add(node)
        }
        return result
    }

    fun childElementsByLocalName(parent: Element, localName: String): List<Element> =
        childElements(parent).filter { localNameOf(it) == localName }

    fun firstChildByLocalName(parent: Element, localName: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && localNameOf(node) == localName) return node
        }
        return null
    }

    fun descendantsByLocalName(root: Element, localName: String): List<Element> {
        val out = mutableListOf<Element>()
        fun walk(el: Element) {
            val children = el.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i)
                if (node is Element) {
                    if (localNameOf(node) == localName) out.add(node)
                    walk(node)
                }
            }
        }
        walk(root)
        return out
    }

    /**
     * 展开直接子节点并自动选择 `mc:AlternateContent` 的 `mc:Choice` 分支，避免重复渲染。
     */
    fun effectiveChildElements(parent: Element): List<Element> {
        val result = mutableListOf<Element>()
        for (child in childElements(parent)) {
            if (localNameOf(child) == "AlternateContent") {
                val branch = firstChildByLocalName(child, "Choice")
                    ?: firstChildByLocalName(child, "Fallback")
                if (branch != null) {
                    result.addAll(effectiveChildElements(branch))
                }
            } else {
                result.add(child)
            }
        }
        return result
    }

    private fun sanitizeZipEntryPath(rawPath: String): String? {
        if (rawPath.isBlank() || rawPath.contains('\u0000')) return null
        val normalized = rawPath.replace('\\', '/').trim().trimStart('/')
        if (normalized.isEmpty()) return null
        val segments = normalized.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return normalized
    }

    private fun findZipEntry(zip: ZipFile, cleanPath: String): ZipEntry? {
        zip.getEntry(cleanPath)?.let { return it }
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val candidate = entries.nextElement()
            val candidateClean = sanitizeZipEntryPath(candidate.name) ?: continue
            if (candidateClean.equals(cleanPath, ignoreCase = true)) {
                return candidate
            }
        }
        return null
    }

    private fun stripUtf8Bom(bytes: ByteArray): ByteArray {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return bytes.copyOfRange(3, bytes.size)
        }
        return bytes
    }

    internal fun hasDtdOrEntityInProlog(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val head = String(bytes, detectXmlCharset(bytes))
        var i = 0
        while (i < head.length) {
            val lt = head.indexOf('<', i)
            if (lt < 0) return false
            if (lt + 1 >= head.length) return true
            val next = head[lt + 1]
            when {
                next == '?' -> {
                    val end = head.indexOf("?>", lt + 2)
                    if (end < 0) return true
                    i = end + 2
                }
                head.startsWith("<!--", lt) -> {
                    val end = head.indexOf("-->", lt + 4)
                    if (end < 0) return true
                    i = end + 3
                }
                next == '!' -> {
                    var pos = lt + 2
                    while (pos < head.length && head[pos].isWhitespace()) pos++
                    if (matchesKeywordAt(head, pos, "DOCTYPE") || matchesKeywordAt(head, pos, "ENTITY")) {
                        return true
                    }
                    val end = head.indexOf('>', lt + 2)
                    if (end < 0) return true
                    i = end + 1
                }
                else -> return false
            }
        }
        return false
    }

    private fun detectXmlCharset(bytes: ByteArray): Charset {
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            when {
                b0 == 0x00 && b1 == 0x00 && b2 == 0xFE && b3 == 0xFF -> return Charset.forName("UTF-32BE")
                b0 == 0xFF && b1 == 0xFE && b2 == 0x00 && b3 == 0x00 -> return Charset.forName("UTF-32LE")
                b0 == 0x00 && b1 == 0x00 && b2 == 0x00 && b3 != 0x00 -> return Charset.forName("UTF-32BE")
                b0 != 0x00 && b1 == 0x00 && b2 == 0x00 && b3 == 0x00 -> return Charset.forName("UTF-32LE")
            }
        }
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            when {
                b0 == 0xFE && b1 == 0xFF -> return Charsets.UTF_16BE
                b0 == 0xFF && b1 == 0xFE -> return Charsets.UTF_16LE
                b0 == 0x00 && b1 != 0x00 -> return Charsets.UTF_16BE
                b0 != 0x00 && b1 == 0x00 -> return Charsets.UTF_16LE
            }
        }
        return Charsets.UTF_8
    }

    private fun matchesKeywordAt(text: String, pos: Int, keyword: String): Boolean {
        if (pos + keyword.length > text.length) return false
        if (!text.regionMatches(pos, keyword, 0, keyword.length, ignoreCase = true)) return false
        val after = pos + keyword.length
        if (after >= text.length) return true
        val ch = text[after]
        return !ch.isLetterOrDigit() && ch != '_' && ch != '-'
    }

    /**
     * 统一 Claude Mobile 暖纸（Parchment）/ 暖炭（Charcoal）/ 纯黑（AMOLED）移动端预览基础样式。
     */
    fun sharedMobileCss(darkTheme: Boolean, amoled: Boolean = false): String {
        val isAmoled = darkTheme && amoled
        val bg = when {
            isAmoled -> "#000000"
            darkTheme -> "#262624"
            else -> "#FAF9F5"
        }
        val surface = when {
            isAmoled -> "#121210"
            darkTheme -> "#2F2E2B"
            else -> "#FFFFFF"
        }
        val text = if (darkTheme) "#ECEBE6" else "#141413"
        val muted = when {
            isAmoled -> "#9E9B93"
            darkTheme -> "#A6A39B"
            else -> "#5F5D57"
        }
        val border = when {
            isAmoled -> "#292826"
            darkTheme -> "#3E3D3A"
            else -> "#E5E1D6"
        }
        val accent = if (darkTheme) "#D97757" else "#B85635"
        val tblHead = when {
            isAmoled -> "#121210"
            darkTheme -> "#2F2E2B"
            else -> "#F4F2EC"
        }
        val tblStripe = when {
            isAmoled -> "#0C0C0B"
            darkTheme -> "#2B2A27"
            else -> "#FBF9F4"
        }
        val noticeBg = when {
            isAmoled -> "#241610"
            darkTheme -> "#36251C"
            else -> "#FDF3EC"
        }
        val noticeBorder = if (darkTheme) "#D97757" else "#C86A47"
        val noticeText = if (darkTheme) "#F5C2AC" else "#8C3B1F"
        return """
:root {
  --bg: $bg;
  --surface: $surface;
  --text: $text;
  --muted: $muted;
  --border: $border;
  --accent: $accent;
  --tbl-head: $tblHead;
  --tbl-stripe: $tblStripe;
  --notice-bg: $noticeBg;
  --notice-border: $noticeBorder;
  --notice-text: $noticeText;
}
* { box-sizing: border-box; }
html, body {
  margin: 0;
  padding: 0;
  background: var(--bg);
  color: var(--text);
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "Noto Sans CJK SC", sans-serif;
  font-size: 15px;
  line-height: 1.72;
  -webkit-text-size-adjust: 100%;
  word-wrap: break-word;
}
h1, h2, h3 {
  font-family: Georgia, "Noto Serif CJK SC", "Songti SC", "STSong", serif;
  letter-spacing: -0.01em;
}
img { max-width: 100%; height: auto; border-radius: 6px; }
a { color: var(--accent); text-decoration: underline; text-underline-offset: 2px; }
.table-wrap {
  width: 100%;
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
  margin: 12px 0;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--surface);
}
table {
  border-collapse: collapse;
  width: 100%;
  min-width: 100%;
  font-size: 13.5px;
}
th, td {
  border: 1px solid var(--border);
  padding: 7px 10px;
  text-align: left;
  vertical-align: top;
}
th {
  background: var(--tbl-head);
  font-weight: 600;
}
.truncation-notice {
  margin: 14px 0;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--notice-bg);
  border: 1px solid var(--notice-border);
  color: var(--notice-text);
  font-size: 13px;
  font-weight: 500;
}
""".trimIndent()
    }
}
