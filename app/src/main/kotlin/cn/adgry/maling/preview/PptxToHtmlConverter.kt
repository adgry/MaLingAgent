package cn.adgry.maling.preview

import org.w3c.dom.Element
import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * 纯 Kotlin `.pptx` → 卡片式逐页幻灯片静态 HTML 转换器（零 JS，含演讲者备注与纵横比还原）。
 */
object PptxToHtmlConverter {

    private data class SlideSizeRatio(val w: Long, val h: Long) {
        fun cssAspectRatio(): String {
            val g = gcd(w, h)
            return "${w / g} / ${h / g}"
        }
    }

    private data class DrawingCellModel(
        val colSpan: Int,
        val rowSpan: Int,
        val skipped: Boolean,
        val isHeader: Boolean,
        val textHtml: String,
    )

    /**
     * 将 `.pptx` 演示文稿转换为自包含卡片式静态 HTML。
     */
    fun convert(file: File, darkTheme: Boolean = false, amoled: Boolean = false): Result<ConvertedHtml> = runCatching {
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("无法打开演示文稿：文件不存在")
        }

        ZipFile(file).use { zip ->
            val presBytes = when (val read = OfficeXmlUtils.readEntryWithStatus(zip, "ppt/presentation.xml")) {
                is OfficeXmlUtils.EntryReadResult.Found -> read.bytes
                OfficeXmlUtils.EntryReadResult.NotFound ->
                    throw IllegalArgumentException("无法解析演示文稿：缺少 ppt/presentation.xml")
                OfficeXmlUtils.EntryReadResult.TooLarge ->
                    throw IllegalArgumentException("演示文稿目录超出 12 MB 安全上限，已中止预览")
                OfficeXmlUtils.EntryReadResult.InvalidPath ->
                    throw IllegalArgumentException("无法解析演示文稿：路径无效")
            }

            val presDoc = OfficeXmlUtils.parseXml(presBytes)
            val presRels = OfficeXmlUtils.parseRelationships(zip, "ppt/_rels/presentation.xml.rels", "ppt")
            val slideRatio = extractSlideAspectRatio(presDoc.documentElement)
            val allSlidePaths = extractOrderedSlidePaths(presDoc.documentElement, presRels)
            if (allSlidePaths.isEmpty()) {
                throw IllegalArgumentException("无法解析演示文稿：未找到任何幻灯片页面")
            }

            var truncated = allSlidePaths.size > OfficeXmlUtils.MAX_PPTX_SLIDES
            val slidePaths = allSlidePaths.take(OfficeXmlUtils.MAX_PPTX_SLIDES)
            val totalCount = slidePaths.size
            val imageBudget = OfficeXmlUtils.ImageBudget()

            val tocTitles = ArrayList<String>(totalCount)
            val cardsHtml = StringBuilder(4096)

            slidePaths.forEachIndexed { index, slidePath ->
                val slideRead = OfficeXmlUtils.readEntryWithStatus(zip, slidePath)
                when (slideRead) {
                    is OfficeXmlUtils.EntryReadResult.Found -> {
                        val slideDoc = OfficeXmlUtils.parseXml(slideRead.bytes)
                        val slideRels = loadSlideRels(zip, slidePath)
                        val title = extractSlideTitleForToc(slideDoc.documentElement, index)
                        tocTitles.add(title)
                        renderSlideCard(
                            index = index,
                            total = totalCount,
                            slideDoc = slideDoc.documentElement,
                            slideRels = slideRels,
                            zip = zip,
                            imageBudget = imageBudget,
                            aspectRatioCss = slideRatio.cssAspectRatio(),
                            darkTheme = darkTheme,
                            out = cardsHtml,
                        )
                    }
                    OfficeXmlUtils.EntryReadResult.TooLarge -> {
                        truncated = true
                        tocTitles.add("第 ${index + 1} 页")
                        renderFallbackSlideCard(index, totalCount, "本页 XML 超出 12 MB 安全上限，已跳过显示", slideRatio.cssAspectRatio(), cardsHtml)
                    }
                    OfficeXmlUtils.EntryReadResult.NotFound,
                    OfficeXmlUtils.EntryReadResult.InvalidPath -> {
                        tocTitles.add("第 ${index + 1} 页")
                        renderFallbackSlideCard(index, totalCount, "未能读取本页幻灯片内容", slideRatio.cssAspectRatio(), cardsHtml)
                    }
                }
            }

            val body = StringBuilder(cardsHtml.length + 1024)
            body.append("<div class=\"ppt-deck\">\n")
            if (tocTitles.isNotEmpty()) {
                body.append("<nav class=\"slide-toc\" aria-label=\"幻灯片目录\">\n")
                tocTitles.forEachIndexed { idx, label ->
                    body.append("<a class=\"slide-toc-pill\" href=\"#slide-${idx + 1}\">")
                        .append("${idx + 1} · ")
                        .append(OfficeXmlUtils.escapeHtml(label))
                        .append("</a>\n")
                }
                body.append("</nav>\n")
            }
            body.append(cardsHtml)

            if (imageBudget.limitExceeded) truncated = true
            if (truncated) {
                val reasons = buildList {
                    if (allSlidePaths.size > OfficeXmlUtils.MAX_PPTX_SLIDES) {
                        add("总页数超过 ${OfficeXmlUtils.MAX_PPTX_SLIDES} 页上限")
                    }
                    if (imageBudget.limitExceeded) {
                        add("部分内嵌图片超出 4 MB/24 MB 体积上限")
                    }
                }.joinToString("，")
                body.append(OfficeXmlUtils.truncationBannerHtml("演示文稿已安全截断：${reasons.ifBlank { "超出资源限制" }}"))
            }
            body.append("</div>\n")

            val html = OfficeXmlUtils.wrapHtmlDocument(
                title = file.name,
                darkTheme = darkTheme,
                extraCss = pptxCss(),
                bodyHtml = body.toString(),
                amoled = amoled,
            )
            val summary = "$totalCount 页幻灯片 · ${imageBudget.loadedCount} 张图片"
            ConvertedHtml(html = html, truncated = truncated, summary = summary)
        }
    }.recoverCatching { err ->
        val message = when (err) {
            is ZipException -> "无法解析演示文稿：ZIP 文件已损坏或格式无效"
            is IllegalArgumentException -> err.message ?: "无法解析演示文稿"
            else -> "无法解析演示文稿：${err.message ?: "未知错误"}"
        }
        throw IllegalArgumentException(message, err)
    }

    private fun extractSlideTitleForToc(slideRoot: Element, index: Int): String {
        val cSld = OfficeXmlUtils.firstChildByLocalName(slideRoot, "cSld")
        val spTree = cSld?.let { OfficeXmlUtils.firstChildByLocalName(it, "spTree") }
        var fallbackText: String? = null
        if (spTree != null) {
            for (sp in OfficeXmlUtils.descendantsByLocalName(spTree, "sp")) {
                val phType = OfficeXmlUtils.firstChildByLocalName(sp, "nvSpPr")
                    ?.let { OfficeXmlUtils.firstChildByLocalName(it, "nvPr") }
                    ?.let { OfficeXmlUtils.firstChildByLocalName(it, "ph") }
                    ?.let { OfficeXmlUtils.attr(it, "type")?.lowercase() }
                if (phType == "sldnum" || phType == "ftr" || phType == "dt") continue
                val txBody = OfficeXmlUtils.firstChildByLocalName(sp, "txBody") ?: continue
                val text = OfficeXmlUtils.descendantsByLocalName(txBody, "t")
                    .joinToString("") { it.textContent.orEmpty() }
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (text.isEmpty()) continue
                if (phType == "title" || phType == "ctrtitle") {
                    return clampTocLabel(text)
                }
                if (fallbackText == null) fallbackText = text
            }
        }
        return clampTocLabel(fallbackText ?: "第 ${index + 1} 页")
    }

    private fun clampTocLabel(raw: String, maxChars: Int = 18): String {
        if (raw.length <= maxChars) return raw
        return raw.take(maxChars - 1) + "…"
    }

    private fun extractSlideAspectRatio(presRoot: Element): SlideSizeRatio {
        val sldSz = OfficeXmlUtils.firstChildByLocalName(presRoot, "sldSz")
        val cx = sldSz?.let { OfficeXmlUtils.attr(it, "cx")?.toLongOrNull() }?.takeIf { it > 0L }
        val cy = sldSz?.let { OfficeXmlUtils.attr(it, "cy")?.toLongOrNull() }?.takeIf { it > 0L }
        return if (cx != null && cy != null) SlideSizeRatio(cx, cy) else SlideSizeRatio(16L, 9L)
    }

    private fun extractOrderedSlidePaths(
        presRoot: Element,
        presRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
    ): List<String> {
        val sldIdLst = OfficeXmlUtils.firstChildByLocalName(presRoot, "sldIdLst") ?: return emptyList()
        val paths = mutableListOf<String>()
        for (sldId in OfficeXmlUtils.childElementsByLocalName(sldIdLst, "sldId")) {
            val rId = OfficeXmlUtils.attr(sldId, "id", "r") ?: continue
            val rel = presRels[rId] ?: continue
            if (rel.isExternal) continue
            rel.resolvedZipPath?.let { paths.add(it) }
        }
        return paths
    }

    private fun loadSlideRels(zip: ZipFile, slidePath: String): Map<String, OfficeXmlUtils.RelationshipInfo> {
        val slash = slidePath.lastIndexOf('/')
        val dir = if (slash >= 0) slidePath.substring(0, slash) else ""
        val fileName = if (slash >= 0) slidePath.substring(slash + 1) else slidePath
        val relsPath = if (dir.isEmpty()) "_rels/$fileName.rels" else "$dir/_rels/$fileName.rels"
        return OfficeXmlUtils.parseRelationships(zip, relsPath, dir)
    }

    private fun renderSlideCard(
        index: Int,
        total: Int,
        slideDoc: Element,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        zip: ZipFile,
        imageBudget: OfficeXmlUtils.ImageBudget,
        aspectRatioCss: String,
        darkTheme: Boolean,
        out: StringBuilder,
    ) {
        val stageHtml = StringBuilder()
        val cSld = OfficeXmlUtils.firstChildByLocalName(slideDoc, "cSld")
        val spTree = cSld?.let { OfficeXmlUtils.firstChildByLocalName(it, "spTree") }
        if (spTree != null) {
            renderShapeTree(spTree, slideRels, zip, imageBudget, darkTheme, stageHtml)
        }

        val notesParagraphs = extractSpeakerNotes(zip, slideRels)

        out.append("<section id=\"slide-${index + 1}\" class=\"slide-card\">\n")
        out.append("<div class=\"slide-header\"><span class=\"slide-num\">${index + 1} / $total</span></div>\n")
        out.append("<div class=\"slide-stage\" style=\"aspect-ratio: $aspectRatioCss;\">\n")
        if (stageHtml.isEmpty()) {
            out.append("<p class=\"slide-empty\">（空白幻灯片）</p>\n")
        } else {
            out.append(stageHtml)
        }
        out.append("</div>\n")
        if (notesParagraphs.isNotEmpty()) {
            out.append("<details class=\"slide-notes\"><summary>演讲者备注</summary><div class=\"notes-body\">")
            for (note in notesParagraphs) {
                out.append("<p>").append(OfficeXmlUtils.escapeHtml(note)).append("</p>")
            }
            out.append("</div></details>\n")
        }
        out.append("</section>\n")
    }

    private fun renderFallbackSlideCard(
        index: Int,
        total: Int,
        msg: String,
        aspectRatioCss: String,
        out: StringBuilder,
    ) {
        out.append("<section id=\"slide-${index + 1}\" class=\"slide-card\">\n")
        out.append("<div class=\"slide-header\"><span class=\"slide-num\">${index + 1} / $total</span></div>\n")
        out.append("<div class=\"slide-stage\" style=\"aspect-ratio: $aspectRatioCss;\"><p class=\"slide-empty\">")
            .append(OfficeXmlUtils.escapeHtml(msg))
            .append("</p></div>\n</section>\n")
    }

    private fun renderShapeTree(
        container: Element,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        zip: ZipFile,
        imageBudget: OfficeXmlUtils.ImageBudget,
        darkTheme: Boolean,
        out: StringBuilder,
    ) {
        for (child in OfficeXmlUtils.effectiveChildElements(container)) {
            when (OfficeXmlUtils.localNameOf(child)) {
                "sp" -> renderShape(child, slideRels, darkTheme, out)
                "pic" -> renderPicture(child, slideRels, zip, imageBudget, out)
                "graphicFrame" -> renderGraphicFrame(child, slideRels, darkTheme, out)
                "grpSp" -> renderShapeTree(child, slideRels, zip, imageBudget, darkTheme, out)
            }
        }
    }

    private fun renderShape(
        sp: Element,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        darkTheme: Boolean,
        out: StringBuilder,
    ) {
        val nvSpPr = OfficeXmlUtils.firstChildByLocalName(sp, "nvSpPr")
        val nvPr = nvSpPr?.let { OfficeXmlUtils.firstChildByLocalName(it, "nvPr") }
        val phType = nvPr?.let { OfficeXmlUtils.firstChildByLocalName(it, "ph") }
            ?.let { OfficeXmlUtils.attr(it, "type")?.lowercase() }

        if (phType == "sldnum" || phType == "ftr" || phType == "dt") return

        val txBody = OfficeXmlUtils.firstChildByLocalName(sp, "txBody") ?: return
        renderTextBody(txBody, phType, slideRels, darkTheme, out)
    }

    private fun renderTextBody(
        txBody: Element,
        phType: String?,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        darkTheme: Boolean,
        out: StringBuilder,
    ) {
        var openListTag: String? = null
        fun closeList() {
            if (openListTag != null) {
                out.append("</").append(openListTag).append(">\n")
                openListTag = null
            }
        }

        for (p in OfficeXmlUtils.childElementsByLocalName(txBody, "p")) {
            val pPr = OfficeXmlUtils.firstChildByLocalName(p, "pPr")
            val alignAttr = OfficeXmlUtils.sanitizeAlign(pPr?.let { OfficeXmlUtils.attr(it, "algn") })
                ?.let { " style=\"text-align:$it\"" } ?: ""
            val inlineHtml = renderDrawingParagraphInlines(p, slideRels, darkTheme)
            if (inlineHtml.isBlank()) continue

            val isTitle = phType == "title" || phType == "ctrtitle"
            val isSubTitle = phType == "subtitle"

            if (isTitle) {
                closeList()
                out.append("<h2 class=\"slide-title\"").append(alignAttr).append(">").append(inlineHtml).append("</h2>\n")
                continue
            }
            if (isSubTitle) {
                closeList()
                out.append("<p class=\"slide-subtitle\"").append(alignAttr).append(">").append(inlineHtml).append("</p>\n")
                continue
            }

            val listTag = detectBulletTag(pPr)
            if (listTag != null) {
                if (openListTag != listTag) {
                    closeList()
                    out.append("<").append(listTag).append(">\n")
                    openListTag = listTag
                }
                val lvl = pPr?.let { OfficeXmlUtils.attr(it, "lvl")?.toIntOrNull() }?.coerceIn(0, 6) ?: 0
                val indentStyle = if (lvl > 0) " style=\"margin-left:${lvl * 16}px\"" else ""
                out.append("<li").append(indentStyle).append(">").append(inlineHtml).append("</li>\n")
            } else {
                closeList()
                out.append("<p").append(alignAttr).append(">").append(inlineHtml).append("</p>\n")
            }
        }
        closeList()
    }

    private fun detectBulletTag(pPr: Element?): String? {
        if (pPr == null) return null
        if (OfficeXmlUtils.firstChildByLocalName(pPr, "buNone") != null) return null
        if (OfficeXmlUtils.firstChildByLocalName(pPr, "buAutoNum") != null) return "ol"
        if (OfficeXmlUtils.firstChildByLocalName(pPr, "buChar") != null) return "ul"
        val lvl = OfficeXmlUtils.attr(pPr, "lvl")?.toIntOrNull() ?: 0
        return if (lvl > 0) "ul" else null
    }

    private fun renderDrawingParagraphInlines(
        p: Element,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        darkTheme: Boolean,
    ): String {
        val sb = StringBuilder()
        for (child in OfficeXmlUtils.childElements(p)) {
            when (OfficeXmlUtils.localNameOf(child)) {
                "r", "fld" -> renderDrawingRun(child, slideRels, darkTheme, sb)
                "br" -> sb.append("<br/>")
            }
        }
        return sb.toString()
    }

    private fun isXmlTrue(raw: String?): Boolean =
        raw == "1" || raw.equals("true", ignoreCase = true)

    private fun renderDrawingRun(
        runEl: Element,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        darkTheme: Boolean,
        out: StringBuilder,
    ) {
        val tEl = OfficeXmlUtils.firstChildByLocalName(runEl, "t") ?: return
        val rawText = tEl.textContent.orEmpty()
        if (rawText.isEmpty()) return

        var wrapped = OfficeXmlUtils.escapeHtml(rawText)
        val rPr = OfficeXmlUtils.firstChildByLocalName(runEl, "rPr")
        if (rPr != null) {
            if (isXmlTrue(OfficeXmlUtils.attr(rPr, "b"))) wrapped = "<strong>$wrapped</strong>"
            if (isXmlTrue(OfficeXmlUtils.attr(rPr, "i"))) wrapped = "<em>$wrapped</em>"
            val uAttr = OfficeXmlUtils.attr(rPr, "u")?.lowercase()
            if (uAttr != null && uAttr != "none") wrapped = "<u>$wrapped</u>"
            val strikeAttr = OfficeXmlUtils.attr(rPr, "strike")?.lowercase()
            if (strikeAttr != null && strikeAttr != "nostrike") wrapped = "<s>$wrapped</s>"

            val colorHex = OfficeXmlUtils.firstChildByLocalName(rPr, "solidFill")
                ?.let { OfficeXmlUtils.firstChildByLocalName(it, "srgbClr") }
                ?.let { OfficeXmlUtils.attr(it, "val") }
                ?.let { OfficeXmlUtils.sanitizeHexColor(it, darkTheme) }
            if (colorHex != null) {
                wrapped = "<span style=\"color:$colorHex\">$wrapped</span>"
            }

            val hlinkRId = OfficeXmlUtils.firstChildByLocalName(rPr, "hlinkClick")
                ?.let { OfficeXmlUtils.attr(it, "id", "r") }
            val safeHref = hlinkRId?.let { slideRels[it] }
                ?.takeIf { it.isExternal }
                ?.resolvedZipPath
                ?.trim()
                ?.takeIf { raw ->
                    val lower = raw.lowercase()
                    lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")
                }
            if (safeHref != null) {
                wrapped = "<a href=\"${OfficeXmlUtils.escapeHtml(safeHref)}\">$wrapped</a>"
            }
        }
        out.append(wrapped)
    }

    private fun renderPicture(
        pic: Element,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        zip: ZipFile,
        imageBudget: OfficeXmlUtils.ImageBudget,
        out: StringBuilder,
    ) {
        val alt = OfficeXmlUtils.descendantsByLocalName(pic, "cNvPr").firstOrNull()?.let { cNvPr ->
            OfficeXmlUtils.attr(cNvPr, "descr")?.takeIf { it.isNotBlank() }
                ?: OfficeXmlUtils.attr(cNvPr, "name")?.takeIf { it.isNotBlank() }
        } ?: "幻灯片图片"

        for (blip in OfficeXmlUtils.descendantsByLocalName(pic, "blip")) {
            val rId = OfficeXmlUtils.attr(blip, "embed", "r") ?: continue
            val rel = slideRels[rId] ?: continue
            if (rel.isExternal) continue
            val path = rel.resolvedZipPath ?: continue
            val dataUri = imageBudget.loadDataUri(zip, path) ?: continue
            out.append("<img class=\"slide-img\" src=\"").append(dataUri)
                .append("\" alt=\"").append(OfficeXmlUtils.escapeHtml(alt)).append("\"/>\n")
        }
    }

    private fun renderGraphicFrame(
        frame: Element,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
        darkTheme: Boolean,
        out: StringBuilder,
    ) {
        for (tbl in OfficeXmlUtils.descendantsByLocalName(frame, "tbl")) {
            val trElements = OfficeXmlUtils.childElementsByLocalName(tbl, "tr")
            if (trElements.isEmpty()) continue
            val rows = mutableListOf<List<DrawingCellModel>>()
            trElements.forEachIndexed { rIdx, tr ->
                val rowCells = mutableListOf<DrawingCellModel>()
                for (tc in OfficeXmlUtils.childElementsByLocalName(tr, "tc")) {
                    val hMerge = OfficeXmlUtils.attr(tc, "hMerge")
                    val vMerge = OfficeXmlUtils.attr(tc, "vMerge")
                    val skipped = hMerge == "1" || hMerge.equals("true", true) ||
                        vMerge == "1" || vMerge.equals("true", true)
                    val colSpan = OfficeXmlUtils.attr(tc, "gridSpan")?.toIntOrNull()?.coerceIn(1, 100) ?: 1
                    val rowSpan = OfficeXmlUtils.attr(tc, "rowSpan")?.toIntOrNull()?.coerceIn(1, 100) ?: 1
                    val cellHtml = StringBuilder()
                    val txBody = OfficeXmlUtils.firstChildByLocalName(tc, "txBody")
                    if (txBody != null && !skipped) {
                        val parts = OfficeXmlUtils.childElementsByLocalName(txBody, "p")
                            .map { renderDrawingParagraphInlines(it, slideRels, darkTheme) }
                            .filter { it.isNotBlank() }
                        cellHtml.append(parts.joinToString("<br/>"))
                    }
                    rowCells.add(
                        DrawingCellModel(
                            colSpan = colSpan,
                            rowSpan = rowSpan,
                            skipped = skipped,
                            isHeader = rIdx == 0,
                            textHtml = cellHtml.toString().ifBlank { "&nbsp;" },
                        ),
                    )
                }
                if (rowCells.isNotEmpty()) rows.add(rowCells)
            }
            if (rows.isNotEmpty()) {
                out.append("<div class=\"table-wrap\"><table>\n")
                for (row in rows) {
                    out.append("<tr>")
                    for (cell in row) {
                        if (cell.skipped) continue
                        val tag = if (cell.isHeader) "th" else "td"
                        out.append("<").append(tag)
                        if (cell.colSpan > 1) out.append(" colspan=\"").append(cell.colSpan).append("\"")
                        if (cell.rowSpan > 1) out.append(" rowspan=\"").append(cell.rowSpan).append("\"")
                        out.append(">").append(cell.textHtml).append("</").append(tag).append(">")
                    }
                    out.append("</tr>\n")
                }
                out.append("</table></div>\n")
            }
        }
    }

    private fun extractSpeakerNotes(
        zip: ZipFile,
        slideRels: Map<String, OfficeXmlUtils.RelationshipInfo>,
    ): List<String> {
        val noteRel = slideRels.values.firstOrNull { rel ->
            !rel.isExternal && (
                rel.type.endsWith("/notesSlide", ignoreCase = true) ||
                    rel.resolvedZipPath?.contains("notesSlides/", ignoreCase = true) == true
                )
        } ?: return emptyList()

        val notePath = noteRel.resolvedZipPath ?: return emptyList()
        val bytes = OfficeXmlUtils.safeReadEntryBytes(zip, notePath) ?: return emptyList()
        val doc = runCatching { OfficeXmlUtils.parseXml(bytes) }.getOrNull() ?: return emptyList()

        val result = mutableListOf<String>()
        for (sp in OfficeXmlUtils.descendantsByLocalName(doc.documentElement, "sp")) {
            val phType = OfficeXmlUtils.firstChildByLocalName(sp, "nvSpPr")
                ?.let { OfficeXmlUtils.firstChildByLocalName(it, "nvPr") }
                ?.let { OfficeXmlUtils.firstChildByLocalName(it, "ph") }
                ?.let { OfficeXmlUtils.attr(it, "type")?.lowercase() }
            if (phType == "sldnum" || phType == "sldimg") continue

            val txBody = OfficeXmlUtils.firstChildByLocalName(sp, "txBody") ?: continue
            for (p in OfficeXmlUtils.childElementsByLocalName(txBody, "p")) {
                val text = OfficeXmlUtils.descendantsByLocalName(p, "t")
                    .joinToString("") { it.textContent.orEmpty() }
                    .trim()
                if (text.isNotEmpty()) result.add(text)
            }
        }
        return result
    }

    private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

    private fun pptxCss(): String = """
body {
  background: var(--bg);
  padding: 12px 10px 28px;
}
.ppt-deck {
  max-width: 860px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.slide-toc {
  display: flex;
  gap: 8px;
  overflow-x: auto;
  padding: 2px 2px 6px;
  -webkit-overflow-scrolling: touch;
}
.slide-toc-pill {
  flex: 0 0 auto;
  text-decoration: none;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--text);
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 999px;
  padding: 5px 11px;
  white-space: nowrap;
}
.slide-toc-pill:active, .slide-toc-pill:hover {
  border-color: var(--accent);
  color: var(--accent);
}
.slide-card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 14px;
  overflow: hidden;
  scroll-margin-top: 12px;
}
.slide-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 14px;
  background: var(--tbl-head);
  border-bottom: 1px solid var(--border);
  font-size: 12px;
  color: var(--muted);
}
.slide-num {
  font-weight: 600;
  color: var(--accent);
  font-variant-numeric: tabular-nums;
}
.slide-stage {
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  justify-content: flex-start;
  gap: 8px;
  aspect-ratio: 16 / 9;
  min-height: 180px;
}
.slide-title {
  margin: 0 0 6px;
  font-size: 1.28em;
  line-height: 1.3;
  color: var(--text);
}
.slide-subtitle {
  margin: 0 0 8px;
  font-size: 1.02em;
  color: var(--muted);
}
.slide-stage p { margin: 2px 0; }
.slide-stage ul, .slide-stage ol { margin: 4px 0; padding-left: 1.4em; }
.slide-stage li { margin: 3px 0; }
.slide-img {
  display: block;
  margin: 8px auto;
  max-height: 280px;
  object-fit: contain;
}
.slide-empty { color: var(--muted); font-style: italic; margin: auto 0; text-align: center; }
.slide-notes {
  border-top: 1px solid var(--border);
  background: var(--surface);
  padding: 8px 12px;
  font-size: 13px;
}
.slide-notes summary {
  cursor: pointer;
  color: var(--muted);
  font-weight: 600;
}
.notes-body {
  margin-top: 6px;
  color: var(--text);
}
.notes-body p { margin: 4px 0; }
""".trimIndent()
}
