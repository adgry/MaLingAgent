package cn.adgry.maling.m3l

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import android.widget.TextView
import io.noties.markwon.core.spans.CodeSpan
import kotlin.math.max
import kotlin.math.min

/** Claude Mobile warm neutral stone inline-code pill tokens (WCAG AAA ink on both surfaces). */
private const val STONE_PILL_BG_LIGHT = 0xFFEFECE4.toInt()
private const val STONE_PILL_INK_LIGHT = 0xFF1F1E1D.toInt()
private const val STONE_PILL_BORDER_LIGHT = 0xFFE0DCD1.toInt()
private const val STONE_PILL_BG_DARK = 0xFF33322F.toInt()
private const val STONE_PILL_INK_DARK = 0xFFECEBE6.toInt()
private const val STONE_PILL_BORDER_DARK = 0xFF46443F.toInt()

private fun isLightInk(color: Int): Boolean {
    fun lin(c: Int): Double {
        val v = c / 255.0
        return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
    }
    val lum = 0.2126 * lin(Color.red(color)) + 0.7152 * lin(Color.green(color)) + 0.0722 * lin(Color.blue(color))
    return lum > 0.4
}

/**
 * Replaces Markwon's exact AST-backed [CodeSpan]s with rounded inline-code pill spans.
 * Never performs global substring `indexOf` sweeps (which falsely styled unrelated prose words).
 *
 * With [neutralStone] (default) the pill uses Claude Mobile's warm neutral stone palette
 * (`#EFECE4` / `#1F1E1D` Light, `#33322F` / `#ECEBE6` Dark) plus a `0.5dp` hairline, choosing the
 * variant from the prose ink of [textView]; otherwise the caller-provided colors are used.
 */
internal fun applyInlineCodeStyle(
    textView: TextView,
    backgroundColor: Int,
    textColor: Int,
    @Suppress("UNUSED_PARAMETER") sourceMarkdown: String? = null,
    monoTypeface: Typeface? = null,
    neutralStone: Boolean = true,
) {
    val rendered = textView.text as? Spanned ?: return
    val codeSpans = rendered.getSpans(0, rendered.length, CodeSpan::class.java)
    if (codeSpans.isEmpty()) return
    val darkSurface = isLightInk(textView.currentTextColor)
    val pillBg = if (!neutralStone) backgroundColor else if (darkSurface) STONE_PILL_BG_DARK else STONE_PILL_BG_LIGHT
    val pillInk = if (!neutralStone) textColor else if (darkSurface) STONE_PILL_INK_DARK else STONE_PILL_INK_LIGHT
    val pillBorder = if (!neutralStone) Color.TRANSPARENT else if (darkSurface) STONE_PILL_BORDER_DARK else STONE_PILL_BORDER_LIGHT
    val styled = (rendered as? Spannable) ?: SpannableString(rendered)
    codeSpans.forEach { span ->
        val start = styled.getSpanStart(span)
        val end = styled.getSpanEnd(span)
        val flags = styled.getSpanFlags(span)
        styled.removeSpan(span)
        if (start in 0 until end) {
            styled.setSpan(
                RoundedInlineCodeSpan(textView, start, end, pillBg, pillInk, monoTypeface, pillBorder),
                start, end, flags
            )
        }
    }
    if (styled !== rendered) {
        textView.text = styled
    } else {
        textView.invalidate()
    }
}

/** Keep real text spans so long code can wrap and selection/copy retains the original text. */
private class RoundedInlineCodeSpan(
    private val textView: TextView,
    private val codeStart: Int,
    private val codeEnd: Int,
    backgroundColor: Int,
    private val textColor: Int,
    private val monoTypeface: Typeface? = null,
    borderColor: Int = Color.TRANSPARENT,
) : MetricAffectingSpan(), LineBackgroundSpan {
    private val density = textView.resources.displayMetrics.density
    private val radius = 4f * density
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = backgroundColor }
    private val hasBorder = Color.alpha(borderColor) != 0
    private val borderInset = 0.25f * density
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.5f * density
        color = borderColor
    }
    private val selectionPath = Path()
    private val selectionRegion = Region()
    private val clipRegion = Region()
    private val bounds = Rect()

    override fun updateMeasureState(paint: TextPaint) {
        paint.typeface = monoTypeface ?: Typeface.MONOSPACE
        paint.textSize *= 0.90f
    }

    override fun updateDrawState(paint: TextPaint) {
        updateMeasureState(paint)
        paint.color = textColor
        paint.bgColor = Color.TRANSPARENT
    }

    override fun drawBackground(
        canvas: Canvas,
        paint: Paint,
        left: Int,
        right: Int,
        top: Int,
        baseline: Int,
        bottom: Int,
        text: CharSequence,
        start: Int,
        end: Int,
        lineNumber: Int
    ) {
        val from = max(start, codeStart)
        val to = min(end, codeEnd)
        if (from >= to) return
        val layout = textView.layout ?: return
        // Layout resolves wrapping, nested styles and bidirectional text; measuring raw strings cannot.
        selectionPath.reset()
        layout.getSelectionPath(from, to, selectionPath)
        clipRegion.set(left, top, right, bottom)
        selectionRegion.setPath(selectionPath, clipRegion)
        val rectangles = RegionIterator(selectionRegion)
        while (rectangles.next(bounds)) {
            canvas.drawRoundRect(
                bounds.left.toFloat(), bounds.top.toFloat(),
                bounds.right.toFloat(), bounds.bottom.toFloat(),
                radius, radius, backgroundPaint
            )
            if (hasBorder) {
                canvas.drawRoundRect(
                    bounds.left + borderInset, bounds.top + borderInset,
                    bounds.right - borderInset, bounds.bottom - borderInset,
                    radius, radius, borderPaint
                )
            }
        }
    }
}
