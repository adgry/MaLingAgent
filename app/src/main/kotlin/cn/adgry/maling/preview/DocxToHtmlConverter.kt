package cn.adgry.maling.preview

import org.w3c.dom.Element
import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * 纯 Kotlin `.docx` → 静态响应式 HTML 转换器（零 JS，内置防 XXE / Zip 炸弹 / XSS 防护）。
 */
object DocxToHtmlConverter {

    private const val MAX_BODY_BLOCKS = 10_000
    private const val MAX_TEXTBOX_DEPTH = 4

    private val HIGHLIGHT_COLORS = mapOf(
        "yellow" to "#FEF08A",
        "green" to "#BBF7D0",
        "cyan" to "#A5F3FC",
        "magenta" to "#F5D0FE",
        "blue" to "#BFDBFE",
        "red" to "#FECACA",
        "darkblue" to "#1E3A8A",
        "darkcyan" to "#155E75",
        "darkgreen" to "#14532D",
        "darkmagenta" to "#701A75",
        "darkred" to "#7F1D1D",
        "darkyellow" to "#713F12",
        "lightgray" to "#E2E8F0",
        "darkgray" to "#475569",
    )

    internal fun contrastTextForHex(hexColor: String): String {
        val clean = hexColor.removePrefix("#")
        if (clean.length != 6) return "#0F172A"
        val r = clean.substring(0, 2).toIntOrNull(16) ?: return "#0F172A"
        val g = clean.substring(2, 4).toIntOrNull(16) ?: return "#0F172A"
        val b = clean.substring(4, 6).toIntOrNull(16) ?: return "#0F172A"
        val lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
        return if (lum < 0.45) "#FFFFFF" else "#0F172A"
    }

    private val HEADING_STYLE_REGEX = Regex("^(?:heading|标题)\\s*([1-6])$", RegexOption.IGNORE_CASE)

    private data class ListLevelInfo(val ordered: Boolean)
    private data class StyleInfo(val headingLevel: Int? = null, val isSubtitle: Boolean = false)
    private data class ActiveList(val tag: String, val ilvl: Int)

    private enum class VMergeState { NONE, RESTART, CONTINUE }

    private data class DocxCellModel(
        val startCol: Int,
        val colSpan: Int,
        val vMerge: VMergeState,
        var rowSpan: Int = 1,
        var skipped: Boolean = false,
        val isHeader: Boolean = false,
        val bgColor: String? = null,
        val innerHtml: String,
    )

    private class DocxContext(
        val zip: ZipFile,
        val rels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        val styles: Map<String, StyleInfo>,
        val numbering: Map<Pair<String, Int>, ListLevelInfo>,
        val imageBudget: OfficeXmlUtils.ImageBudget,
        val darkTheme: Boolean,
    ) {
        var paragraphCount: Int = 0
        var tableCount: Int = 0
        var blockCount: Int = 0
        var textBoxDepth: Int = 0
        var contentTruncated: Boolean = false
    }

    /**
     * 将 `.docx` 文件转换为自包含静态 HTML。
     */
    fun convert(file: File, darkTheme: Boolean = false, amoled: Boolean = false): Result<ConvertedHtml> = runCatching {
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("无法打开 Word 文档：文件不存在")
        }

        ZipFile(file).use { zip ->
            val docBytes = when (val read = OfficeXmlUtils.readEntryWithStatus(zip, "word/document.xml")) {
                is OfficeXmlUtils.EntryReadResult.Found -> read.bytes
                OfficeXmlUtils.EntryReadResult.NotFound ->
                    throw IllegalArgumentException("无法解析 Word 文档：缺少 word/document.xml")
                OfficeXmlUtils.EntryReadResult.TooLarge ->
                    throw IllegalArgumentException("Word 文档正文超出 12 MB 安全上限，已中止预览")
                OfficeXmlUtils.EntryReadResult.InvalidPath ->
                    throw IllegalArgumentException("无法解析 Word 文档：路径无效")
            }

            val doc = OfficeXmlUtils.parseXml(docBytes)
            val rels = OfficeXmlUtils.parseRelationships(zip, "word/_rels/document.xml.rels", "word")
            val styles = parseStyles(zip)
            val numbering = parseNumbering(zip)
            val imageBudget = OfficeXmlUtils.ImageBudget()

            val ctx = DocxContext(
                zip = zip,
                rels = rels,
                styles = styles,
                numbering = numbering,
                imageBudget = imageBudget,
                darkTheme = darkTheme,
            )

            val body = OfficeXmlUtils.firstChildByLocalName(doc.documentElement, "body")
                ?: throw IllegalArgumentException("无法解析 Word 文档：缺少 w:body 节点")

            val bodyHtml = StringBuilder(4096)
            bodyHtml.append("<article class=\"docx-root\">\n")
            renderBlockContainer(body, ctx, bodyHtml)

            val truncated = ctx.contentTruncated || imageBudget.limitExceeded
            if (truncated) {
                val reasons = buildList {
                    if (ctx.contentTruncated) add("正文段落数超出安全上限（$MAX_BODY_BLOCKS）")
                    if (imageBudget.limitExceeded) add("部分内嵌图片超出 4 MB/24 MB 体积上限")
                }.joinToString("，")
                bodyHtml.append(OfficeXmlUtils.truncationBannerHtml("文档内容已安全截断：$reasons"))
            }
            bodyHtml.append("</article>\n")

            val fullHtml = OfficeXmlUtils.wrapHtmlDocument(
                title = file.name,
                darkTheme = darkTheme,
                extraCss = docxCss(),
                bodyHtml = bodyHtml.toString(),
                amoled = amoled,
            )

            val summary = "${ctx.paragraphCount} 段 · ${ctx.tableCount} 个表格 · ${imageBudget.loadedCount} 张图片"
            ConvertedHtml(html = fullHtml, truncated = truncated, summary = summary)
        }
    }.recoverCatching { err ->
        val message = when (err) {
            is ZipException -> "无法解析 Word 文档：ZIP 文件已损坏或格式无效"
            is IllegalArgumentException -> err.message ?: "无法解析 Word 文档"
            else -> "无法解析 Word 文档：${err.message ?: "未知错误"}"
        }
        throw IllegalArgumentException(message, err)
    }

    private fun renderBlockContainer(container: Element, ctx: DocxContext, out: StringBuilder) {
        val listStack = mutableListOf<ActiveList>()

        fun closeLists(targetIlvl: Int = -1, keepIfTagMatches: String? = null) {
            while (listStack.isNotEmpty()) {
                val top = listStack.last()
                val shouldPop = when {
                    targetIlvl < 0 -> true
                    top.ilvl > targetIlvl -> true
                    top.ilvl == targetIlvl && keepIfTagMatches != null && top.tag != keepIfTagMatches -> true
                    else -> false
                }
                if (!shouldPop) break
                out.append("</").append(top.tag).append(">\n")
                listStack.removeAt(listStack.lastIndex)
            }
        }

        for (child in OfficeXmlUtils.effectiveChildElements(container)) {
            if (ctx.blockCount >= MAX_BODY_BLOCKS || ctx.contentTruncated) {
                ctx.contentTruncated = true
                break
            }
            when (OfficeXmlUtils.localNameOf(child)) {
                "p" -> {
                    ctx.blockCount++
                    ctx.paragraphCount++
                    val pPr = OfficeXmlUtils.firstChildByLocalName(child, "pPr")
                    val numInfo = extractListInfo(pPr, ctx.numbering)
                    if (numInfo != null) {
                        val (tag, ilvl) = numInfo
                        closeLists(targetIlvl = ilvl, keepIfTagMatches = tag)
                        if (listStack.isEmpty() || listStack.last().ilvl < ilvl) {
                            out.append("<").append(tag).append(">\n")
                            listStack.add(ActiveList(tag, ilvl))
                        }
                        val styleAttr = buildParagraphStyleAttr(pPr)
                        val inner = renderParagraphInlines(child, ctx).ifEmpty { "&nbsp;" }
                        out.append("<li").append(styleAttr).append(">").append(inner).append("</li>\n")
                    } else {
                        closeLists()
                        renderStandaloneParagraph(child, pPr, ctx, out)
                    }
                }
                "tbl" -> {
                    ctx.blockCount++
                    ctx.tableCount++
                    closeLists()
                    renderTable(child, ctx, out)
                }
                "sdt" -> {
                    val sdtContent = OfficeXmlUtils.firstChildByLocalName(child, "sdtContent")
                    if (sdtContent != null) {
                        closeLists()
                        renderBlockContainer(sdtContent, ctx, out)
                    }
                }
            }
        }
        closeLists()
    }

    private fun renderStandaloneParagraph(
        p: Element,
        pPr: Element?,
        ctx: DocxContext,
        out: StringBuilder,
    ) {
        val inner = renderParagraphInlines(p, ctx)
        val styleAttr = buildParagraphStyleAttr(pPr)
        val heading = resolveHeadingTag(pPr, ctx.styles)
        when {
            heading == "subtitle" -> {
                out.append("<p class=\"doc-subtitle\"").append(styleAttr).append(">")
                    .append(inner.ifEmpty { "&nbsp;" }).append("</p>\n")
            }
            heading != null -> {
                out.append("<").append(heading).append(styleAttr).append(">")
                    .append(inner.ifEmpty { "&nbsp;" }).append("</").append(heading).append(">\n")
            }
            inner.isEmpty() -> out.append("<p class=\"empty-p\">&nbsp;</p>\n")
            else -> out.append("<p").append(styleAttr).append(">").append(inner).append("</p>\n")
        }
    }

    private fun renderParagraphInlines(p: Element, ctx: DocxContext): String {
        val sb = StringBuilder()
        for (child in OfficeXmlUtils.effectiveChildElements(p)) {
            when (OfficeXmlUtils.localNameOf(child)) {
                "r" -> renderRun(child, ctx, sb)
                "hyperlink" -> renderHyperlink(child, ctx, sb)
                "ins" -> {
                    for (nested in OfficeXmlUtils.effectiveChildElements(child)) {
                        if (OfficeXmlUtils.localNameOf(nested) == "r") renderRun(nested, ctx, sb)
                    }
                }
                "smartTag", "fldSimple" -> {
                    for (nested in OfficeXmlUtils.effectiveChildElements(child)) {
                        if (OfficeXmlUtils.localNameOf(nested) == "r") renderRun(nested, ctx, sb)
                    }
                }
                "sdt" -> {
                    val content = OfficeXmlUtils.firstChildByLocalName(child, "sdtContent")
                    if (content != null) {
                        for (nested in OfficeXmlUtils.effectiveChildElements(content)) {
                            if (OfficeXmlUtils.localNameOf(nested) == "r") renderRun(nested, ctx, sb)
                        }
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun renderHyperlink(link: Element, ctx: DocxContext, out: StringBuilder) {
        val rId = OfficeXmlUtils.attr(link, "id", "r")
        val rel = if (rId != null) ctx.rels[rId] else null
        val safeUrl = rel?.takeIf { it.isExternal }?.resolvedZipPath?.let { raw ->
            val lower = raw.trim().lowercase()
            if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")) raw.trim() else null
        }

        val inner = StringBuilder()
        for (child in OfficeXmlUtils.effectiveChildElements(link)) {
            if (OfficeXmlUtils.localNameOf(child) == "r") renderRun(child, ctx, inner)
        }
        if (safeUrl != null) {
            out.append("<a href=\"").append(OfficeXmlUtils.escapeHtml(safeUrl)).append("\">")
                .append(inner).append("</a>")
        } else {
            out.append(inner)
        }
    }

    private fun renderRun(r: Element, ctx: DocxContext, out: StringBuilder) {
        val rPr = OfficeXmlUtils.firstChildByLocalName(r, "rPr")
        val content = StringBuilder()

        for (child in OfficeXmlUtils.effectiveChildElements(r)) {
            when (OfficeXmlUtils.localNameOf(child)) {
                "t", "delText" -> content.append(OfficeXmlUtils.escapeHtml(child.textContent.orEmpty()))
                "br" -> {
                    val brType = OfficeXmlUtils.attr(child, "type", "w")
                    if (brType == "page") {
                        content.append("<hr class=\"page-break\"/>")
                    } else {
                        content.append("<br/>")
                    }
                }
                "cr" -> content.append("<br/>")
                "tab" -> content.append("&emsp;")
                "drawing", "pict", "txbx", "txbxContent" -> renderDrawingOrPicture(child, ctx, content)
            }
        }
        if (content.isEmpty()) return

        var wrapped = content.toString()
        if (rPr != null) {
            if (isOnFlag(OfficeXmlUtils.firstChildByLocalName(rPr, "b"))) {
                wrapped = "<strong>$wrapped</strong>"
            }
            if (isOnFlag(OfficeXmlUtils.firstChildByLocalName(rPr, "i"))) {
                wrapped = "<em>$wrapped</em>"
            }
            val uEl = OfficeXmlUtils.firstChildByLocalName(rPr, "u")
            if (uEl != null) {
                val uVal = OfficeXmlUtils.attr(uEl, "val", "w")?.lowercase()
                if (uVal != "none" && uVal != "0" && uVal != "false") {
                    wrapped = "<u>$wrapped</u>"
                }
            }
            val strikeEl = OfficeXmlUtils.firstChildByLocalName(rPr, "strike")
                ?: OfficeXmlUtils.firstChildByLocalName(rPr, "dstrike")
            if (isOnFlag(strikeEl)) {
                wrapped = "<s>$wrapped</s>"
            }
            val vert = OfficeXmlUtils.firstChildByLocalName(rPr, "vertAlign")
                ?.let { OfficeXmlUtils.attr(it, "val", "w")?.lowercase() }
            when (vert) {
                "superscript" -> wrapped = "<sup>$wrapped</sup>"
                "subscript" -> wrapped = "<sub>$wrapped</sub>"
            }

            val styles = mutableListOf<String>()
            val colorRaw = OfficeXmlUtils.firstChildByLocalName(rPr, "color")
                ?.let { OfficeXmlUtils.attr(it, "val", "w") }
            OfficeXmlUtils.sanitizeHexColor(colorRaw, ctx.darkTheme)?.let {
                styles.add("color:$it")
            }

            val hlRaw = OfficeXmlUtils.firstChildByLocalName(rPr, "highlight")
                ?.let { OfficeXmlUtils.attr(it, "val", "w")?.lowercase() }
            HIGHLIGHT_COLORS[hlRaw]?.let { bg ->
                styles.add("background-color:$bg;padding:0 2px;border-radius:2px")
                styles.add("color:${contrastTextForHex(bg)}")
            }

            val szRaw = OfficeXmlUtils.firstChildByLocalName(rPr, "sz")
                ?.let { OfficeXmlUtils.attr(it, "val", "w")?.toIntOrNull() }
            if (szRaw != null && szRaw > 0) {
                val pt = (szRaw / 2.0).coerceIn(8.0, 72.0)
                val ptFormatted = if (pt % 1.0 == 0.0) "${pt.toInt()}pt" else "${pt}pt"
                styles.add("font-size:$ptFormatted")
            }

            if (styles.isNotEmpty()) {
                wrapped = "<span style=\"${styles.joinToString(";")}\">$wrapped</span>"
            }
        }
        out.append(wrapped)
    }

    private fun renderDrawingOrPicture(node: Element, ctx: DocxContext, out: StringBuilder) {
        val alt = OfficeXmlUtils.descendantsByLocalName(node, "docPr").firstOrNull()?.let { docPr ->
            OfficeXmlUtils.attr(docPr, "descr")?.takeIf { it.isNotBlank() }
                ?: OfficeXmlUtils.attr(docPr, "title")?.takeIf { it.isNotBlank() }
        } ?: "嵌入图片"

        val blips = OfficeXmlUtils.descendantsByLocalName(node, "blip")
        val imageDatas = OfficeXmlUtils.descendantsByLocalName(node, "imagedata")

        val rIds = buildList {
            for (blip in blips) {
                OfficeXmlUtils.attr(blip, "embed", "r")?.let(::add)
            }
            for (imgData in imageDatas) {
                OfficeXmlUtils.attr(imgData, "id", "r")?.let(::add)
            }
        }

        for (rId in rIds.distinct()) {
            val rel = ctx.rels[rId] ?: continue
            if (rel.isExternal) continue
            val path = rel.resolvedZipPath ?: continue
            val dataUri = ctx.imageBudget.loadDataUri(ctx.zip, path)
            if (dataUri != null) {
                out.append("<img class=\"doc-img\" src=\"").append(dataUri)
                    .append("\" alt=\"").append(OfficeXmlUtils.escapeHtml(alt)).append("\"/>")
            }
        }

        // 递归渲染 DrawingML / VML 文本框内容（兼容简历、封面与 WPS 批注框），走 effectiveChildElements 避免 mc:Choice+Fallback 重复渲染
        if (ctx.textBoxDepth < MAX_TEXTBOX_DEPTH && ctx.blockCount < MAX_BODY_BLOCKS && !ctx.contentTruncated) {
            val textBoxes = collectEffectiveTextBoxes(node)
            for (txbx in textBoxes) {
                if (ctx.blockCount >= MAX_BODY_BLOCKS || ctx.contentTruncated) {
                    ctx.contentTruncated = true
                    break
                }
                ctx.textBoxDepth++
                try {
                    val tbHtml = StringBuilder()
                    renderBlockContainer(txbx, ctx, tbHtml)
                    if (tbHtml.isNotBlank()) {
                        out.append("<div class=\"doc-textbox\">").append(tbHtml).append("</div>")
                    }
                } finally {
                    ctx.textBoxDepth--
                }
            }
        }
    }

    private fun collectEffectiveTextBoxes(root: Element): List<Element> {
        if (OfficeXmlUtils.localNameOf(root) == "txbxContent") {
            return listOf(root)
        }
        val out = mutableListOf<Element>()
        fun walk(el: Element) {
            for (child in OfficeXmlUtils.effectiveChildElements(el)) {
                if (OfficeXmlUtils.localNameOf(child) == "txbxContent") {
                    out.add(child)
                } else {
                    walk(child)
                }
            }
        }
        walk(root)
        return out
    }

    private fun renderTable(tbl: Element, ctx: DocxContext, out: StringBuilder) {
        val rows = mutableListOf<List<DocxCellModel>>()
        val activeMergeByCol = mutableMapOf<Int, DocxCellModel>()

        for (tr in OfficeXmlUtils.effectiveChildElements(tbl)) {
            if (OfficeXmlUtils.localNameOf(tr) != "tr") continue
            if (ctx.blockCount >= MAX_BODY_BLOCKS || ctx.contentTruncated) {
                ctx.contentTruncated = true
                break
            }
            ctx.blockCount++

            val trPr = OfficeXmlUtils.firstChildByLocalName(tr, "trPr")
            val isHeaderRow = trPr != null && OfficeXmlUtils.firstChildByLocalName(trPr, "tblHeader") != null

            val rowCells = mutableListOf<DocxCellModel>()
            var colCursor = 0
            var rowTruncated = false

            for (tc in OfficeXmlUtils.effectiveChildElements(tr)) {
                if (OfficeXmlUtils.localNameOf(tc) != "tc") continue
                if (ctx.blockCount >= MAX_BODY_BLOCKS || ctx.contentTruncated) {
                    ctx.contentTruncated = true
                    rowTruncated = true
                    break
                }
                ctx.blockCount++

                val tcPr = OfficeXmlUtils.firstChildByLocalName(tc, "tcPr")
                val gridSpan = tcPr?.let { OfficeXmlUtils.firstChildByLocalName(it, "gridSpan") }
                    ?.let { OfficeXmlUtils.attr(it, "val", "w")?.toIntOrNull() }
                    ?.coerceIn(1, OfficeXmlUtils.MAX_SPREADSHEET_COLS) ?: 1

                val vMergeEl = tcPr?.let { OfficeXmlUtils.firstChildByLocalName(it, "vMerge") }
                val vMerge = when {
                    vMergeEl == null -> VMergeState.NONE
                    OfficeXmlUtils.attr(vMergeEl, "val", "w").equals("restart", ignoreCase = true) -> VMergeState.RESTART
                    else -> VMergeState.CONTINUE
                }

                // 暗色主题跳过文档自定义单元格浅底色，确保与深色表格前景文字保持高对比度
                val fillRaw = tcPr?.let { OfficeXmlUtils.firstChildByLocalName(it, "shd") }
                    ?.let { OfficeXmlUtils.attr(it, "fill", "w") }
                val bgColor = if (ctx.darkTheme) null else OfficeXmlUtils.sanitizeHexColor(fillRaw, darkTheme = false)

                val cellHtml = StringBuilder()
                renderBlockContainer(tc, ctx, cellHtml)
                if (ctx.contentTruncated) {
                    rowTruncated = true
                    break
                }

                rowCells.add(
                    DocxCellModel(
                        startCol = colCursor,
                        colSpan = gridSpan,
                        vMerge = vMerge,
                        isHeader = isHeaderRow,
                        bgColor = bgColor,
                        innerHtml = cellHtml.toString().ifBlank { "&nbsp;" },
                    ),
                )
                colCursor += gridSpan
            }

            if (rowTruncated) {
                ctx.contentTruncated = true
                break
            }
            if (rowCells.isEmpty()) continue

            for (model in rowCells) {
                val endCol = model.startCol + model.colSpan
                when (model.vMerge) {
                    VMergeState.RESTART -> {
                        for (c in model.startCol until endCol) {
                            activeMergeByCol[c] = model
                        }
                    }
                    VMergeState.CONTINUE -> {
                        val owner = activeMergeByCol[model.startCol]
                        if (owner != null && owner.startCol == model.startCol && owner.colSpan == model.colSpan) {
                            owner.rowSpan++
                            model.skipped = true
                        } else {
                            for (c in model.startCol until endCol) {
                                activeMergeByCol.remove(c)
                            }
                        }
                    }
                    VMergeState.NONE -> {
                        for (c in model.startCol until endCol) {
                            activeMergeByCol.remove(c)
                        }
                    }
                }
            }
            rows.add(rowCells)
        }

        if (rows.isEmpty()) return
        out.append("<div class=\"table-wrap\"><table>\n")
        for (row in rows) {
            out.append("<tr>")
            for (cell in row) {
                if (cell.skipped) continue
                val tag = if (cell.isHeader) "th" else "td"
                out.append("<").append(tag)
                if (cell.colSpan > 1) out.append(" colspan=\"").append(cell.colSpan).append("\"")
                if (cell.rowSpan > 1) out.append(" rowspan=\"").append(cell.rowSpan).append("\"")
                if (cell.bgColor != null) out.append(" style=\"background-color:").append(cell.bgColor).append("\"")
                out.append(">").append(cell.innerHtml).append("</").append(tag).append(">")
            }
            out.append("</tr>\n")
        }
        out.append("</table></div>\n")
    }

    private fun parseStyles(zip: ZipFile): Map<String, StyleInfo> {
        val bytes = OfficeXmlUtils.safeReadEntryBytes(zip, "word/styles.xml") ?: return emptyMap()
        val doc = runCatching { OfficeXmlUtils.parseXml(bytes) }.getOrNull() ?: return emptyMap()
        val map = mutableMapOf<String, StyleInfo>()
        for (styleEl in OfficeXmlUtils.childElementsByLocalName(doc.documentElement, "style")) {
            val styleId = OfficeXmlUtils.attr(styleEl, "styleId", "w") ?: continue
            val nameVal = OfficeXmlUtils.firstChildByLocalName(styleEl, "name")
                ?.let { OfficeXmlUtils.attr(it, "val", "w") }
            val outlineLvl = OfficeXmlUtils.firstChildByLocalName(styleEl, "pPr")
                ?.let { OfficeXmlUtils.firstChildByLocalName(it, "outlineLvl") }
                ?.let { OfficeXmlUtils.attr(it, "val", "w")?.toIntOrNull() }
                ?.takeIf { it in 0..5 }

            val isTitle = nameVal.equals("Title", ignoreCase = true) || styleId.equals("Title", ignoreCase = true)
            val headingLevel = if (isTitle) {
                1
            } else {
                parseHeadingLevel(nameVal) ?: parseHeadingLevel(styleId) ?: outlineLvl?.plus(1)
            }
            val isSubtitle = nameVal.equals("Subtitle", ignoreCase = true) || styleId.equals("Subtitle", ignoreCase = true)
            if (headingLevel != null || isSubtitle) {
                map[styleId] = StyleInfo(headingLevel = headingLevel, isSubtitle = isSubtitle)
            }
        }
        return map
    }

    private fun parseNumbering(zip: ZipFile): Map<Pair<String, Int>, ListLevelInfo> {
        val bytes = OfficeXmlUtils.safeReadEntryBytes(zip, "word/numbering.xml") ?: return emptyMap()
        val doc = runCatching { OfficeXmlUtils.parseXml(bytes) }.getOrNull() ?: return emptyMap()

        val abstractLevels = mutableMapOf<String, MutableMap<Int, ListLevelInfo>>()
        for (abs in OfficeXmlUtils.childElementsByLocalName(doc.documentElement, "abstractNum")) {
            val absId = OfficeXmlUtils.attr(abs, "abstractNumId", "w") ?: continue
            val lvlMap = mutableMapOf<Int, ListLevelInfo>()
            for (lvl in OfficeXmlUtils.childElementsByLocalName(abs, "lvl")) {
                val ilvl = OfficeXmlUtils.attr(lvl, "ilvl", "w")?.toIntOrNull() ?: 0
                val fmt = OfficeXmlUtils.firstChildByLocalName(lvl, "numFmt")
                    ?.let { OfficeXmlUtils.attr(it, "val", "w")?.lowercase() } ?: "bullet"
                val ordered = fmt != "bullet" && fmt != "none"
                lvlMap[ilvl] = ListLevelInfo(ordered = ordered)
            }
            abstractLevels[absId] = lvlMap
        }

        val result = mutableMapOf<Pair<String, Int>, ListLevelInfo>()
        for (num in OfficeXmlUtils.childElementsByLocalName(doc.documentElement, "num")) {
            val numId = OfficeXmlUtils.attr(num, "numId", "w") ?: continue
            val absId = OfficeXmlUtils.firstChildByLocalName(num, "abstractNumId")
                ?.let { OfficeXmlUtils.attr(it, "val", "w") } ?: continue
            abstractLevels[absId]?.forEach { (ilvl, info) ->
                result[numId to ilvl] = info
            }
        }
        return result
    }

    private fun extractListInfo(pPr: Element?, numbering: Map<Pair<String, Int>, ListLevelInfo>): Pair<String, Int>? {
        val numPr = pPr?.let { OfficeXmlUtils.firstChildByLocalName(it, "numPr") } ?: return null
        val numId = OfficeXmlUtils.firstChildByLocalName(numPr, "numId")
            ?.let { OfficeXmlUtils.attr(it, "val", "w") } ?: return null
        if (numId == "0") return null
        val ilvl = OfficeXmlUtils.firstChildByLocalName(numPr, "ilvl")
            ?.let { OfficeXmlUtils.attr(it, "val", "w")?.toIntOrNull() }
            ?.coerceIn(0, 6) ?: 0
        val ordered = numbering[numId to ilvl]?.ordered == true
        return (if (ordered) "ol" else "ul") to ilvl
    }

    private fun resolveHeadingTag(pPr: Element?, styles: Map<String, StyleInfo>): String? {
        if (pPr == null) return null
        val styleId = OfficeXmlUtils.firstChildByLocalName(pPr, "pStyle")
            ?.let { OfficeXmlUtils.attr(it, "val", "w") }
        if (styleId != null) {
            if (styleId.equals("Title", ignoreCase = true)) return "h1"
            if (styleId.equals("Subtitle", ignoreCase = true)) return "subtitle"
            parseHeadingLevel(styleId)?.let { return "h$it" }
            styles[styleId]?.let { info ->
                if (info.isSubtitle) return "subtitle"
                if (info.headingLevel != null) return "h${info.headingLevel}"
            }
        }
        val outlineLvl = OfficeXmlUtils.firstChildByLocalName(pPr, "outlineLvl")
            ?.let { OfficeXmlUtils.attr(it, "val", "w")?.toIntOrNull() }
            ?.takeIf { it in 0..5 }
        return outlineLvl?.let { "h${it + 1}" }
    }

    private fun parseHeadingLevel(raw: String?): Int? {
        val trimmed = raw?.trim() ?: return null
        return HEADING_STYLE_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun buildParagraphStyleAttr(pPr: Element?): String {
        val jcRaw = pPr?.let { OfficeXmlUtils.firstChildByLocalName(it, "jc") }
            ?.let { OfficeXmlUtils.attr(it, "val", "w") }
        val align = OfficeXmlUtils.sanitizeAlign(jcRaw) ?: return ""
        return " style=\"text-align:$align\""
    }

    private fun isOnFlag(el: Element?): Boolean {
        if (el == null) return false
        val value = OfficeXmlUtils.attr(el, "val", "w")?.lowercase()
        return value == null || (value != "0" && value != "false" && value != "off")
    }

    private fun docxCss(): String = """
.docx-root {
  max-width: 820px;
  margin: 0 auto;
  padding: 16px 16px 36px;
}
.docx-root h1 { font-size: 1.55em; margin: 0.7em 0 0.4em; line-height: 1.3; }
.docx-root h2 { font-size: 1.32em; margin: 0.7em 0 0.35em; line-height: 1.35; }
.docx-root h3 { font-size: 1.16em; margin: 0.65em 0 0.3em; line-height: 1.35; }
.docx-root h4, .docx-root h5, .docx-root h6 { font-size: 1.04em; margin: 0.55em 0 0.25em; }
.docx-root p { margin: 0.45em 0; }
.docx-root p.empty-p { margin: 0.2em 0; line-height: 0.9; }
.docx-root .doc-subtitle { color: var(--muted); font-size: 1.05em; margin-bottom: 0.8em; }
.docx-root ul, .docx-root ol { margin: 0.45em 0; padding-left: 1.5em; }
.docx-root li { margin: 0.22em 0; }
.docx-root .doc-img { display: block; margin: 10px auto; max-width: 100%; }
.docx-root .doc-textbox {
  background: var(--surface);
  border: 1px solid var(--border);
  border-left: 3px solid var(--accent);
  border-radius: 8px;
  padding: 10px 12px;
  margin: 10px 0;
}
.docx-root hr.page-break { border: 0; border-top: 1px dashed var(--border); margin: 18px 0; }
.docx-root td p, .docx-root th p { margin: 0.15em 0; }
""".trimIndent()
}
