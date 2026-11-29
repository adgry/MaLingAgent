package cn.adgry.maling.m3l

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.LruCache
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

internal class MarkdownViewTag(
    var renderKey: Any? = null,
    var linkHandler: ((String) -> Unit)? = null,
)

private data class MarkwonCacheKey(
    val linkColorArgb: Int,
    val linkifyMask: Int,
    val isDarkTheme: Boolean,
    val includeTaskAndImages: Boolean,
    val isAmoled: Boolean = false,
)

private object MarkwonCache {
    private const val MAX_ENTRIES = 16
    private val lru = LruCache<MarkwonCacheKey, Markwon>(MAX_ENTRIES)

    fun getOrCreate(
        context: Context,
        linkColorArgb: Int,
        linkifyMask: Int,
        isDarkTheme: Boolean,
        includeTaskAndImages: Boolean,
        isAmoled: Boolean = false,
    ): Markwon {
        val key = MarkwonCacheKey(linkColorArgb, linkifyMask, isDarkTheme, includeTaskAndImages, isAmoled)
        lru.get(key)?.let { return it }
        val appCtx = context.applicationContext
        return synchronized(lru) {
            lru.get(key)?.let { return@synchronized it }
            val builder = Markwon.builder(appCtx)
                .usePlugin(StrikethroughPlugin.create())
                .usePlugin(HtmlPlugin.create())
                .usePlugin(LinkifyPlugin.create(linkifyMask))
            if (includeTaskAndImages) {
                val outlineColor = if (isDarkTheme) 0xFF9E9C96.toInt() else 0xFF6E6A63.toInt()
                val checkMarkColor = if (isDarkTheme) 0xFF1F1E1D.toInt() else 0xFFFAF9F5.toInt()
                builder.usePlugin(TaskListPlugin.create(linkColorArgb, outlineColor, checkMarkColor))
                builder.usePlugin(CoilImagesPlugin.create(appCtx))
            }
            builder.usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureConfiguration(configBuilder: MarkwonConfiguration.Builder) {
                    configBuilder.linkResolver { view, link ->
                        (view.tag as? MarkdownViewTag)?.linkHandler?.invoke(link)
                    }
                }

                override fun configureTheme(themeBuilder: MarkwonTheme.Builder) {
                    themeBuilder.linkColor(linkColorArgb)
                    themeBuilder.headingBreakHeight(0)
                    val codeBg = when {
                        isDarkTheme && isAmoled -> 0xFF262624.toInt()
                        isDarkTheme -> 0xFF2F2E2B.toInt()
                        else -> 0xFFF3F1EA.toInt()
                    }
                    val codeFg = if (isDarkTheme) 0xFFECEBE6.toInt() else 0xFF141413.toInt()
                    themeBuilder.codeBackgroundColor(codeBg)
                    themeBuilder.codeTextColor(codeFg)
                    themeBuilder.codeBlockBackgroundColor(codeBg)
                    themeBuilder.codeBlockTextColor(codeFg)
                }
            }).build().also { lru.put(key, it) }
        }
    }
}

internal fun cachedMarkwon(
    context: Context,
    linkColorArgb: Int,
    linkifyMask: Int,
    isDarkTheme: Boolean,
    includeTaskAndImages: Boolean,
    isAmoled: Boolean = false,
): Markwon = MarkwonCache.getOrCreate(
    context = context,
    linkColorArgb = linkColorArgb,
    linkifyMask = linkifyMask,
    isDarkTheme = isDarkTheme,
    includeTaskAndImages = includeTaskAndImages,
    isAmoled = isAmoled,
)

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
    isAmoled: Boolean = false,
) {
    val context = LocalContext.current
    val linkHandler = LocalMarkdownLinkHandler.current
    val localMarkdownTypeface = LocalMarkdownTypeface.current
    val density = LocalDensity.current
    val textSizePx = with(density) { style.fontSize.toPx() }
    val lineHeightPx = with(density) { style.lineHeight.toPx() }
    val linkColorArgb = linkColor.toArgb()
    val markwon = remember(context, linkColorArgb, linkifyMask, isDarkTheme, isAmoled) {
        cachedMarkwon(
            context = context,
            linkColorArgb = linkColorArgb,
            linkifyMask = linkifyMask,
            isDarkTheme = isDarkTheme,
            includeTaskAndImages = true,
            isAmoled = isAmoled,
        )
    }
    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            val touchSlop = ViewConfiguration.get(viewContext).scaledTouchSlop.toFloat()
            var downX = 0f
            var downY = 0f
            TextView(viewContext).apply {
                tag = MarkdownViewTag(linkHandler = linkHandler)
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
                                val x = event.x - tv.totalPaddingLeft + tv.scrollX
                                val y = (event.y - tv.totalPaddingTop + tv.scrollY).toInt()
                                if (y < 0 || y >= layout.height) return@setOnTouchListener false
                                val line = layout.getLineForVertical(y)
                                if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) {
                                    return@setOnTouchListener false
                                }
                                val offset = layout.getOffsetForHorizontal(line, x)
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
            val viewTag = (view.tag as? MarkdownViewTag) ?: MarkdownViewTag().also { view.tag = it }
            viewTag.linkHandler = linkHandler
            val targetColor = style.color.toArgb()
            if (view.currentTextColor != targetColor) view.setTextColor(targetColor)
            if (view.linkTextColors?.defaultColor != linkColorArgb) view.setLinkTextColor(linkColorArgb)
            val desiredTypeface = localMarkdownTypeface ?: typeface ?: Typeface.DEFAULT
            if (view.typeface != desiredTypeface) {
                view.typeface = desiredTypeface
            }
            if (view.textSize != textSizePx) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
            }
            // Compute lineSpacingExtra AFTER setting typeface & textSize so fontSpacing reflects Anthropic Serif.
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
            val renderKey = Triple(markdown, markwon, styleKey)
            if (viewTag.renderKey != renderKey) {
                markwon.setMarkdown(view, markdown)
                afterSetMarkdown(view)
                viewTag.renderKey = renderKey
            }
        }
    )
}
