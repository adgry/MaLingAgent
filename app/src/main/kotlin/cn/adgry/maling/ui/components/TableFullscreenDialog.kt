package cn.adgry.maling.ui.components

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal enum class TableSortDirection { NONE, ASC, DESC }

/**
 * Wave 20 全屏交互式 Markdown 表格检视弹窗（暖色 Claude 风格）：
 * - 点击表头列自动在 升序 / 降序 / 原序 间循环切换（支持数字、负数、货币符号、千分位逗号与百分比自然排序）；
 * - 顶部支持实时搜索筛选与行列统计；
 * - 底部一键 **复制 CSV**、**复制 TSV** 与 **保存 .csv 到工作区**（异步写入并在本地 Snackbar 展示实际路径）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TableFullscreenDialog(
    headers: List<String>,
    rows: List<List<String>>,
    onDismiss: () -> Unit,
    onSaveCsv: (suspend (fileName: String, csvContent: String) -> Result<String>)? = null,
) {
    val clipboard = LocalClipboard.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val codeFont = LocalCodeFontFamily.current
    val editorialFont = LocalEditorialFontFamily.current

    val colCount = remember(headers, rows) {
        maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    }
    val normalizedHeaders = remember(headers, colCount) {
        List(colCount) { idx -> headers.getOrNull(idx).orEmpty().ifBlank { "列 ${idx + 1}" } }
    }

    var searchQuery by remember { mutableStateOf("") }
    var sortCol by remember { mutableIntStateOf(-1) }
    var sortDir by remember { mutableStateOf(TableSortDirection.NONE) }
    var savingCsv by remember { mutableStateOf(false) }

    val filteredRows = remember(rows, searchQuery) {
        filterTableRows(rows, searchQuery)
    }
    val displayedRows = remember(filteredRows, sortCol, sortDir) {
        sortTableRows(filteredRows, sortCol, sortDir)
    }

    val hScroll = rememberScrollState()

    val headerTextStyle = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.5.sp,
    )
    val cellTextStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = 13.sp,
        lineHeight = 19.sp,
    )
    val numericCellStyle = cellTextStyle.copy(fontFamily = codeFont)

    val columnWidths: List<Dp> = remember(normalizedHeaders, rows, headerTextStyle, cellTextStyle, density) {
        val sampleRows = rows.take(40)
        List(colCount) { col ->
            val headerPx = textMeasurer.measure(
                text = AnnotatedString(normalizedHeaders[col]),
                style = headerTextStyle,
                softWrap = false,
                maxLines = 1,
            ).size.width + with(density) { 44.dp.roundToPx() }
            val samplePx = sampleRows.maxOfOrNull { row ->
                val text = row.getOrNull(col).orEmpty().replace('\n', ' ').take(48)
                if (text.isEmpty()) 0 else textMeasurer.measure(
                    text = AnnotatedString(text),
                    style = cellTextStyle,
                    softWrap = false,
                    maxLines = 1,
                ).size.width + with(density) { 26.dp.roundToPx() }
            } ?: 0
            val rawDp = with(density) { maxOf(headerPx, samplePx).toDp() }
            rawDp.coerceIn(88.dp, 240.dp)
        }
    }

    fun showNotice(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }

    Dialog(
        onDismissRequest = { if (!savingCsv) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(enabled = !savingCsv) {
            if (searchQuery.isNotEmpty()) {
                searchQuery = ""
            } else {
                onDismiss()
            }
        }

        val dialogView = LocalView.current
        SideEffect {
            val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                dialogWindow.setDimAmount(0f)
                val controller = WindowCompat.getInsetsController(dialogWindow, dialogView)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                topBar = {
                    Column {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background,
                                scrolledContainerColor = MaterialTheme.colorScheme.background,
                            ),
                            navigationIcon = {
                                IconButton(onClick = onDismiss, enabled = !savingCsv) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                                }
                            },
                            title = {
                                Column {
                                    Text(
                                        text = "数据表格",
                                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = editorialFont),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val subtitle = buildString {
                                        if (searchQuery.isNotBlank()) {
                                            append("${displayedRows.size} / ${rows.size} 行")
                                        } else {
                                            append("${rows.size} 行")
                                        }
                                        append(" · $colCount 列")
                                        if (sortCol in normalizedHeaders.indices && sortDir != TableSortDirection.NONE) {
                                            append(" · 按「${normalizedHeaders[sortCol]}」")
                                            append(if (sortDir == TableSortDirection.ASC) "升序" else "降序")
                                        }
                                    }
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                },
                bottomBar = {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding(),
                        ) {
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val csv = withContext(Dispatchers.Default) {
                                                tableToCsv(normalizedHeaders, displayedRows)
                                            }
                                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("table_csv", csv)))
                                            Haptics.tick(dialogView)
                                            showNotice("已复制 CSV · ${displayedRows.size} 行")
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "复制 CSV",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val tsv = withContext(Dispatchers.Default) {
                                                tableToTsv(normalizedHeaders, displayedRows)
                                            }
                                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("table_tsv", tsv)))
                                            Haptics.tick(dialogView)
                                            showNotice("已复制 TSV · ${displayedRows.size} 行")
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Filled.TableChart, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "复制 TSV",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (onSaveCsv != null) {
                                    Button(
                                        onClick = {
                                            if (!savingCsv) {
                                                savingCsv = true
                                                scope.launch {
                                                    val saveRes = try {
                                                        val csv = withContext(Dispatchers.Default) {
                                                            tableToCsv(normalizedHeaders, displayedRows)
                                                        }
                                                        val fileName = "table_${System.currentTimeMillis() % 100_000L}.csv"
                                                        onSaveCsv(fileName, csv)
                                                    } catch (ce: CancellationException) {
                                                        throw ce
                                                    } catch (err: Throwable) {
                                                        Result.failure(err)
                                                    } finally {
                                                        savingCsv = false
                                                    }
                                                    saveRes.onSuccess { relPath ->
                                                        Haptics.confirm(dialogView)
                                                        showNotice("已保存到工作区：$relPath")
                                                    }.onFailure { err ->
                                                        Haptics.reject(dialogView)
                                                        showNotice("保存失败：${err.message ?: "未知错误"}")
                                                    }
                                                }
                                            }
                                        },
                                        enabled = !savingCsv,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        if (savingCsv) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(15.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = "保存中…",
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        } else {
                                            Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = "存 .csv",
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .imePadding(),
                ) {
                    // 暖色圆角搜索筛选胶囊条
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp),
                                )
                                Box(modifier = Modifier.weight(1f)) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = "筛选表格任意列内容…",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            color = MaterialTheme.colorScheme.onSurface,
                                            fontSize = 13.5.sp,
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (searchQuery.isNotEmpty()) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "清除筛选",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .clickable { searchQuery = "" },
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                    // 可水平滚动的吸顶表头 + 虚拟化数据行
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .horizontalScroll(hScroll),
                    ) {
                        // 吸顶可点击排序表头
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(0.dp, Color.Transparent),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp),
                            ) {
                                normalizedHeaders.forEachIndexed { colIdx, title ->
                                    val isSorted = sortCol == colIdx && sortDir != TableSortDirection.NONE
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .width(columnWidths[colIdx])
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                if (sortCol != colIdx) {
                                                    sortCol = colIdx
                                                    sortDir = TableSortDirection.ASC
                                                } else {
                                                    sortDir = when (sortDir) {
                                                        TableSortDirection.NONE -> TableSortDirection.ASC
                                                        TableSortDirection.ASC -> TableSortDirection.DESC
                                                        TableSortDirection.DESC -> TableSortDirection.NONE
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 10.dp),
                                    ) {
                                        Text(
                                            text = title,
                                            style = headerTextStyle,
                                            color = if (isSorted) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isSorted) {
                                            Icon(
                                                imageVector = if (sortDir == TableSortDirection.ASC) {
                                                    Icons.Filled.ArrowUpward
                                                } else {
                                                    Icons.Filled.ArrowDownward
                                                },
                                                contentDescription = if (sortDir == TableSortDirection.ASC) "升序" else "降序",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)

                        if (displayedRows.isEmpty()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(32.dp),
                            ) {
                                Text(
                                    text = if (searchQuery.isNotBlank()) "未找到匹配「$searchQuery」的数据行" else "表格暂无数据行",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            SelectionContainer {
                                LazyColumn(
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(bottom = 12.dp),
                                ) {
                                    itemsIndexed(
                                        items = displayedRows,
                                        key = { idx, _ -> idx },
                                    ) { rowIdx, row ->
                                        val rowBg = if (rowIdx % 2 == 1) {
                                            MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.55f)
                                        } else {
                                            Color.Transparent
                                        }
                                        Column {
                                            Row(
                                                verticalAlignment = Alignment.Top,
                                                modifier = Modifier
                                                    .background(rowBg)
                                                    .padding(horizontal = 6.dp),
                                            ) {
                                                for (colIdx in 0 until colCount) {
                                                    val rawCell = row.getOrNull(colIdx).orEmpty()
                                                    val isNumeric = parseComparableTableNumber(rawCell) != null
                                                    Text(
                                                        text = rawCell.ifEmpty { "—" },
                                                        style = if (isNumeric) numericCellStyle else cellTextStyle,
                                                        color = if (rawCell.isEmpty()) {
                                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurface
                                                        },
                                                        textAlign = if (isNumeric) TextAlign.End else TextAlign.Start,
                                                        modifier = Modifier
                                                            .width(columnWidths[colIdx])
                                                            .padding(horizontal = 10.dp, vertical = 9.dp),
                                                    )
                                                }
                                            }
                                            HorizontalDivider(
                                                thickness = 0.5.dp,
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val CURRENCY_PREFIX_REGEX = Regex("""^(?:USD|CNY|RMB|EUR|GBP|JPY|\$|¥|￥|€|£|₩)\s*""", RegexOption.IGNORE_CASE)
private val PURE_NUMBER_REGEX = Regex("""^[+-]?(?:\d+(?:\.\d+)?|\.\d+)$""")

/**
 * 解析表格单元格内的可比较数值（支持正负号、会计括号负数 `($12.5)`、货币前缀、千分位逗号与尾部 `%`）。
 */
internal fun parseComparableTableNumber(raw: String): Double? {
    var s = raw.trim()
    if (s.isEmpty()) return null
    var negative = false
    if (s.startsWith("(") && s.endsWith(")") && s.length > 2) {
        negative = true
        s = s.substring(1, s.length - 1).trim()
    }
    s = s.replace('\u2212', '-') // Unicode minus
    if (s.startsWith("-")) {
        negative = !negative
        s = s.substring(1).trim()
    } else if (s.startsWith("+")) {
        s = s.substring(1).trim()
    }
    s = CURRENCY_PREFIX_REGEX.replaceFirst(s, "").trim()
    if (s.startsWith("-")) {
        negative = !negative
        s = s.substring(1).trim()
    }
    if (s.endsWith("%")) {
        s = s.dropLast(1).trim()
    }
    if (s.contains(',')) {
        // 仅移除合法千分位逗号（如 1,234.56），避免把 "1,2" 当作 12
        val parts = s.split('.')
        if (parts.size > 2) return null
        val intGroups = parts[0].split(',')
        if (intGroups.size > 1 && intGroups.drop(1).any { it.length != 3 }) return null
        s = s.replace(",", "")
    }
    if (!PURE_NUMBER_REGEX.matches(s)) return null
    val parsed = s.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    return if (negative) -parsed else parsed
}

internal fun filterTableRows(rows: List<List<String>>, query: String): List<List<String>> {
    val q = query.trim()
    if (q.isEmpty()) return rows
    return rows.filter { row -> row.any { cell -> cell.contains(q, ignoreCase = true) } }
}

internal fun sortTableRows(
    rows: List<List<String>>,
    colIndex: Int,
    direction: TableSortDirection,
): List<List<String>> {
    if (direction == TableSortDirection.NONE || colIndex < 0 || rows.size <= 1) return rows
    val sign = if (direction == TableSortDirection.ASC) 1 else -1
    return rows.sortedWith { rowA, rowB ->
        val a = rowA.getOrNull(colIndex).orEmpty().trim()
        val b = rowB.getOrNull(colIndex).orEmpty().trim()
        val aEmpty = a.isEmpty()
        val bEmpty = b.isEmpty()
        when {
            aEmpty && bEmpty -> 0
            aEmpty -> 1
            bEmpty -> -1
            else -> {
                val aNum = parseComparableTableNumber(a)
                val bNum = parseComparableTableNumber(b)
                val cmp = if (aNum != null && bNum != null) {
                    aNum.compareTo(bNum)
                } else {
                    a.lowercase(Locale.ROOT).compareTo(b.lowercase(Locale.ROOT))
                }
                cmp * sign
            }
        }
    }
}

/**
 * 按 RFC 4180 标准导出 CSV（含逗号、双引号、换行的单元格自动加双引号并转义 `""`）。
 */
internal fun tableToCsv(headers: List<String>, rows: List<List<String>>): String {
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    fun escapeCell(cell: String): String {
        val needsQuote = cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (!needsQuote) cell else "\"" + cell.replace("\"", "\"\"") + "\""
    }
    val sb = StringBuilder()
    if (headers.isNotEmpty()) {
        for (i in 0 until colCount) {
            if (i > 0) sb.append(',')
            sb.append(escapeCell(headers.getOrNull(i).orEmpty()))
        }
    }
    for (row in rows) {
        if (sb.isNotEmpty()) sb.append('\n')
        for (i in 0 until colCount) {
            if (i > 0) sb.append(',')
            sb.append(escapeCell(row.getOrNull(i).orEmpty()))
        }
    }
    return sb.toString()
}

internal fun tableToTsv(headers: List<String>, rows: List<List<String>>): String {
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    fun sanitize(cell: String): String = cell.replace('\t', ' ').replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
    val sb = StringBuilder()
    if (headers.isNotEmpty()) {
        for (i in 0 until colCount) {
            if (i > 0) sb.append('\t')
            sb.append(sanitize(headers.getOrNull(i).orEmpty()))
        }
    }
    for (row in rows) {
        if (sb.isNotEmpty()) sb.append('\n')
        for (i in 0 until colCount) {
            if (i > 0) sb.append('\t')
            sb.append(sanitize(row.getOrNull(i).orEmpty()))
        }
    }
    return sb.toString()
}
