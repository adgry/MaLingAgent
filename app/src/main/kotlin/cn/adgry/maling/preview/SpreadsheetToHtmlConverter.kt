package cn.adgry.maling.preview

import org.w3c.dom.Element
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.Locale
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * 纯 Kotlin `.xlsx` / `.csv` / `.tsv` → HTML 表格转换器（带防 XXE、Zip 炸弹、XSS 转义与行列上限保护）。
 */
object SpreadsheetToHtmlConverter {

    private val CELL_REF_REGEX = Regex("^([A-Za-z]+)([0-9]+)$")
    private val MERGE_REF_REGEX = Regex("^([A-Za-z]+)([0-9]+):([A-Za-z]+)([0-9]+)$")
    private val DATE_TOKEN_REGEX = Regex("(yyyy|yy|dd|hh|ss|am/pm|[年月日时分秒]|h:m|m:s|m/d|d/m)", RegexOption.IGNORE_CASE)
    private val BUILTIN_DATE_FMT_IDS = (14..22).toSet() + (27..36).toSet() + (45..47).toSet() + (50..58).toSet()
    private const val MAX_WORKBOOK_TOTAL_CELLS = 150_000
    private const val MAX_WORKBOOK_HTML_CHARS = 8_000_000
    private const val MERGE_ROW_OVERHANG = 20
    private const val MERGE_COL_OVERHANG = 10

    private data class SheetMeta(val name: String, val path: String)

    private data class StylesIndex(
        val cellNumFmtIds: List<Int>,
        val customFormats: Map<Int, String>,
    ) {
        fun isDateStyle(styleIndex: Int?): Boolean {
            if (styleIndex == null || styleIndex < 0 || styleIndex >= cellNumFmtIds.size) return false
            val fmtId = cellNumFmtIds[styleIndex]
            if (fmtId in BUILTIN_DATE_FMT_IDS) return true
            val code = customFormats[fmtId] ?: return false
            return isDateFormatCode(code)
        }
    }

    private data class MergeRange(
        val startRow: Int,
        val startCol: Int,
        val endRow: Int,
        val endCol: Int,
    )

    private data class SheetGrid(
        val name: String,
        val rows: List<List<String>>,
        val colCount: Int,
        val merges: List<MergeRange>,
        val truncated: Boolean,
    )

    /**
     * 解析 `.xlsx` 工作簿，输出带顶部 Sheet 标签栏、单元格内联筛选、冻结首行表头与行号列的 HTML。
     */
    fun convertXlsx(file: File, darkTheme: Boolean = false, amoled: Boolean = false): Result<ConvertedHtml> = runCatching {
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("无法打开 Excel 文件：文件不存在")
        }

        ZipFile(file).use { zip ->
            val wbBytes = when (val read = OfficeXmlUtils.readEntryWithStatus(zip, "xl/workbook.xml")) {
                is OfficeXmlUtils.EntryReadResult.Found -> read.bytes
                OfficeXmlUtils.EntryReadResult.NotFound ->
                    throw IllegalArgumentException("无法解析 Excel 文件：缺少 xl/workbook.xml")
                OfficeXmlUtils.EntryReadResult.TooLarge ->
                    throw IllegalArgumentException("Excel 工作簿目录超出 12 MB 安全上限，已中止预览")
                OfficeXmlUtils.EntryReadResult.InvalidPath ->
                    throw IllegalArgumentException("无法解析 Excel 文件：路径无效")
            }

            val wbDoc = OfficeXmlUtils.parseXml(wbBytes)
            val date1904 = OfficeXmlUtils.firstChildByLocalName(wbDoc.documentElement, "workbookPr")
                ?.let { OfficeXmlUtils.attr(it, "date1904") }
                ?.let { it == "1" || it.equals("true", ignoreCase = true) } == true

            val rels = OfficeXmlUtils.parseRelationships(zip, "xl/_rels/workbook.xml.rels", "xl")
            val allSheetMetas = extractSheetMetas(wbDoc.documentElement, rels)
            if (allSheetMetas.isEmpty()) {
                throw IllegalArgumentException("无法解析 Excel 文件：工作簿中不包含任何工作表")
            }

            var truncated = allSheetMetas.size > OfficeXmlUtils.MAX_SPREADSHEET_SHEETS
            val sheetMetas = allSheetMetas.take(OfficeXmlUtils.MAX_SPREADSHEET_SHEETS)

            val (sharedStrings, stringsTruncated) = parseSharedStrings(zip)
            if (stringsTruncated) truncated = true
            val stylesIndex = parseStyles(zip)

            var remainingCellBudget = MAX_WORKBOOK_TOTAL_CELLS
            val grids = mutableListOf<SheetGrid>()
            for (meta in sheetMetas) {
                val sheetRead = OfficeXmlUtils.readEntryWithStatus(zip, meta.path)
                when (sheetRead) {
                    is OfficeXmlUtils.EntryReadResult.Found -> {
                        if (remainingCellBudget <= 0) {
                            truncated = true
                            grids.add(
                                SheetGrid(
                                    name = meta.name,
                                    rows = listOf(listOf("工作簿总单元格数已达安全上限（$MAX_WORKBOOK_TOTAL_CELLS），此工作表已略过")),
                                    colCount = 1,
                                    merges = emptyList(),
                                    truncated = true,
                                ),
                            )
                            continue
                        }
                        val grid = parseSheetGrid(
                            name = meta.name,
                            bytes = sheetRead.bytes,
                            sharedStrings = sharedStrings,
                            styles = stylesIndex,
                            date1904 = date1904,
                            remainingCellBudget = remainingCellBudget,
                        )
                        remainingCellBudget = (remainingCellBudget - grid.rows.size * grid.colCount).coerceAtLeast(0)
                        if (grid.truncated) truncated = true
                        grids.add(grid)
                    }
                    OfficeXmlUtils.EntryReadResult.TooLarge -> {
                        truncated = true
                        grids.add(
                            SheetGrid(
                                name = meta.name,
                                rows = listOf(listOf("该工作表 XML 超出 12 MB 安全上限，已跳过预览")),
                                colCount = 1,
                                merges = emptyList(),
                                truncated = true,
                            ),
                        )
                    }
                    OfficeXmlUtils.EntryReadResult.NotFound,
                    OfficeXmlUtils.EntryReadResult.InvalidPath -> Unit
                }
            }

            if (grids.isEmpty()) {
                throw IllegalArgumentException("无法解析 Excel 文件：未能读取有效工作表数据")
            }

            val body = StringBuilder(4096)
            body.append("<div class=\"sheet-bar\">\n")
            body.append("<div class=\"sheet-tabs\" role=\"tablist\">\n")
            grids.forEachIndexed { idx, grid ->
                val activeClass = if (idx == 0) " active" else ""
                body.append("<button type=\"button\" class=\"sheet-tab$activeClass\" data-sheet=\"$idx\">")
                    .append(OfficeXmlUtils.escapeHtml(grid.name))
                    .append("</button>\n")
            }
            body.append("</div>\n")
            body.append("<div class=\"sheet-search\"><input type=\"search\" class=\"sheet-search-input\" placeholder=\"筛选当前表单元格…\" aria-label=\"筛选单元格\"/><span class=\"sheet-search-count\"></span></div>\n")
            body.append("</div>\n")

            var htmlCapped = false
            val panelsHtml = StringBuilder(4096)
            grids.forEachIndexed { idx, grid ->
                val hiddenStyle = if (idx == 0) "" else " style=\"display:none\""
                panelsHtml.append("<div class=\"sheet-panel xlsx-panel\" data-sheet=\"$idx\"$hiddenStyle>\n")
                if (panelsHtml.length >= MAX_WORKBOOK_HTML_CHARS) {
                    htmlCapped = true
                    panelsHtml.append(OfficeXmlUtils.truncationBannerHtml("工作簿渲染体积已达 8 MB 安全上限，后续工作表已截断。"))
                } else {
                    val tableCapped = renderGridTable(
                        grid = grid,
                        out = panelsHtml,
                        preserveLineBreaks = false,
                        showRowNumbers = true,
                        maxOutputChars = MAX_WORKBOOK_HTML_CHARS,
                    )
                    if (tableCapped) htmlCapped = true
                }
                panelsHtml.append("</div>\n")
            }
            if (htmlCapped) truncated = true

            if (truncated) {
                body.append(
                    OfficeXmlUtils.truncationBannerHtml(
                        "表格规模较大，已按安全上限（最多 ${OfficeXmlUtils.MAX_SPREADSHEET_SHEETS} 个 Sheet、单表 ${OfficeXmlUtils.MAX_SPREADSHEET_ROWS} 行 × ${OfficeXmlUtils.MAX_SPREADSHEET_COLS} 列、总计 $MAX_WORKBOOK_TOTAL_CELLS 单元格）截断显示。",
                    ),
                )
            }
            body.append(panelsHtml)

            val html = OfficeXmlUtils.wrapHtmlDocument(
                title = file.name,
                darkTheme = darkTheme,
                extraCss = spreadsheetCss(),
                bodyHtml = body.toString(),
                extraScript = SHEET_SWITCH_SCRIPT,
                amoled = amoled,
            )

            val totalRows = grids.sumOf { it.rows.size }
            val summary = "${grids.size} 个工作表 · 共 $totalRows 行"
            ConvertedHtml(html = html, truncated = truncated, summary = summary)
        }
    }.recoverCatching { err ->
        val message = when (err) {
            is ZipException -> "无法解析 Excel 文件：ZIP 文件已损坏或格式无效"
            is IllegalArgumentException -> err.message ?: "无法解析 Excel 文件"
            else -> "无法解析 Excel 文件：${err.message ?: "未知错误"}"
        }
        throw IllegalArgumentException(message, err)
    }

    /**
     * 使用 RFC-4180 状态机解析 `.csv` / `.tsv`（支持引号内逗号/换行、`""` 转义与 UTF-8 BOM）。
     */
    fun convertCsv(
        file: File,
        darkTheme: Boolean = false,
        delimiter: Char = ',',
        amoled: Boolean = false,
    ): Result<ConvertedHtml> = runCatching {
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("无法打开表格文件：文件不存在")
        }
        val effectiveDelimiter = if (delimiter == ',' && file.extension.equals("tsv", ignoreCase = true)) {
            '\t'
        } else {
            delimiter
        }

        val parsed = parseCsvFile(file, effectiveDelimiter)
        val body = StringBuilder(4096)
        if (parsed.truncated) {
            body.append(
                OfficeXmlUtils.truncationBannerHtml(
                    "数据超过 ${OfficeXmlUtils.MAX_SPREADSHEET_ROWS} 行 × ${OfficeXmlUtils.MAX_SPREADSHEET_COLS} 列限制，已安全截断显示。",
                ),
            )
        }
        val grid = SheetGrid(
            name = file.name,
            rows = parsed.rows,
            colCount = parsed.colCount,
            merges = emptyList(),
            truncated = parsed.truncated,
        )
        body.append("<div class=\"sheet-panel\" data-sheet=\"0\">\n")
        val htmlCapped = renderGridTable(
            grid = grid,
            out = body,
            preserveLineBreaks = true,
            showRowNumbers = true,
            maxOutputChars = MAX_WORKBOOK_HTML_CHARS,
        )
        body.append("</div>\n")

        val html = OfficeXmlUtils.wrapHtmlDocument(
            title = file.name,
            darkTheme = darkTheme,
            extraCss = spreadsheetCss(),
            bodyHtml = body.toString(),
            amoled = amoled,
        )
        val summary = "${parsed.rows.size} 行 · ${parsed.colCount} 列"
        ConvertedHtml(html = html, truncated = parsed.truncated || htmlCapped, summary = summary)
    }.recoverCatching { err ->
        val message = when (err) {
            is IllegalArgumentException -> err.message ?: "无法解析表格文件"
            else -> "无法解析表格文件：${err.message ?: "未知错误"}"
        }
        throw IllegalArgumentException(message, err)
    }

    private fun extractSheetMetas(
        workbookEl: Element,
        rels: Map<String, OfficeXmlUtils.RelationshipInfo>,
    ): List<SheetMeta> {
        val sheetsEl = OfficeXmlUtils.firstChildByLocalName(workbookEl, "sheets") ?: return emptyList()
        val result = mutableListOf<SheetMeta>()
        for (sheetEl in OfficeXmlUtils.childElementsByLocalName(sheetsEl, "sheet")) {
            val state = OfficeXmlUtils.attr(sheetEl, "state")
            if (state.equals("veryHidden", ignoreCase = true)) continue
            val name = OfficeXmlUtils.attr(sheetEl, "name")?.ifBlank { null } ?: "Sheet${result.size + 1}"
            val rId = OfficeXmlUtils.attr(sheetEl, "id", "r") ?: continue
            val rel = rels[rId] ?: continue
            if (rel.isExternal) continue
            val targetPath = rel.resolvedZipPath ?: continue
            result.add(SheetMeta(name = name, path = targetPath))
        }
        return result
    }

    private fun parseSharedStrings(zip: ZipFile): Pair<List<String>, Boolean> {
        val read = OfficeXmlUtils.readEntryWithStatus(zip, "xl/sharedStrings.xml")
        val bytes = when (read) {
            is OfficeXmlUtils.EntryReadResult.Found -> read.bytes
            OfficeXmlUtils.EntryReadResult.NotFound,
            OfficeXmlUtils.EntryReadResult.InvalidPath -> return emptyList<String>() to false
            OfficeXmlUtils.EntryReadResult.TooLarge -> return emptyList<String>() to true
        }
        val doc = OfficeXmlUtils.parseXml(bytes)
        val strings = mutableListOf<String>()
        for (si in OfficeXmlUtils.childElementsByLocalName(doc.documentElement, "si")) {
            strings.add(extractTextItem(si))
        }
        return strings to false
    }

    /**
     * 提取 `<si>` 或 `<is>` 内纯文本（兼容 `<t>` 与富文本 `<r><t>`，跳过 `<rPh>` 拼音注音）。
     */
    private fun extractTextItem(container: Element): String {
        val sb = StringBuilder()
        for (child in OfficeXmlUtils.childElements(container)) {
            when (OfficeXmlUtils.localNameOf(child)) {
                "t" -> sb.append(child.textContent.orEmpty())
                "r" -> {
                    for (sub in OfficeXmlUtils.childElementsByLocalName(child, "t")) {
                        sb.append(sub.textContent.orEmpty())
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun parseStyles(zip: ZipFile): StylesIndex {
        val bytes = OfficeXmlUtils.safeReadEntryBytes(zip, "xl/styles.xml")
            ?: return StylesIndex(emptyList(), emptyMap())
        val doc = runCatching { OfficeXmlUtils.parseXml(bytes) }.getOrNull()
            ?: return StylesIndex(emptyList(), emptyMap())

        val customFormats = mutableMapOf<Int, String>()
        val numFmtsEl = OfficeXmlUtils.firstChildByLocalName(doc.documentElement, "numFmts")
        if (numFmtsEl != null) {
            for (nf in OfficeXmlUtils.childElementsByLocalName(numFmtsEl, "numFmt")) {
                val id = OfficeXmlUtils.attr(nf, "numFmtId")?.toIntOrNull() ?: continue
                val code = OfficeXmlUtils.attr(nf, "formatCode").orEmpty()
                customFormats[id] = code
            }
        }

        val cellNumFmtIds = mutableListOf<Int>()
        val cellXfsEl = OfficeXmlUtils.firstChildByLocalName(doc.documentElement, "cellXfs")
        if (cellXfsEl != null) {
            for (xf in OfficeXmlUtils.childElementsByLocalName(cellXfsEl, "xf")) {
                val id = OfficeXmlUtils.attr(xf, "numFmtId")?.toIntOrNull() ?: 0
                cellNumFmtIds.add(id)
            }
        }
        return StylesIndex(cellNumFmtIds = cellNumFmtIds, customFormats = customFormats)
    }

    private fun parseSheetGrid(
        name: String,
        bytes: ByteArray,
        sharedStrings: List<String>,
        styles: StylesIndex,
        date1904: Boolean,
        remainingCellBudget: Int = MAX_WORKBOOK_TOTAL_CELLS,
    ): SheetGrid {
        val doc = OfficeXmlUtils.parseXml(bytes)
        val root = doc.documentElement
        val sheetData = OfficeXmlUtils.firstChildByLocalName(root, "sheetData")
            ?: return SheetGrid(name, emptyList(), 0, emptyList(), truncated = false)

        val rowMap = LinkedHashMap<Int, MutableMap<Int, String>>()
        var maxDataRow = -1
        var maxDataCol = -1
        var maxRowIdx = -1
        var maxColIdx = -1
        var truncated = false
        var sequentialRow = 0

        for (rowEl in OfficeXmlUtils.childElementsByLocalName(sheetData, "row")) {
            val rowIdx = (OfficeXmlUtils.attr(rowEl, "r")?.toIntOrNull()?.minus(1)) ?: sequentialRow
            sequentialRow = rowIdx + 1
            if (rowIdx < 0) continue
            if (rowIdx >= OfficeXmlUtils.MAX_SPREADSHEET_ROWS) {
                truncated = true
                continue
            }

            var sequentialCol = 0
            val colsInRow = rowMap.getOrPut(rowIdx) { mutableMapOf() }
            for (cellEl in OfficeXmlUtils.childElementsByLocalName(rowEl, "c")) {
                val ref = OfficeXmlUtils.attr(cellEl, "r")
                val parsedRef = ref?.let(::parseCellRef)
                val colIdx = parsedRef?.second ?: sequentialCol
                sequentialCol = colIdx + 1
                if (colIdx < 0) continue
                if (colIdx >= OfficeXmlUtils.MAX_SPREADSHEET_COLS) {
                    truncated = true
                    continue
                }

                val value = extractCellValue(cellEl, sharedStrings, styles, date1904)
                if (value.isNotEmpty()) {
                    colsInRow[colIdx] = value
                    if (rowIdx > maxDataRow) maxDataRow = rowIdx
                    if (colIdx > maxDataCol) maxDataCol = colIdx
                }
                if (rowIdx > maxRowIdx) maxRowIdx = rowIdx
                if (colIdx > maxColIdx) maxColIdx = colIdx
            }
        }

        // 防止稀疏整列/整行合并（如 A1:A1048576）导致空网格 OOM：将合并扩展严格钳制在有效数据边界 + 小幅余量内
        val mergeRowCap = (if (maxDataRow >= 0) maxDataRow + MERGE_ROW_OVERHANG else MERGE_ROW_OVERHANG)
            .coerceAtMost(OfficeXmlUtils.MAX_SPREADSHEET_ROWS - 1)
        val mergeColCap = (if (maxDataCol >= 0) maxDataCol + MERGE_COL_OVERHANG else MERGE_COL_OVERHANG)
            .coerceAtMost(OfficeXmlUtils.MAX_SPREADSHEET_COLS - 1)

        val rawMerges = parseRawMergeRanges(root)
        for (m in rawMerges) {
            if (m.startRow <= mergeRowCap && m.startCol <= mergeColCap) {
                if (m.endRow > mergeRowCap || m.endCol > mergeColCap) {
                    truncated = true
                }
                maxRowIdx = maxOf(maxRowIdx, m.endRow.coerceAtMost(mergeRowCap))
                maxColIdx = maxOf(maxColIdx, m.endCol.coerceAtMost(mergeColCap))
            } else if (m.startRow < OfficeXmlUtils.MAX_SPREADSHEET_ROWS && m.startCol < OfficeXmlUtils.MAX_SPREADSHEET_COLS) {
                truncated = true
            }
        }

        if (maxRowIdx < 0 || maxColIdx < 0) {
            return SheetGrid(name, listOf(listOf("（空工作表）")), 1, emptyList(), truncated)
        }

        val colCount = (maxColIdx + 1).coerceAtMost(OfficeXmlUtils.MAX_SPREADSHEET_COLS)
        var rowCount = (maxRowIdx + 1).coerceAtMost(OfficeXmlUtils.MAX_SPREADSHEET_ROWS)
        val maxRowsForBudget = (remainingCellBudget / colCount.coerceAtLeast(1)).coerceAtLeast(1)
        if (rowCount > maxRowsForBudget) {
            rowCount = maxRowsForBudget
            truncated = true
        }

        val gridRows = MutableList(rowCount) { r ->
            val cols = rowMap[r]
            List(colCount) { c -> cols?.get(c).orEmpty() }
        }

        val merges = rawMerges.mapNotNull { m ->
            if (m.startRow >= rowCount || m.startCol >= colCount) return@mapNotNull null
            val boundedEndRow = m.endRow.coerceAtMost(rowCount - 1)
            val boundedEndCol = m.endCol.coerceAtMost(colCount - 1)
            if (boundedEndRow > m.startRow || boundedEndCol > m.startCol) {
                MergeRange(m.startRow, m.startCol, boundedEndRow, boundedEndCol)
            } else {
                null
            }
        }
        return SheetGrid(name, gridRows, colCount, merges, truncated)
    }

    private fun extractCellValue(
        cellEl: Element,
        sharedStrings: List<String>,
        styles: StylesIndex,
        date1904: Boolean,
    ): String {
        val type = OfficeXmlUtils.attr(cellEl, "t")
        val styleIdx = OfficeXmlUtils.attr(cellEl, "s")?.toIntOrNull()
        val vEl = OfficeXmlUtils.firstChildByLocalName(cellEl, "v")
        val vText = vEl?.textContent.orEmpty()

        // 当公式单元格缺少缓存结果 <v>（常见于 openpyxl / pandas 新建文件）时回退展示 "=公式文本"
        if (vEl == null && type != "inlineStr") {
            val formula = OfficeXmlUtils.firstChildByLocalName(cellEl, "f")?.textContent?.trim().orEmpty()
            if (formula.isNotEmpty()) {
                return "=" + formula.removePrefix("=")
            }
        }

        return when (type) {
            "s" -> {
                val idx = vText.trim().toIntOrNull() ?: return ""
                sharedStrings.getOrElse(idx) { "" }
            }
            "inlineStr" -> {
                val isEl = OfficeXmlUtils.firstChildByLocalName(cellEl, "is") ?: return vText
                extractTextItem(isEl)
            }
            "b" -> if (vText.trim() == "1" || vText.trim().equals("true", ignoreCase = true)) "TRUE" else "FALSE"
            "str", "e" -> vText
            else -> {
                val trimmed = vText.trim()
                if (trimmed.isEmpty()) {
                    val formula = OfficeXmlUtils.firstChildByLocalName(cellEl, "f")?.textContent?.trim().orEmpty()
                    return if (formula.isNotEmpty()) "=" + formula.removePrefix("=") else ""
                }
                val num = trimmed.toDoubleOrNull() ?: return vText
                if (styles.isDateStyle(styleIdx)) {
                    formatExcelSerialDate(num, date1904)
                } else {
                    formatCleanNumber(trimmed, num)
                }
            }
        }
    }

    private fun parseRawMergeRanges(root: Element): List<MergeRange> {
        val mergesEl = OfficeXmlUtils.firstChildByLocalName(root, "mergeCells") ?: return emptyList()
        val result = mutableListOf<MergeRange>()
        for (mc in OfficeXmlUtils.childElementsByLocalName(mergesEl, "mergeCell")) {
            val ref = OfficeXmlUtils.attr(mc, "ref") ?: continue
            val m = MERGE_REF_REGEX.matchEntire(ref.trim()) ?: continue
            val startCol = colLettersToIndex(m.groupValues[1])
            val startRow = m.groupValues[2].toIntOrNull()?.minus(1) ?: continue
            val endCol = colLettersToIndex(m.groupValues[3])
            val endRow = m.groupValues[4].toIntOrNull()?.minus(1) ?: continue
            if (startRow < 0 || startCol < 0 || endRow < startRow || endCol < startCol) continue
            result.add(MergeRange(startRow, startCol, endRow, endCol))
        }
        return result
    }

    private fun renderGridTable(
        grid: SheetGrid,
        out: StringBuilder,
        preserveLineBreaks: Boolean = false,
        showRowNumbers: Boolean = false,
        maxOutputChars: Int = MAX_WORKBOOK_HTML_CHARS,
    ): Boolean {
        val rowCount = grid.rows.size
        val colCount = grid.colCount
        val spanMap = HashMap<Long, Pair<Int, Int>>(grid.merges.size * 2)
        val covered = BooleanArray(rowCount * colCount)

        for (m in grid.merges) {
            val rowSpan = m.endRow - m.startRow + 1
            val colSpan = m.endCol - m.startCol + 1
            val originKey = (m.startRow.toLong() shl 32) or (m.startCol.toLong() and 0xFFFFFFFFL)
            spanMap[originKey] = rowSpan to colSpan
            for (r in m.startRow..m.endRow) {
                val rowBase = r * colCount
                for (c in m.startCol..m.endCol) {
                    if (r != m.startRow || c != m.startCol) {
                        covered[rowBase + c] = true
                    }
                }
            }
        }

        val headerRowSpansDown = grid.merges.any { it.startRow == 0 && it.endRow > 0 }
        val useThead = rowCount > 0 && !headerRowSpansDown
        var inThead = useThead
        var htmlCapped = false

        out.append("<div class=\"table-wrap\"><table class=\"sheet-table\">\n")
        if (useThead) out.append("<thead>\n")
        else out.append("<tbody>\n")

        for (rIdx in 0 until rowCount) {
            if (rIdx > 0 && out.length >= maxOutputChars) {
                htmlCapped = true
                break
            }
            if (inThead && rIdx == 1) {
                out.append("</thead>\n<tbody>\n")
                inThead = false
            }
            val row = grid.rows[rIdx]
            val isHeader = rIdx == 0
            out.append(if (isHeader) "<tr class=\"sticky-head\">" else "<tr>")
            if (showRowNumbers) {
                out.append("<th class=\"row-num\">").append(if (isHeader) "#" else (rIdx + 1).toString()).append("</th>")
            }
            val rowBase = rIdx * colCount
            for (cIdx in 0 until colCount) {
                if (covered[rowBase + cIdx]) continue
                val tag = if (isHeader) "th" else "td"
                val key = (rIdx.toLong() shl 32) or (cIdx.toLong() and 0xFFFFFFFFL)
                val span = spanMap[key]
                out.append("<").append(tag)
                if (span != null) {
                    if (span.first > 1) out.append(" rowspan=\"").append(span.first).append("\"")
                    if (span.second > 1) out.append(" colspan=\"").append(span.second).append("\"")
                }
                if (preserveLineBreaks) out.append(" class=\"pre-cell\"")
                out.append(">")
                val cellText = row.getOrElse(cIdx) { "" }
                out.append(OfficeXmlUtils.escapeHtml(cellText).ifEmpty { "&nbsp;" })
                out.append("</").append(tag).append(">")
            }
            out.append("</tr>\n")
        }

        if (inThead) {
            out.append("</thead>\n")
        } else {
            out.append("</tbody>\n")
        }
        out.append("</table></div>\n")
        return htmlCapped
    }

    /** 仅供单元测试直接验证 [renderGridTable] 在极端 `maxOutputChars` 截断下的标签闭合完整性。 */
    internal fun renderTableHtmlForTest(
        rows: List<List<String>>,
        maxOutputChars: Int = MAX_WORKBOOK_HTML_CHARS,
    ): Pair<String, Boolean> {
        val colCount = rows.maxOfOrNull { it.size } ?: 0
        val grid = SheetGrid(name = "Test", rows = rows, colCount = colCount, merges = emptyList(), truncated = false)
        val out = StringBuilder()
        val capped = renderGridTable(grid = grid, out = out, showRowNumbers = true, maxOutputChars = maxOutputChars)
        return out.toString() to capped
    }

    private fun parseCellRef(ref: String): Pair<Int, Int>? {
        val m = CELL_REF_REGEX.matchEntire(ref.trim()) ?: return null
        val col = colLettersToIndex(m.groupValues[1])
        val row = m.groupValues[2].toIntOrNull()?.minus(1) ?: return null
        return row to col
    }

    private fun colLettersToIndex(letters: String): Int {
        var idx = 0
        for (ch in letters.uppercase(Locale.US)) {
            if (ch in 'A'..'Z') {
                idx = idx * 26 + (ch - 'A' + 1)
            }
        }
        return idx - 1
    }

    private fun isDateFormatCode(rawCode: String): Boolean {
        val cleaned = buildString {
            var inQuotes = false
            var inBracket = false
            var escape = false
            for (ch in rawCode) {
                when {
                    escape -> escape = false
                    ch == '\\' -> escape = true
                    ch == '"' -> inQuotes = !inQuotes
                    inQuotes -> Unit
                    ch == '[' -> inBracket = true
                    ch == ']' -> inBracket = false
                    !inBracket -> append(ch)
                }
            }
        }
        return DATE_TOKEN_REGEX.containsMatchIn(cleaned)
    }

    /**
     * 将 Excel 序列日期转换为可读日期时间字符串。
     *
     * 1900 历法下因 Excel 历史兼容将 1900 年误作闰年（序号 60 对应不存在的 1900-02-29），
     * 故 `serial >= 61` 以 `1899-12-30` 为基准偏移，`1..59` 以 `1899-12-31` 为基准偏移。
     */
    private fun formatExcelSerialDate(serial: Double, date1904: Boolean): String {
        if (serial < 0.0 || serial > 2_958_465.0) return formatCleanNumber(serial.toString(), serial)
        val wholeDays = floor(serial).toLong()
        val frac = serial - wholeDays

        val totalSeconds = (frac * 86_400.0).roundToLong().coerceIn(0L, 86_399L)
        val hh = (totalSeconds / 3600L).toInt()
        val mm = ((totalSeconds % 3600L) / 60L).toInt()
        val ss = (totalSeconds % 60L).toInt()
        val timePart = when {
            totalSeconds == 0L -> ""
            ss == 0 -> String.format(Locale.US, "%02d:%02d", hh, mm)
            else -> String.format(Locale.US, "%02d:%02d:%02d", hh, mm, ss)
        }

        if (wholeDays == 0L && timePart.isNotEmpty()) return timePart

        val datePart = when {
            date1904 -> LocalDate.of(1904, 1, 1).plusDays(wholeDays).toString()
            wholeDays == 60L -> "1900-02-29"
            wholeDays < 60L -> LocalDate.of(1899, 12, 31).plusDays(wholeDays).toString()
            else -> LocalDate.of(1899, 12, 30).plusDays(wholeDays).toString()
        }
        return if (timePart.isEmpty()) datePart else "$datePart $timePart"
    }

    private fun formatCleanNumber(raw: String, value: Double): String {
        if (value.isNaN() || value.isInfinite()) return raw
        return runCatching {
            val stripped = BigDecimal(raw).stripTrailingZeros()
            if (stripped.scale() in -20..20) stripped.toPlainString() else raw
        }.getOrElse {
            if (value % 1.0 == 0.0 && value in -1e15..1e15) value.toLong().toString() else raw
        }
    }

    private data class CsvParseResult(
        val rows: List<List<String>>,
        val colCount: Int,
        val truncated: Boolean,
    )

    internal fun detectCsvCharset(file: File): java.nio.charset.Charset {
        val sample = ByteArray(16 * 1024)
        val n = runCatching { file.inputStream().use { it.read(sample) } }.getOrDefault(0)
        if (n <= 0) return StandardCharsets.UTF_8
        // BOM detection
        if (n >= 3 && sample[0] == 0xEF.toByte() && sample[1] == 0xBB.toByte() && sample[2] == 0xBF.toByte()) {
            return StandardCharsets.UTF_8
        }
        if (n >= 2 && sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte()) {
            return StandardCharsets.UTF_16LE
        }
        if (n >= 2 && sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte()) {
            return StandardCharsets.UTF_16BE
        }
        // Trim up to 3 trailing bytes if sample cut mid-character in a larger file
        var checkLen = n
        if (file.length() > n.toLong()) {
            var trim = 0
            while (trim < 3 && checkLen > 0 && (sample[checkLen - 1].toInt() and 0xC0) == 0x80) {
                checkLen--
                trim++
            }
            if (checkLen > 0 && (sample[checkLen - 1].toInt() and 0x80) != 0) {
                checkLen--
            }
        }
        val validUtf8 = runCatching {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(sample, 0, checkLen.coerceAtLeast(0)))
            true
        }.getOrDefault(false)
        if (validUtf8) return StandardCharsets.UTF_8
        return runCatching { java.nio.charset.Charset.forName("GB18030") }
            .recoverCatching { java.nio.charset.Charset.forName("GBK") }
            .getOrDefault(StandardCharsets.UTF_8)
    }

    private fun parseCsvFile(file: File, delimiter: Char): CsvParseResult {
        val rows = mutableListOf<List<String>>()
        var maxCols = 0
        var truncated = false
        var charBudget = OfficeXmlUtils.MAX_XML_ENTRY_BYTES
        val detectedCharset = detectCsvCharset(file)

        BufferedReader(InputStreamReader(file.inputStream(), detectedCharset)).use { reader ->
            val currentRow = mutableListOf<String>()
            val field = StringBuilder()
            var inQuotes = false
            var atFieldStart = true
            var isFirstChar = true
            var pendingCr = false

            fun commitField() {
                if (currentRow.size < OfficeXmlUtils.MAX_SPREADSHEET_COLS) {
                    currentRow.add(field.toString())
                } else {
                    truncated = true
                }
                field.setLength(0)
                atFieldStart = true
            }

            fun commitRow() {
                commitField()
                if (rows.size < OfficeXmlUtils.MAX_SPREADSHEET_ROWS) {
                    if (currentRow.size > maxCols) maxCols = currentRow.size
                    rows.add(currentRow.toList())
                } else {
                    truncated = true
                }
                currentRow.clear()
            }

            while (true) {
                val code = reader.read()
                if (code < 0) break
                if (--charBudget < 0) {
                    truncated = true
                    break
                }
                val ch = code.toChar()
                if (isFirstChar) {
                    isFirstChar = false
                    if (ch == '\uFEFF') continue
                }

                if (pendingCr) {
                    pendingCr = false
                    if (ch == '\n') continue
                }

                if (inQuotes) {
                    if (ch == '"') {
                        reader.mark(1)
                        val next = reader.read()
                        if (next == '"'.code) {
                            field.append('"')
                        } else {
                            if (next >= 0) reader.reset()
                            inQuotes = false
                        }
                    } else {
                        field.append(ch)
                    }
                    continue
                }

                when {
                    atFieldStart && ch == '"' -> {
                        inQuotes = true
                        atFieldStart = false
                    }
                    ch == delimiter -> commitField()
                    ch == '\r' -> {
                        pendingCr = true
                        commitRow()
                        if (rows.size >= OfficeXmlUtils.MAX_SPREADSHEET_ROWS) {
                            // 窥视是否还有后续非空行以决定是否标记截断
                            reader.mark(2)
                            val peek = reader.read()
                            val peek2 = if (peek == '\n'.code) reader.read() else peek
                            if (peek2 >= 0) {
                                truncated = true
                                break
                            }
                        }
                    }
                    ch == '\n' -> {
                        commitRow()
                        if (rows.size >= OfficeXmlUtils.MAX_SPREADSHEET_ROWS) {
                            reader.mark(1)
                            if (reader.read() >= 0) {
                                truncated = true
                                break
                            }
                        }
                    }
                    else -> {
                        field.append(ch)
                        atFieldStart = false
                    }
                }
            }

            if (!atFieldStart || field.isNotEmpty() || currentRow.isNotEmpty() || inQuotes) {
                commitRow()
            }
        }

        if (rows.isEmpty()) {
            return CsvParseResult(listOf(listOf("（空表格）")), 1, truncated)
        }
        return CsvParseResult(rows, maxCols.coerceAtLeast(1), truncated)
    }

    private fun spreadsheetCss(): String = """
body { padding-bottom: 16px; }
.sheet-bar {
  position: sticky;
  top: 0;
  z-index: 25;
  background: var(--surface);
  border-bottom: 1px solid var(--border);
}
.sheet-tabs {
  display: flex;
  gap: 6px;
  overflow-x: auto;
  padding: 8px 12px 6px;
  -webkit-overflow-scrolling: touch;
}
.sheet-tab {
  flex: 0 0 auto;
  border: 1px solid var(--border);
  background: var(--bg);
  color: var(--text);
  padding: 5px 12px;
  border-radius: 999px;
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
}
.sheet-tab.active {
  background: var(--accent);
  border-color: var(--accent);
  color: #FFFFFF;
}
.sheet-search {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 12px 8px;
}
.sheet-search-input {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--bg);
  color: var(--text);
  padding: 5px 10px;
  font-size: 13px;
  outline: none;
}
.sheet-search-input:focus { border-color: var(--accent); }
.sheet-search-count {
  font-size: 12px;
  color: var(--muted);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.sheet-panel { padding: 8px 10px; }
.sheet-panel .table-wrap { margin: 0; overflow-x: auto; }
.sheet-panel.xlsx-panel .table-wrap {
  max-height: calc(100vh - 110px);
  overflow: auto;
}
.sheet-table { width: max-content; min-width: 100%; }
.sheet-table thead th, .sheet-table tr.sticky-head th {
  position: sticky;
  top: 0;
  z-index: 10;
  background: var(--tbl-head);
}
.sheet-table th.row-num {
  position: sticky;
  left: 0;
  z-index: 6;
  background: var(--tbl-head);
  color: var(--muted);
  font-variant-numeric: tabular-nums;
  text-align: right;
  min-width: 34px;
  width: 34px;
  user-select: none;
}
.sheet-table tr.sticky-head th.row-num { z-index: 15; }
.sheet-table tr:nth-child(even) td { background: var(--tbl-stripe); }
.sheet-table td.cell-hit, .sheet-table th.cell-hit {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}
.sheet-table td.pre-cell, .sheet-table th.pre-cell { white-space: pre-wrap; max-width: 320px; }
""".trimIndent()

    private val SHEET_SWITCH_SCRIPT = """
(function() {
  var tabs = document.querySelectorAll('.sheet-tab');
  var panels = document.querySelectorAll('.sheet-panel');
  var searchInput = document.querySelector('.sheet-search-input');
  var searchCount = document.querySelector('.sheet-search-count');
  var activeSheet = '0';

  function applyFilter() {
    if (!searchInput) return;
    var q = (searchInput.value || '').trim().toLowerCase();
    var panel = document.querySelector('.sheet-panel[data-sheet="' + activeSheet + '"]');
    if (!panel) return;
    var rows = panel.querySelectorAll('tbody tr');
    var hits = 0;
    for (var i = 0; i < rows.length; i++) {
      var tr = rows[i];
      if (tr.classList.contains('sticky-head')) continue;
      var cells = tr.querySelectorAll('td');
      var rowHit = !q;
      for (var j = 0; j < cells.length; j++) {
        var td = cells[j];
        var matched = q && (td.textContent || '').toLowerCase().indexOf(q) !== -1;
        td.classList.toggle('cell-hit', !!matched);
        if (matched) { rowHit = true; hits++; }
      }
      tr.style.display = rowHit ? '' : 'none';
    }
    if (searchCount) {
      searchCount.textContent = q ? (hits + ' 处命中') : '';
    }
  }

  tabs.forEach(function(tab) {
    tab.addEventListener('click', function() {
      activeSheet = tab.getAttribute('data-sheet') || '0';
      tabs.forEach(function(t) { t.classList.toggle('active', t === tab); });
      panels.forEach(function(p) {
        p.style.display = (p.getAttribute('data-sheet') === activeSheet) ? '' : 'none';
      });
      applyFilter();
    });
  });

  if (searchInput) {
    searchInput.addEventListener('input', applyFilter);
  }
})();
""".trimIndent()
}
