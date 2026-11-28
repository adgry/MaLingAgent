package cn.adgry.maling.m3l

import android.graphics.Typeface
import android.text.util.Linkify
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.theme.LocalEditorialFontFamily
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

    Column(
        modifier = modifier.fillMaxWidth()
    ) {
        segments.forEach { segment ->
            when (segment.type) {
                ContentType.MARKDOWN -> {
                    val markdown = remember(segment.content) {
                        escapeNonHtmlAngleBrackets(
                            normalizeEscapedEmphasis(normalizeHtmlToMarkdown(segment.content))
                        )
                    }
                    key(markdownLinkColor, textColor, isDarkTheme) {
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
                    CodeBlockView(code = segment.content, info = segment.info, primaryTint = theme.primary)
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
                ContentType.HR -> {
                    HrView()
                }
                else -> {}
            }
        }
    }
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

@Composable
private fun HrView() {
    val theme = LocalMarkdownRendererTheme.current
    val hrColor = theme.primary.copy(alpha = 0.4f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(hrColor)
        )
    }
}

@Composable
private fun MarkdownTableView(
    markdown: String,
    textColor: Color
) {
    val theme = LocalMarkdownRendererTheme.current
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

    val tableShape = RoundedCornerShape(10.dp)
    val borderColor = theme.outlineVariant.copy(alpha = 0.58f)
    val headerColor = theme.primary.copy(alpha = 0.12f)
    val maxColumnCount = rows.maxOf { it.size }.coerceAtLeast(1)
    val renderedFormulaWidths = remember(markdown) { mutableStateMapOf<Int, Float>() }
    val columnWidths = List(maxColumnCount) { columnIndex ->
        val widestCell = rows.fold(0) { widest, row ->
            val cellText = stripLatexForTableWidth(row.getOrNull(columnIndex).orEmpty())
            val cellWidth = cellText.fold(0) { width, character ->
                width + if (character.code > 0x7F) 14 else 8
            }
            maxOf(widest, cellWidth)
        }
        val minCol = (96f * fontScale).toInt()
        val maxCol = (280f * fontScale).toInt()
        val estimatedWidth = ((widestCell * fontScale).toInt() + 28).coerceIn(minCol, maxCol).dp
        val renderedWidth = (renderedFormulaWidths[columnIndex] ?: 0f).dp + 28.dp
        maxOf(estimatedWidth, renderedWidth)
    }
    val tableWidth = columnWidths.fold(0.dp) { total, width -> total + width }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        Column(
            modifier = Modifier
                .then(if (maxColumnCount == 1) Modifier.fillMaxWidth() else Modifier.width(tableWidth))
                .clip(tableShape)
                .border(BorderStroke(1.dp, borderColor), tableShape)
        ) {
            rows.forEachIndexed { rowIndex, cells ->
                Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                    // Pad ragged rows to maxColumnCount so table borders stay aligned.
                    for (columnIndex in 0 until maxColumnCount) {
                        val cell = cells.getOrNull(columnIndex).orEmpty()
                        Box(
                            modifier = Modifier
                                .then(if (maxColumnCount == 1) Modifier.fillMaxWidth() else Modifier.width(columnWidths[columnIndex]))
                                .fillMaxHeight()
                                .background(if (rowIndex == 0) headerColor else theme.surface)
                                .border(BorderStroke(0.5.dp, borderColor))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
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
