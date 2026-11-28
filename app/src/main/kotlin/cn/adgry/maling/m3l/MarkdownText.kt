package cn.adgry.maling.m3l

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.TextView
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tasklist.TaskListPlugin
import io.noties.markwon.html.HtmlPlugin
import io.noties.markwon.image.coil.CoilImagesPlugin
import io.noties.markwon.linkify.LinkifyPlugin
import kotlin.math.hypot

/** Android text adapter with explicit styling; uses in-app dark state rather than system uiMode. */
@SuppressLint("ClickableViewAccessibility")
@Composable
internal fun MarkdownText(
    markdown: String,
    modifier: Modifier,
    linkColor: Color,
    linkifyMask: Int,
    textSelectionColors: TextSelectionColors,
    style: TextStyle,
    isTextSelectable: Boolean,
    afterSetMarkdown: (TextView) -> Unit,
    typeface: Typeface? = null,
    styleKey: Any? = null,
    isDarkTheme: Boolean = LocalCodeBlockDark.current,
) {
    val context = LocalContext.current
    val linkHandler = LocalMarkdownLinkHandler.current
    val density = LocalDensity.current
    val textSizePx = with(density) { style.fontSize.toPx() }
    val lineHeightPx = with(density) { style.lineHeight.toPx() }
    val markwon = remember(context, linkColor, linkifyMask, linkHandler, isDarkTheme) {
        Markwon.builder(context)
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(HtmlPlugin.create())
            .usePlugin(LinkifyPlugin.create(linkifyMask))
            .usePlugin(TaskListPlugin.create(context))
            .usePlugin(CoilImagesPlugin.create(context))
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    builder.linkResolver { _, link -> linkHandler?.invoke(link) }
                }

                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder.linkColor(linkColor.toArgb())
                    builder.headingBreakHeight(0)
                    val codeBg = if (isDarkTheme) 0xFF0D1117.toInt() else 0xFFF6F8FA.toInt()
                    val codeFg = if (isDarkTheme) 0xFFC9D1D9.toInt() else 0xFF24292F.toInt()
                    builder.codeBackgroundColor(codeBg)
                    builder.codeTextColor(codeFg)
                    builder.codeBlockBackgroundColor(codeBg)
                    builder.codeBlockTextColor(codeFg)
                }
            })
            .build()
    }
    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            val touchSlop = ViewConfiguration.get(viewContext).scaledTouchSlop.toFloat()
            var downX = 0f
            var downY = 0f
            TextView(viewContext).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                includeFontPadding = false
                // Handle link taps cleanly even when setTextIsSelectable(true) is active,
                // without clobbering ArrowKeyMovementMethod with LinkMovementMethod.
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
                                val x = (event.x - tv.totalPaddingLeft + tv.scrollX).toInt()
                                val y = (event.y - tv.totalPaddingTop + tv.scrollY).toInt()
                                val line = layout.getLineForVertical(y)
                                val offset = layout.getOffsetForHorizontal(line, x.toFloat())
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
        update = { view ->
            val targetColor = style.color.toArgb()
            if (view.currentTextColor != targetColor) view.setTextColor(targetColor)
            val targetLink = linkColor.toArgb()
            if (view.linkTextColors?.defaultColor != targetLink) view.setLinkTextColor(targetLink)
            if (view.textSize != textSizePx) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
            }
            val targetExtra = (lineHeightPx - view.paint.fontSpacing).coerceAtLeast(0f)
            if (view.lineSpacingExtra != targetExtra) {
                view.setLineSpacing(targetExtra, 1f)
            }
            view.highlightColor = textSelectionColors.backgroundColor.toArgb()
            if (view.isTextSelectable != isTextSelectable) {
                view.setTextIsSelectable(isTextSelectable)
                if (!isTextSelectable) {
                    view.movementMethod = LinkMovementMethod.getInstance()
                }
            } else if (!isTextSelectable && view.movementMethod !is LinkMovementMethod) {
                view.movementMethod = LinkMovementMethod.getInstance()
            }
            val desiredTypeface = typeface ?: Typeface.DEFAULT
            if (view.typeface != desiredTypeface) {
                view.typeface = desiredTypeface
            }
            val renderKey = Triple(markdown, markwon, styleKey)
            if (view.tag != renderKey) {
                markwon.setMarkdown(view, markdown)
                afterSetMarkdown(view)
                view.tag = renderKey
            }
        }
    )
}
