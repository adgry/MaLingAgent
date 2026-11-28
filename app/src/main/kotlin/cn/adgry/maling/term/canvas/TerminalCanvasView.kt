package cn.adgry.maling.term.canvas

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import cn.adgry.maling.R
import cn.adgry.maling.term.emulator.CursorShape
import cn.adgry.maling.term.emulator.TerminalCell
import cn.adgry.maling.term.emulator.TerminalEmulator
import cn.adgry.maling.term.emulator.TerminalPalette
import cn.adgry.maling.term.emulator.TextAttributes
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

private class CachedTypefaces(
    val regular: Typeface,
    val bold: Typeface,
    val italic: Typeface,
    val boldItalic: Typeface,
)

private class TerminalRenderPaints(
    val glyph: Paint,
    val bg: Paint,
    val selection: Paint,
    val cursor: Paint,
    val cursorText: Paint,
    val charBuf: CharArray,
)

/**
 * Compose Canvas–based terminal renderer with zero per-frame Paint/Typeface allocations,
 * layout-phase resize reporting, cancellable fling decay, and long-press drag selection.
 */
@Composable
fun TerminalCanvasView(
    emulator: TerminalEmulator,
    modifier: Modifier = Modifier,
    fontSizeSp: Float = 13f,
    onResize: (cols: Int, rows: Int) -> Unit,
    onTap: () -> Unit = {},
    onCopySelection: ((String) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val fontSizePx = with(density) { fontSizeSp.sp.toPx() }
    val cursorStrokePx = with(density) { 2.dp.toPx() }
    val latestOnResize by rememberUpdatedState(onResize)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnCopySelection by rememberUpdatedState(onCopySelection)

    val ctx = LocalContext.current
    val typefaces = remember(ctx) {
        val base = ResourcesCompat.getFont(ctx, R.font.jetbrains_mono) ?: Typeface.MONOSPACE
        CachedTypefaces(
            regular = base,
            bold = Typeface.create(base, Typeface.BOLD),
            italic = Typeface.create(base, Typeface.ITALIC),
            boldItalic = Typeface.create(base, Typeface.BOLD_ITALIC),
        )
    }

    val paints = remember(fontSizePx, typefaces) {
        val glyph = Paint().apply {
            typeface = typefaces.regular
            textSize = fontSizePx
            isAntiAlias = true
            isSubpixelText = true
        }
        val bg = Paint().apply {
            style = Paint.Style.FILL
        }
        val selection = Paint().apply {
            color = android.graphics.Color.argb(0x66, 0x33, 0x99, 0xFF)
            style = Paint.Style.FILL
        }
        val cursor = Paint().apply {
            color = TerminalPalette.defaultForeground.toArgb()
            style = Paint.Style.FILL
        }
        val cursorText = Paint(glyph).apply {
            color = TerminalPalette.defaultBackground.toArgb()
        }
        TerminalRenderPaints(
            glyph = glyph,
            bg = bg,
            selection = selection,
            cursor = cursor,
            cursorText = cursorText,
            charBuf = CharArray(2),
        )
    }

    val cellWidth = remember(paints) { paints.glyph.measureText("M").coerceAtLeast(1f) }
    val fm = remember(paints) { paints.glyph.fontMetrics }
    val cellHeight = remember(fm) { (fm.bottom - fm.top).coerceAtLeast(1f) }
    val baselineOffset = remember(fm) { -fm.top }

    var cols by remember { mutableIntStateOf(emulator.cols) }
    var rows by remember { mutableIntStateOf(emulator.rows) }

    // Cursor blink — flips every 500ms
    var cursorVisible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            cursorVisible = !cursorVisible
        }
    }

    var scrollAccumPx by remember { mutableFloatStateOf(0f) }
    var flingJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    fun applyScroll(delta: Float): Boolean {
        scrollAccumPx += delta
        val rowDelta = (scrollAccumPx / cellHeight).toInt()
        if (rowDelta == 0) return true
        val before = emulator.scrollOffset
        emulator.scrollOffset = (before + rowDelta).coerceAtLeast(0)
        val applied = emulator.scrollOffset - before
        scrollAccumPx -= applied * cellHeight
        return if (applied != rowDelta) {
            scrollAccumPx = 0f
            false
        } else {
            true
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(TerminalPalette.defaultBackground)
            .onSizeChanged { intSize ->
                val newCols = maxOf(1, (intSize.width / cellWidth).toInt())
                val newRows = maxOf(1, (intSize.height / cellHeight).toInt())
                if (newCols != cols || newRows != rows) {
                    cols = newCols
                    rows = newRows
                    latestOnResize(newCols, newRows)
                }
            }
            // Single unified gesture state machine: tap, vertical scroll + fling, and long-press
            // multi-line drag selection never hijack each other (#70 P1 #10).
            .pointerInput(cellWidth, cellHeight) {
                val tracker = VelocityTracker()
                val touchSlop = viewConfiguration.touchSlop
                val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    flingJob?.cancel()
                    flingJob = null
                    tracker.resetTracking()
                    scrollAccumPx = 0f

                    val pointerId = down.id
                    var lastPos = down.position
                    var totalDx = 0f
                    var totalDy = 0f
                    var gestureMode = 0 // 0=undecided, 1=vertical scroll, 2=long-press selection

                    val earlyDecision = withTimeoutOrNull(longPressTimeoutMs) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: return@withTimeoutOrNull 0
                            if (!change.pressed) {
                                emulator.clearSelectionRect()
                                latestOnTap()
                                return@withTimeoutOrNull 0
                            }
                            val dx = change.position.x - lastPos.x
                            val dy = change.position.y - lastPos.y
                            lastPos = change.position
                            totalDx += dx
                            totalDy += dy
                            if (hypot(totalDx.toDouble(), totalDy.toDouble()) > touchSlop) {
                                change.consume()
                                tracker.addPosition(change.uptimeMillis, change.position)
                                applyScroll(dy)
                                return@withTimeoutOrNull 1
                            }
                        }
                        @Suppress("UNREACHABLE_CODE")
                        0
                    }

                    gestureMode = earlyDecision ?: 2

                    when (gestureMode) {
                        1 -> {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    val velocity = tracker.calculateVelocity().y
                                    flingJob?.cancel()
                                    flingJob = scope.launch {
                                        var lastValue = 0f
                                        AnimationState(initialValue = 0f, initialVelocity = velocity)
                                            .animateDecay(exponentialDecay(frictionMultiplier = 0.15f)) {
                                                val frameDelta = value - lastValue
                                                lastValue = value
                                                if (!applyScroll(frameDelta)) cancelAnimation()
                                            }
                                    }
                                    break
                                }
                                val dy = change.position.y - lastPos.y
                                lastPos = change.position
                                if (dy != 0f) {
                                    change.consume()
                                    tracker.addPosition(change.uptimeMillis, change.position)
                                    applyScroll(dy)
                                }
                            }
                        }
                        2 -> {
                            val startCol = (lastPos.x / cellWidth).toInt().coerceIn(0, (cols - 1).coerceAtLeast(0))
                            val startRow = (lastPos.y / cellHeight).toInt().coerceIn(0, (rows - 1).coerceAtLeast(0))
                            var curCol = startCol
                            var curRow = startRow
                            emulator.setSelectionRect(startCol, startRow, curCol, curRow)
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) {
                                        val selected = emulator.getSelectedText(startCol, startRow, curCol, curRow)
                                        if (selected.isNotBlank()) {
                                            latestOnCopySelection?.invoke(selected)
                                        }
                                        break
                                    }
                                    change.consume()
                                    curCol = (change.position.x / cellWidth).toInt().coerceIn(0, (cols - 1).coerceAtLeast(0))
                                    curRow = (change.position.y / cellHeight).toInt().coerceIn(0, (rows - 1).coerceAtLeast(0))
                                    emulator.setSelectionRect(startCol, startRow, curCol, curRow)
                                }
                            } finally {
                                emulator.clearSelectionRect()
                            }
                        }
                    }
                }
            },
    ) {
        // Read emulator.version inside draw scope so terminal output invalidates draw only (#70 P1 #10).
        @Suppress("UNUSED_EXPRESSION") emulator.version.value

        val lines = emulator.visibleLines()
        val defaultBgArgb = TerminalPalette.defaultBackground.toArgb()

        drawIntoCanvas { canvas ->
            val nc = canvas.nativeCanvas
            for (r in lines.indices) {
                val row = lines[r]
                val y = r * cellHeight
                for (c in row.indices) {
                    val cell = row[c]
                    if (cell.isWideTrailer) continue
                    drawCell(
                        canvas = nc,
                        paints = paints,
                        typefaces = typefaces,
                        defaultBgArgb = defaultBgArgb,
                        cell = cell,
                        x = c * cellWidth,
                        y = y,
                        w = cellWidth,
                        h = cellHeight,
                        baselineOffset = baselineOffset,
                    )
                }
            }

            val sel = emulator.selectionRect.value
            if (sel != null) {
                val (sx, sy, ex, ey) = if (sel[1] < sel[3] || (sel[1] == sel[3] && sel[0] <= sel[2])) {
                    intArrayOf(sel[0], sel[1], sel[2], sel[3])
                } else {
                    intArrayOf(sel[2], sel[3], sel[0], sel[1])
                }.let { listOf(it[0], it[1], it[2], it[3]) }
                for (r in sy..ey) {
                    if (r !in 0 until rows) continue
                    val cStart = if (r == sy) sx else 0
                    val cEnd = if (r == ey) ex + 1 else cols
                    if (cEnd <= cStart) continue
                    nc.drawRect(
                        cStart * cellWidth,
                        r * cellHeight,
                        cEnd * cellWidth,
                        (r + 1) * cellHeight,
                        paints.selection,
                    )
                }
            }

            if (emulator.cursorVisible && cursorVisible) {
                val (cc, cr) = emulator.cursorPos()
                if (emulator.scrollOffset == 0 && cr in 0 until rows && cc in 0 until cols) {
                    val cx = cc * cellWidth
                    val cy = cr * cellHeight
                    when (emulator.cursorShape) {
                        CursorShape.BLOCK -> {
                            nc.drawRect(cx, cy, cx + cellWidth, cy + cellHeight, paints.cursor)
                            val cell = lines.getOrNull(cr)?.getOrNull(cc)
                            if (cell != null && cell.char != ' '.code && cell.char != 0) {
                                val count = Character.toChars(cell.char, paints.charBuf, 0)
                                nc.drawText(paints.charBuf, 0, count, cx, cy + baselineOffset, paints.cursorText)
                            }
                        }
                        CursorShape.UNDERLINE -> {
                            nc.drawRect(
                                cx,
                                cy + cellHeight - cursorStrokePx,
                                cx + cellWidth,
                                cy + cellHeight,
                                paints.cursor,
                            )
                        }
                        CursorShape.BAR -> {
                            nc.drawRect(cx, cy, cx + cursorStrokePx, cy + cellHeight, paints.cursor)
                        }
                    }
                }
            }
        }
    }
}

private fun drawCell(
    canvas: android.graphics.Canvas,
    paints: TerminalRenderPaints,
    typefaces: CachedTypefaces,
    defaultBgArgb: Int,
    cell: TerminalCell,
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    baselineOffset: Float,
) {
    val attrs = cell.attributes
    val inverse = attrs.has(TextAttributes.INVERSE)
    val bold = attrs.has(TextAttributes.BOLD)
    val fgColor = TerminalPalette.resolve(
        if (inverse) cell.background else cell.foreground,
        isForeground = true,
        bold = bold,
    )
    val bgColor = TerminalPalette.resolve(
        if (inverse) cell.foreground else cell.background,
        isForeground = false,
    )
    val cellW = if (cell.width == 2) w * 2 else w

    val bgArgb = bgColor.toArgb()
    if (bgArgb != defaultBgArgb) {
        paints.bg.color = bgArgb
        canvas.drawRect(x, y, x + cellW, y + h, paints.bg)
    }

    val ch = cell.char
    if ((ch == ' '.code || ch == 0) &&
        !attrs.has(TextAttributes.UNDERLINE) &&
        !attrs.has(TextAttributes.STRIKETHROUGH)
    ) {
        return
    }

    val italic = attrs.has(TextAttributes.ITALIC)
    val gp = paints.glyph
    gp.color = fgColor.toArgb()
    gp.isFakeBoldText = bold
    gp.typeface = when {
        bold && italic -> typefaces.boldItalic
        bold -> typefaces.bold
        italic -> typefaces.italic
        else -> typefaces.regular
    }
    gp.isUnderlineText = attrs.has(TextAttributes.UNDERLINE)
    gp.isStrikeThruText = attrs.has(TextAttributes.STRIKETHROUGH)
    gp.alpha = when {
        attrs.has(TextAttributes.HIDDEN) -> 0
        attrs.has(TextAttributes.DIM) -> 128
        else -> 255
    }

    val count = Character.toChars(ch, paints.charBuf, 0)
    canvas.drawText(paints.charBuf, 0, count, x, y + baselineOffset, gp)
}
