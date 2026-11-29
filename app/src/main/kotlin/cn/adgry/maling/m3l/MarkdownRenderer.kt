package cn.adgry.maling.m3l

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.text.util.Linkify
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.delay

/**
 * 渲染库自带的主题参数。调用方用 CompositionLocalProvider(LocalMarkdownRendererTheme provides ...)
 * 注入 primary / surface / outlineVariant，渲染库不读取 MaterialTheme。
 */
data class MarkdownRendererTheme(
    val primary: Color,
    val surface: Color,
    val outlineVariant: Color
)

val LocalMarkdownRendererTheme = compositionLocalOf {
    MarkdownRendererTheme(
        primary = Color.Black,
        surface = Color.White,
        outlineVariant = Color.LightGray
    )
}

/** The host decides how to open links. No external activity is launched by default. */
val LocalMarkdownLinkHandler = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Optional host handler for opening interactive fullscreen/sortable Markdown tables (#299 #3). */
val LocalMarkdownTableAction = compositionLocalOf<((headers: List<String>, rows: List<List<String>>) -> Unit)?> { null }

/** Native Android [Typeface] bridged from `DcTheme` for Markwon `TextView` editorial AI prose. */
val LocalMarkdownTypeface = staticCompositionLocalOf<Typeface?> { null }

/** Native Android monospace [Typeface] (JetBrains Mono) bridged into inline code spans. */
val LocalMarkdownMonoTypeface = staticCompositionLocalOf<Typeface?> { null }

@Composable
internal fun rememberResolvedTypeface(fontFamily: FontFamily?): Typeface? {
    val resolver = LocalFontFamilyResolver.current
    val state = remember(fontFamily, resolver) {
        if (fontFamily == null) null
        else runCatching { resolver.resolve(fontFamily) }.getOrNull()
    }
    val resolved = state?.value as? Typeface
    if (resolved != null) return resolved
    return remember(fontFamily) {
        when (fontFamily) {
            FontFamily.Serif -> Typeface.SERIF
            FontFamily.Monospace -> Typeface.MONOSPACE
            FontFamily.SansSerif -> Typeface.SANS_SERIF
            else -> null
        }
    }
}

/**
 * Computes `(backgroundArgb, textArgb)` for inline code pills with WCAG AA (>= 4.5:1) contrast
 * across all Light/Dark presets and Dynamic Material You palettes (#206 P1 #11).
 */
internal fun resolveInlineCodeColors(
    theme: MarkdownRendererTheme,
    isDarkTheme: Boolean,
): Pair<Int, Int> {
    val bgAlpha = if (isDarkTheme) 0.16f else 0.12f
    val bgColor = theme.primary.copy(alpha = bgAlpha)
    val compositedBg = lerp(theme.surface, theme.primary, bgAlpha)
    val bgLum = compositedBg.luminance()
    var fgColor = if (isDarkTheme) {
        theme.primary
    } else {
        lerp(theme.primary, Color(0xFF101216), 0.30f)
    }
    fun contrastRatio(a: Float, b: Float): Float =
        (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    val targetEnd = if (isDarkTheme) Color.White else Color(0xFF101216)
    var boost = 0.2f
    while (contrastRatio(fgColor.luminance(), bgLum) < 4.8f && boost <= 1.0f) {
        fgColor = lerp(fgColor, targetEnd, boost)
        boost += 0.2f
    }
    return bgColor.toArgb() to fgColor.toArgb()
}

@Composable
fun MixedMarkdownLatex(
    text: String,
    textColor: Color,
    isStreaming: Boolean = false,
    compact: Boolean = false,
    onLatexWidthMeasured: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val theme = LocalMarkdownRendererTheme.current
    val isDarkTheme = LocalCodeBlockDark.current
    val isAmoled = isDarkTheme && theme.surface == Color.Black
    val (inlineBgArgb, inlineTextArgb) = remember(theme, isDarkTheme) {
        resolveInlineCodeColors(theme, isDarkTheme)
    }
    val inlineCodeBackground by rememberUpdatedState(inlineBgArgb)
    val inlineCodeText by rememberUpdatedState(inlineTextArgb)
    val markdownLinkColor = theme.primary
    val markdownSelectionColors = TextSelectionColors(
        handleColor = theme.primary,
        backgroundColor = theme.primary.copy(alpha = 0.35f)
    )
    val latestText by rememberUpdatedState(text)
    var renderedText by remember {
        mutableStateOf(if (isStreaming) stabilizeStreamingMarkdown(text) else text)
    }
    LaunchedEffect(text, isStreaming) {
        if (!isStreaming) renderedText = text
    }
    LaunchedEffect(isStreaming) {
        if (!isStreaming) return@LaunchedEffect
        while (true) {
            val stableText = stabilizeStreamingMarkdown(latestText)
            if (stableText != renderedText) renderedText = stableText
            delay(90)
        }
    }
    // Native Typeface bridged from DcTheme (Anthropic Serif + JetBrains Mono), with Compose resolver fallback.
    val editorialFontFamily = LocalEditorialFontFamily.current
    val localMarkdownTypeface = LocalMarkdownTypeface.current
    val localMonoTypeface = LocalMarkdownMonoTypeface.current
    val resolvedTypeface = localMarkdownTypeface ?: rememberResolvedTypeface(editorialFontFamily)
    val proseFontSize = if (compact) 14.5.sp else 16.sp
    val proseLineHeight = if (compact) 22.sp else 26.sp

    // Split raw markdown BEFORE HTML normalization so fenced code blocks and inline code are never altered.
    val segments by remember(renderedText) {
        derivedStateOf {
            splitContent(renderedText, allowUnclosedCodeFence = true)
        }
    }

    val blockGap = if (compact) 3.dp else 5.dp
    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        var previousType: ContentType? = null
        segments.forEach { segment ->
            // Vertical block rhythm only around true blocks; consecutive MARKDOWN / LATEX_INLINE lines stay tight
            // so multi-line inline math derivations keep a smooth, uniform line spacing.
            val prev = previousType
            if (prev != null && (isBlockContentType(prev) || isBlockContentType(segment.type))) {
                Spacer(modifier = Modifier.height(blockGap))
            }
            previousType = segment.type
            when (segment.type) {
                ContentType.MARKDOWN -> {
                    val markdown = remember(segment.content) {
                        escapeNonHtmlAngleBrackets(
                            normalizeEscapedEmphasis(normalizeHtmlToMarkdown(segment.content))
                        )
                    }
                    key(markdownLinkColor, textColor, isDarkTheme, isAmoled) {
                        MarkdownText(
                            markdown = markdown,
                            modifier = Modifier.fillMaxWidth(),
                            linkColor = markdownLinkColor,
                            linkifyMask = Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES,
                            textSelectionColors = markdownSelectionColors,
                            style = TextStyle(
                                color = textColor,
                                fontSize = proseFontSize,
                                lineHeight = proseLineHeight,
                                fontFamily = editorialFontFamily,
                            ),
                            isTextSelectable = !compact,
                            typeface = resolvedTypeface,
                            styleKey = listOf(inlineCodeBackground, inlineCodeText, resolvedTypeface, localMonoTypeface),
                            isDarkTheme = isDarkTheme,
                            isAmoled = isAmoled,
                            afterSetMarkdown = { textView ->
                                textView.typeface = resolvedTypeface ?: Typeface.DEFAULT
                                applyInlineCodeStyle(
                                    textView = textView,
                                    backgroundColor = inlineCodeBackground,
                                    textColor = inlineCodeText,
                                    sourceMarkdown = markdown,
                                    monoTypeface = localMonoTypeface,
                                )
                            }
                        )
                    }
                }
                ContentType.TABLE -> {
                    Box(modifier = Modifier.padding(vertical = 5.dp)) {
                        MarkdownTableView(
                            markdown = segment.content,
                            textColor = textColor
                        )
                    }
                }
                ContentType.CODE_BLOCK -> {
                    CodeBlockView(
                        code = segment.content,
                        info = segment.info,
                        primaryTint = theme.primary,
                        isStreaming = isStreaming,
                    )
                }
                ContentType.LATEX_BLOCK -> {
                    LatexBlockImage(
                        latex = segment.content,
                        textColor = textColor,
                        compact = compact,
                        onWidthMeasured = onLatexWidthMeasured
                    )
                }
                ContentType.LATEX_INLINE -> {
                    LatexInlineLine(
                        line = segment.content,
                        textColor = textColor,
                        compact = compact,
                        onWidthMeasured = onLatexWidthMeasured
                    )
                }
                ContentType.QUOTE -> {
                    QuoteBlockView(
                        content = segment.content,
                        textColor = textColor,
                        isStreaming = isStreaming,
                        compact = compact,
                        onLatexWidthMeasured = onLatexWidthMeasured,
                    )
                }
                ContentType.CALLOUT -> {
                    CalloutBlockView(
                        calloutType = segment.info ?: "NOTE",
                        content = segment.content,
                        textColor = textColor,
                        isStreaming = isStreaming,
                        compact = compact,
                        onLatexWidthMeasured = onLatexWidthMeasured,
                    )
                }
                ContentType.DETAILS -> {
                    DetailsDisclosureView(
                        summary = segment.info ?: "展开详情",
                        content = segment.content,
                        textColor = textColor,
                        isStreaming = isStreaming,
                        compact = compact,
                        onLatexWidthMeasured = onLatexWidthMeasured,
                    )
                }
                ContentType.HR -> {
                    HrView()
                }
                else -> {}
            }
        }
    }
}

private fun isBlockContentType(type: ContentType): Boolean = when (type) {
    ContentType.TABLE,
    ContentType.CODE_BLOCK,
    ContentType.LATEX_BLOCK,
    ContentType.QUOTE,
    ContentType.CALLOUT,
    ContentType.DETAILS,
    ContentType.HR -> true
    else -> false
}

@Composable
private fun QuoteBlockView(
    content: String,
    textColor: Color,
    isStreaming: Boolean = false,
    compact: Boolean = false,
    onLatexWidthMeasured: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val theme = LocalMarkdownRendererTheme.current
    val quoteBar = theme.primary.copy(alpha = 0.6f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(vertical = 3.dp)
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(1.5.dp))
                .background(quoteBar)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Box(modifier = Modifier.weight(1f)) {
            MixedMarkdownLatex(
                text = content,
                textColor = textColor,
                isStreaming = isStreaming,
                compact = compact,
                onLatexWidthMeasured = onLatexWidthMeasured,
            )
        }
    }
}

private data class CalloutVisualSpec(
    val label: String,
    val icon: ImageVector,
    val accent: Color,
)

private fun resolveCalloutSpec(calloutType: String, isDarkTheme: Boolean): CalloutVisualSpec =
    when (calloutType.uppercase()) {
        "TIP" -> CalloutVisualSpec(
            label = "提示",
            icon = Icons.Filled.Lightbulb,
            accent = if (isDarkTheme) Color(0xFF6BD495) else Color(0xFF236B43),
        )
        "IMPORTANT" -> CalloutVisualSpec(
            label = "重要",
            icon = Icons.Filled.PriorityHigh,
            accent = if (isDarkTheme) Color(0xFFC59BF2) else Color(0xFF743BA3),
        )
        "WARNING" -> CalloutVisualSpec(
            label = "警告",
            icon = Icons.Filled.Warning,
            accent = if (isDarkTheme) Color(0xFFE8A95B) else Color(0xFFA0560E),
        )
        "CAUTION" -> CalloutVisualSpec(
            label = "注意",
            icon = Icons.Filled.ErrorOutline,
            accent = if (isDarkTheme) Color(0xFFF08074) else Color(0xFFB33A2E),
        )
        else -> CalloutVisualSpec(
            label = "说明",
            icon = Icons.Filled.Info,
            accent = if (isDarkTheme) Color(0xFF7BB0F4) else Color(0xFF285C9E),
        )
    }

@Composable
private fun CalloutBlockView(
    calloutType: String,
    content: String,
    textColor: Color,
    isStreaming: Boolean = false,
    compact: Boolean = false,
    onLatexWidthMeasured: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val theme = LocalMarkdownRendererTheme.current
    val isDarkTheme = LocalCodeBlockDark.current
    val isAmoled = isDarkTheme && theme.surface == Color.Black
    val spec = remember(calloutType, isDarkTheme) { resolveCalloutSpec(calloutType, isDarkTheme) }
    val cardShape = RoundedCornerShape(12.dp)
    val cardBg = when {
        isAmoled -> Color(0xFF121210)
        isDarkTheme -> Color(0xFF2B2A27)
        else -> Color(0xFFF7F5EE)
    }
    val borderColor = theme.outlineVariant.copy(alpha = 0.6f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(cardShape)
            .background(cardBg)
            .border(BorderStroke(0.6.dp, borderColor), cardShape)
            .height(IntrinsicSize.Min),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(spec.accent),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = null,
                    tint = spec.accent,
                    modifier = Modifier.size(15.dp),
                )
                BasicText(
                    text = spec.label,
                    style = TextStyle(
                        color = spec.accent,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
            if (content.isNotBlank()) {
                MixedMarkdownLatex(
                    text = content,
                    textColor = textColor,
                    isStreaming = isStreaming,
                    compact = compact,
                    onLatexWidthMeasured = onLatexWidthMeasured,
                )
            }
        }
    }
}

@Composable
private fun DetailsDisclosureView(
    summary: String,
    content: String,
    textColor: Color,
    isStreaming: Boolean = false,
    compact: Boolean = false,
    onLatexWidthMeasured: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val theme = LocalMarkdownRendererTheme.current
    val isDarkTheme = LocalCodeBlockDark.current
    val isAmoled = isDarkTheme && theme.surface == Color.Black
    val editorialFont = LocalEditorialFontFamily.current
    val view = LocalView.current
    var expanded by remember(summary) { mutableStateOf(false) }

    val cardShape = RoundedCornerShape(12.dp)
    val cardBg = when {
        isAmoled -> Color(0xFF121210)
        isDarkTheme -> Color(0xFF2B2A27)
        else -> Color(0xFFF7F5EE)
    }
    val borderColor = theme.outlineVariant.copy(alpha = 0.6f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(cardShape)
            .background(cardBg)
            .border(BorderStroke(0.5.dp, borderColor), cardShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    Haptics.tick(view)
                    expanded = !expanded
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandMore else Icons.Filled.ChevronRight,
                contentDescription = if (expanded) "收起" else "展开",
                tint = theme.primary,
                modifier = Modifier.size(18.dp),
            )
            BasicText(
                text = summary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = textColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = editorialFont,
                ),
                modifier = Modifier.weight(1f),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(borderColor),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    MixedMarkdownLatex(
                        text = content,
                        textColor = textColor,
                        isStreaming = isStreaming,
                        compact = compact,
                        onLatexWidthMeasured = onLatexWidthMeasured,
                    )
                }
            }
        }
    }
}

@Composable
private fun HrView() {
    val theme = LocalMarkdownRendererTheme.current
    val hrColor = theme.outlineVariant.copy(alpha = 0.55f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.8.dp)
                .background(hrColor)
        )
    }
}

private fun formatMarkdownTableCsv(headers: List<String>, bodyRows: List<List<String>>): String {
    fun escapeCell(raw: String): String {
        val clean = raw.replace("\\|", "|")
        return if (clean.contains(',') || clean.contains('"') || clean.contains('\n') || clean.contains('\r')) {
            "\"" + clean.replace("\"", "\"\"") + "\""
        } else {
            clean
        }
    }
    return buildString {
        appendLine(headers.joinToString(",") { escapeCell(it) })
        bodyRows.forEach { row ->
            appendLine(row.joinToString(",") { escapeCell(it) })
        }
    }.trimEnd()
}

@Composable
private fun MarkdownTableView(
    markdown: String,
    textColor: Color
) {
    val theme = LocalMarkdownRendererTheme.current
    val isDarkTheme = LocalCodeBlockDark.current
    val isAmoled = isDarkTheme && theme.surface == Color.Black
    val tableAction = LocalMarkdownTableAction.current
    val context = LocalContext.current
    val fontScale = LocalDensity.current.fontScale.coerceIn(0.8f, 2.2f)
    val rows = remember(markdown) {
        markdown.lineSequence()
            .map { it.removeSuffix("\r").trim() }
            .filter { it.isNotBlank() && !isMarkdownTableDelimiter(it) }
            .map { line ->
                line.removePrefix("|")
                    .removeSuffix("|")
                    .split(UNESCAPED_PIPE)
                    .map(String::trim)
            }
            .toList()
    }

    if (rows.isEmpty()) return

    val maxColumnCount = rows.maxOf { it.size }.coerceAtLeast(1)
    val headers = remember(rows, maxColumnCount) {
        val first = rows.first()
        List(maxColumnCount) { idx -> first.getOrNull(idx).orEmpty().replace("\\|", "|") }
    }
    val bodyRows = remember(rows, maxColumnCount) {
        rows.drop(1).map { r ->
            List(maxColumnCount) { idx -> r.getOrNull(idx).orEmpty().replace("\\|", "|") }
        }
    }

    // Memoize regex-based estimated widths independently of renderedFormulaWidths (#297 P1 #6).
    val baseEstimatedWidths = remember(rows, maxColumnCount, fontScale) {
        val minCol = (96f * fontScale).toInt()
        val maxCol = (280f * fontScale).toInt()
        List(maxColumnCount) { columnIndex ->
            val widestCell = rows.fold(0) { widest, row ->
                val cellText = stripLatexForTableWidth(row.getOrNull(columnIndex).orEmpty())
                val cellWidth = cellText.fold(0) { width, character ->
                    width + if (character.code > 0x7F) 14 else 8
                }
                maxOf(widest, cellWidth)
            }
            ((widestCell * fontScale).toInt() + 28).coerceIn(minCol, maxCol).dp
        }
    }
    val renderedFormulaWidths = remember(markdown) { mutableStateMapOf<Int, Float>() }
    val columnWidths = List(maxColumnCount) { columnIndex ->
        val estimatedWidth = baseEstimatedWidths[columnIndex]
        val renderedWidth = (renderedFormulaWidths[columnIndex] ?: 0f).dp + 28.dp
        maxOf(estimatedWidth, renderedWidth)
    }
    val tableWidth = columnWidths.fold(0.dp) { total, width -> total + width }

    val tableShape = RoundedCornerShape(12.dp)
    val borderColor = theme.outlineVariant.copy(alpha = 0.65f)
    val toolbarBg = when {
        isAmoled -> Color(0xFF0E0E0D)
        isDarkTheme -> Color(0xFF1F1E1D)
        else -> Color(0xFFF5F4EE)
    }
    val headerColor = when {
        isAmoled -> Color(0xFF141412)
        isDarkTheme -> Color(0xFF2B2A27)
        else -> Color(0xFFF4F2EC)
    }
    val zebraRowColor = when {
        isAmoled -> Color(0xFF090908)
        isDarkTheme -> Color(0xFF2A2927)
        else -> Color(0xFFFBF9F4)
    }
    val mutedColor = textColor.copy(alpha = 0.62f)
    var copiedCsv by remember(markdown) { mutableStateOf(false) }
    LaunchedEffect(copiedCsv) {
        if (copiedCsv) {
            delay(1500)
            copiedCsv = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(tableShape)
            .border(BorderStroke(0.7.dp, borderColor), tableShape)
            .background(theme.surface)
    ) {
        // Compact Claude table utility bar: dimensions + Copy CSV + Fullscreen Sort
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(toolbarBg)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(
                text = "${bodyRows.size} 行 · $maxColumnCount 列",
                style = TextStyle(
                    color = mutedColor,
                    fontSize = 11.sp,
                    fontFamily = LocalCodeFontFamily.current,
                ),
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(theme.outlineVariant.copy(alpha = 0.25f))
                    .clickable {
                        val csv = formatMarkdownTableCsv(headers, bodyRows)
                        runCatching {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("table.csv", csv))
                        }
                        copiedCsv = true
                    }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                BasicText(
                    text = if (copiedCsv) "已复制 CSV" else "复制 CSV",
                    style = TextStyle(
                        color = if (copiedCsv) theme.primary else textColor.copy(alpha = 0.78f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
            }
            if (tableAction != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(theme.primary.copy(alpha = 0.14f))
                        .clickable { tableAction(headers, bodyRows) }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    BasicText(
                        text = "全屏排序",
                        style = TextStyle(
                            color = theme.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(borderColor)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            Column(
                modifier = Modifier
                    .then(if (maxColumnCount == 1) Modifier.fillMaxWidth() else Modifier.width(tableWidth))
            ) {
                rows.forEachIndexed { rowIndex, cells ->
                    val rowBg = when {
                        rowIndex == 0 -> headerColor
                        rowIndex % 2 == 0 -> zebraRowColor
                        else -> theme.surface
                    }
                    Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                        // Pad ragged rows to maxColumnCount so table borders stay aligned.
                        for (columnIndex in 0 until maxColumnCount) {
                            val cell = cells.getOrNull(columnIndex).orEmpty()
                            Box(
                                modifier = Modifier
                                    .then(if (maxColumnCount == 1) Modifier.fillMaxWidth() else Modifier.width(columnWidths[columnIndex]))
                                    .fillMaxHeight()
                                    .background(rowBg)
                                    .border(BorderStroke(0.5.dp, borderColor.copy(alpha = 0.75f)))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                val cellText = cell.replace("\\|", "|").let {
                                    if (rowIndex == 0 && it.isNotBlank() && !it.startsWith("**")) "**$it**" else it
                                }
                                if (cellText.isNotEmpty()) {
                                    MixedMarkdownLatex(
                                        text = cellText,
                                        textColor = textColor,
                                        compact = true,
                                        onLatexWidthMeasured = { width ->
                                            val previous = renderedFormulaWidths[columnIndex] ?: 0f
                                            if (width > previous) {
                                                renderedFormulaWidths[columnIndex] = width
                                            }
                                        }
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

private val LATEX_BLOCK_DOLLAR = Regex("\\$\\$[\\s\\S]*?\\$\\$")
private val LATEX_INLINE_DOLLAR = Regex("(?<!\\\\)\\$(?!\\$)[^$]*?\\$")
private val LATEX_BRACKET = Regex("""\\\[[\s\S]*?\\\]""")
private val LATEX_PAREN = Regex("""\\\([\s\S]*?\\\)""")
private val UNESCAPED_PIPE = Regex("(?<!\\\\)\\|")

internal fun stripLatexForTableWidth(cell: String): String {
    return cell
        .replace(LATEX_BLOCK_DOLLAR, "")
        .replace(LATEX_INLINE_DOLLAR, "")
        .replace(LATEX_BRACKET, "")
        .replace(LATEX_PAREN, "")
        .trim()
}
