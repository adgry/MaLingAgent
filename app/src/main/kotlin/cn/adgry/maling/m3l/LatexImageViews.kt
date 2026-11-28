package cn.adgry.maling.m3l

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ReplacementSpan
import android.text.util.Linkify
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.TextView
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val LatexTextSizeSp = 18f

internal data class InlineFormula(
    val token: String,
    val latex: String
)

@Composable
@SuppressLint("ProduceStateDoesNotAssignValue")
internal fun LatexBlockImage(
    latex: String,
    textColor: Color,
    compact: Boolean = false,
    onWidthMeasured: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val textSizePx = with(density) { LatexTextSizeSp.sp.toPx() }
    val result by produceState<LatexRenderResult?>(null, latex, textColor, textSizePx) {
        value = LatexBitmapRenderer.render(
            context = context,
            latex = latex,
            textColor = textColor.toArgb(),
            textSizePx = textSizePx,
            displayMode = true
        )
    }
    LaunchedEffect(result) {
        result?.let {
            onWidthMeasured?.invoke(with(density) { it.bitmap.width.toDp().value })
        }
    }
    val blockVerticalPadding = if (compact) {
        0.dp
    } else {
        result?.let {
            with(density) {
                (it.bitmap.height * 0.12f).toDp().coerceIn(8.dp, 18.dp)
            }
        } ?: 10.dp
    }

    val rendered = result ?: run {
        Box(
            modifier = modifier
                .padding(vertical = blockVerticalPadding)
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            BasicText(
                text = latex,
                style = TextStyle(
                    color = textColor,
                    fontSize = 14.sp,
                    fontFamily = LocalCodeFontFamily.current
                )
            )
        }
        return
    }
    val image = rendered.bitmap
    Box(
        modifier = modifier
            .padding(vertical = blockVerticalPadding)
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = latex,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(with(density) { image.width.toDp() })
                .height(with(density) { image.height.toDp() })
        )
    }
}

@Composable
@SuppressLint("ProduceStateDoesNotAssignValue", "ClickableViewAccessibility")
internal fun LatexInlineLine(
    line: String,
    textColor: Color,
    compact: Boolean = false,
    onWidthMeasured: ((Float) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val theme = LocalMarkdownRendererTheme.current
    val isDarkTheme = LocalCodeBlockDark.current
    val editorialFontFamily = LocalEditorialFontFamily.current
    val localMarkdownTypeface = LocalMarkdownTypeface.current
    val localMonoTypeface = LocalMarkdownMonoTypeface.current
    val textSizePx = with(density) { (if (compact) 14.5.sp else 16.sp).toPx() }
    val lineHeightPx = with(density) { (if (compact) 22.sp else 26.sp).toPx() }
    val latexTextSizePx = with(density) { LatexTextSizeSp.sp.toPx() }
    val colorArgb = textColor.toArgb()
    val linkColorArgb = theme.primary.toArgb()
    val (inlineCodeBg, inlineCodeText) = remember(theme, isDarkTheme) {
        resolveInlineCodeColors(theme, isDarkTheme)
    }
    val resolvedTypeface = localMarkdownTypeface ?: rememberResolvedTypeface(editorialFontFamily)

    val tokenized = remember(line) { tokenizeInlineLatex(line) }
    val results by produceState<List<LatexRenderResult?>>(
        initialValue = List(tokenized.second.size) { null },
        tokenized.first,
        latexTextSizePx,
        colorArgb
    ) {
        value = tokenized.second.map { formula ->
            LatexBitmapRenderer.render(
                context = context,
                latex = formula.latex,
                textColor = colorArgb,
                textSizePx = latexTextSizePx,
                displayMode = false
            )
        }
    }
    LaunchedEffect(results) {
        val widest = results.filterNotNull().maxOfOrNull { it.bitmap.width } ?: 0
        if (widest > 0) {
            onWidthMeasured?.invoke(with(density) { widest.toDp().value })
        }
    }
    val linkHandler = LocalMarkdownLinkHandler.current
    val markwon = remember(context, linkColorArgb, isDarkTheme) {
        cachedMarkwon(
            context = context,
            linkColorArgb = linkColorArgb,
            linkifyMask = Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES,
            isDarkTheme = isDarkTheme,
            includeTaskAndImages = false,
        )
    }
    val minInlineVerticalPaddingPx = with(density) { 2.dp.roundToPx() }
    val spanned = remember(tokenized, results, colorArgb, minInlineVerticalPaddingPx, markwon) {
        val normalizedProse = normalizeInlineLatexProse(tokenized.first)
        val builder = SpannableStringBuilder(markwon.toMarkdown(normalizedProse))
        tokenized.second.forEachIndexed { index, formula ->
            val result = results.getOrNull(index)
            val start = builder.indexOf(formula.token)
            if (start < 0) return@forEachIndexed
            if (result != null) {
                builder.replace(start, start + formula.token.length, formula.latex)
                builder.setSpan(
                    LatexReplacementSpan(result, minInlineVerticalPaddingPx),
                    start,
                    start + formula.latex.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            } else {
                builder.replace(start, start + formula.token.length, formula.latex)
            }
        }
        builder
    }
    val selectable = !compact

    AndroidView(
        factory = { viewContext ->
            val touchSlop = ViewConfiguration.get(viewContext).scaledTouchSlop.toFloat()
            var downX = 0f
            var downY = 0f
            TextView(viewContext).apply {
                tag = MarkdownViewTag(linkHandler = linkHandler)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                setTextColor(colorArgb)
                setLinkTextColor(linkColorArgb)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
                setLineSpacing(0f, 1f)
                gravity = Gravity.START
                setTextIsSelectable(selectable)
                if (!selectable) movementMethod = LinkMovementMethod.getInstance()
                includeFontPadding = false
                // Dispatch ClickableSpan taps cleanly while setTextIsSelectable(true) is enabled (#70 P1 #4, #206 P1 #4).
                setOnTouchListener { v, event ->
                    val tv = v as? TextView ?: return@setOnTouchListener false
                    if (!tv.isTextSelectable) return@setOnTouchListener false
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.x
                            downY = event.y
                        }
                        MotionEvent.ACTION_UP -> {
                            if (hypot(event.x - downX, event.y - downY) <= touchSlop &&
                                !tv.hasSelection()
                            ) {
                                val text = tv.text as? Spanned ?: return@setOnTouchListener false
                                val layout = tv.layout ?: return@setOnTouchListener false
                                val x = event.x - tv.totalPaddingLeft + tv.scrollX
                                val y = (event.y - tv.totalPaddingTop + tv.scrollY).toInt()
                                if (y < 0 || y >= layout.height) return@setOnTouchListener false
                                val lineIdx = layout.getLineForVertical(y)
                                if (x < layout.getLineLeft(lineIdx) || x > layout.getLineRight(lineIdx)) {
                                    return@setOnTouchListener false
                                }
                                val offset = layout.getOffsetForHorizontal(lineIdx, x)
                                val links = text.getSpans(offset, offset, ClickableSpan::class.java)
                                if (links.isNotEmpty()) {
                                    links[0].onClick(tv)
                                    return@setOnTouchListener true
                                }
                            }
                        }
                    }
                    false
                }
            }
        },
        update = { textView ->
            val viewTag = (textView.tag as? MarkdownViewTag) ?: MarkdownViewTag().also { textView.tag = it }
            viewTag.linkHandler = linkHandler
            if (textView.currentTextColor != colorArgb) textView.setTextColor(colorArgb)
            if (textView.linkTextColors?.defaultColor != linkColorArgb) textView.setLinkTextColor(linkColorArgb)
            val desiredTypeface = localMarkdownTypeface ?: resolvedTypeface ?: Typeface.DEFAULT
            if (textView.typeface != desiredTypeface) textView.typeface = desiredTypeface
            if (textView.textSize != textSizePx) textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
            val targetExtra = (lineHeightPx - textView.paint.fontSpacing).coerceAtLeast(0f)
            if (textView.lineSpacingExtra != targetExtra) {
                textView.setLineSpacing(targetExtra, 1f)
            }
            if (textView.isTextSelectable != selectable) {
                textView.setTextIsSelectable(selectable)
                if (!selectable) textView.movementMethod = LinkMovementMethod.getInstance()
            } else if (!selectable && textView.movementMethod !is LinkMovementMethod) {
                textView.movementMethod = LinkMovementMethod.getInstance()
            }
            val key = listOf(spanned, inlineCodeBg, inlineCodeText, localMonoTypeface)
            if (viewTag.renderKey != key) {
                textView.text = spanned
                applyInlineCodeStyle(
                    textView = textView,
                    backgroundColor = inlineCodeBg,
                    textColor = inlineCodeText,
                    monoTypeface = localMonoTypeface,
                )
                viewTag.renderKey = key
            }
        },
        modifier = modifier.fillMaxWidth()
    )
}

/**
 * Normalizes prose surrounding inline LaTeX tokens before Markwon (`HtmlPlugin`) runs,
 * ensuring generics like `List<String>` are never stripped when mixed with `$O(n)$` math (#70 P1 #13).
 */
internal fun normalizeInlineLatexProse(rawProse: String): String =
    escapeNonHtmlAngleBrackets(normalizeEscapedEmphasis(normalizeHtmlToMarkdown(rawProse)))

/**
 * Reuses [parseInlineMath] so inline LaTeX tokenization obeys the exact same Pandoc currency
 * and code-span exclusion rules as [splitContent].
 */
internal fun tokenizeInlineLatex(line: String): Pair<String, List<InlineFormula>> {
    val parts = parseInlineMath(line) ?: return line to emptyList()
    val output = StringBuilder(line.length)
    val formulas = mutableListOf<InlineFormula>()
    parts.forEach { part ->
        if (part.isMath) {
            val token = "LTXINLINE${formulas.size}TOKEN"
            formulas += InlineFormula(token, part.content.trim())
            output.append(token)
        } else {
            output.append(part.content)
        }
    }
    return output.toString() to formulas
}

private class LatexReplacementSpan(
    private val result: LatexRenderResult,
    private val minVerticalPaddingPx: Int
) : ReplacementSpan() {
    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?
    ): Int {
        fm?.let { metrics ->
            // Keep a small, height-aware gap around tall formulas so the
            // following line never sits directly against the bitmap.
            val verticalPadding = (result.bitmap.height * 0.06f)
                .roundToInt()
                .coerceAtLeast(minVerticalPaddingPx)
            val ascent = -(result.baselinePx + verticalPadding)
            val descent = result.depthPx + verticalPadding
            metrics.ascent = minOf(metrics.ascent, ascent)
            metrics.top = minOf(metrics.top, ascent)
            metrics.descent = maxOf(metrics.descent, descent)
            metrics.bottom = maxOf(metrics.bottom, descent)
        }
        return result.bitmap.width
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint
    ) {
        canvas.drawBitmap(
            result.bitmap,
            x,
            (y - result.baselinePx).toFloat(),
            paint
        )
    }
}
