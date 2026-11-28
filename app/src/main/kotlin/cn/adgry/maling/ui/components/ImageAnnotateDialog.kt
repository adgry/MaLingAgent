package cn.adgry.maling.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt

/** Downscaled integer dimensions (0x0 indicates invalid input). */
data class ScaledSize(val width: Int, val height: Int)

/** Supported lightweight annotation tools. */
enum class AnnotateTool { PEN, RECT }

/** Point normalized to [0f, 1f] relative to the displayed image rect. */
data class NormPoint(val x: Float, val y: Float)

/** Normalized bounding box for rectangle strokes. */
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** Pixel rectangle where the fitted image is rendered inside the preview stage. */
data class ImageDisplayRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    val isValid: Boolean get() = width > 0f && height > 0f
}

/** A single immutable annotation stroke in image-normalized coordinates. */
data class AnnotateStroke(
    val tool: AnnotateTool,
    val colorArgb: Int,
    val strokeWidthRatio: Float,
    val points: List<NormPoint>,
)

/**
 * Pure JVM-testable geometry, stroke state, shortcut parsing, and split-pane helpers
 * for W4-5 (Vision Image Annotator) and W4-6 (Mate 80 Launcher Shortcuts & Split-Pane).
 */
object ImageAnnotateUtils {
    const val DEFAULT_MAX_EDGE = 1600
    const val DEFAULT_JPEG_QUALITY = 88
    const val DEFAULT_STROKE_WIDTH_RATIO = 0.008f
    const val MIN_RECT_NORM_SPAN = 0.005f

    const val COLOR_RED_ARGB: Int = 0xFFFF3B30.toInt()
    const val COLOR_AMBER_ARGB: Int = 0xFFFFCC00.toInt()
    const val COLOR_CYAN_ARGB: Int = 0xFF00E5FF.toInt()
    const val COLOR_GREEN_ARGB: Int = 0xFF34C759.toInt()

    const val ACTION_SHORTCUT_NEW_CHAT = "cn.adgry.maling.shortcut.NEW_CHAT"
    const val ACTION_SHORTCUT_CAMERA = "cn.adgry.maling.shortcut.CAMERA"
    const val ACTION_SHORTCUT_WORKSPACE = "cn.adgry.maling.shortcut.WORKSPACE"
    const val ACTION_SHORTCUT_TERMINAL = "cn.adgry.maling.shortcut.TERMINAL"

    const val ROUTE_NEW_CHAT = "new_chat"
    const val ROUTE_CAMERA = "camera"
    const val ROUTE_WORKSPACE = "workspace"
    const val ROUTE_TERMINAL = "terminal"

    const val SPLIT_PANE_MIN_WIDTH_DP = 840
    const val DEFAULT_SPLIT_CHAT_WEIGHT = 0.55f

    val MARKER_COLORS: List<Pair<String, Int>> = listOf(
        "红色" to COLOR_RED_ARGB,
        "琥珀黄" to COLOR_AMBER_ARGB,
        "青色" to COLOR_CYAN_ARGB,
        "绿色" to COLOR_GREEN_ARGB,
    )

    /**
     * Computes target dimensions capped at [maxEdge] on the longest side while preserving
     * aspect ratio and never upscaling. Guards any `<= 0` input by returning `ScaledSize(0, 0)`.
     */
    fun computeDownscaledSize(
        srcWidth: Int,
        srcHeight: Int,
        maxEdge: Int = DEFAULT_MAX_EDGE,
    ): ScaledSize {
        if (srcWidth <= 0 || srcHeight <= 0 || maxEdge <= 0) return ScaledSize(0, 0)
        val longest = maxOf(srcWidth, srcHeight)
        if (longest <= maxEdge) return ScaledSize(srcWidth, srcHeight)
        val scale = maxEdge.toDouble() / longest.toDouble()
        return if (srcWidth >= srcHeight) {
            val h = (srcHeight * scale).roundToInt().coerceIn(1, maxEdge)
            ScaledSize(maxEdge, h)
        } else {
            val w = (srcWidth * scale).roundToInt().coerceIn(1, maxEdge)
            ScaledSize(w, maxEdge)
        }
    }

    /**
     * Computes a power-of-two [BitmapFactory.Options.inSampleSize] that keeps decoded edges
     * at or above [maxEdge] when possible, avoiding OOM on 50MP photos without sacrificing quality.
     */
    fun computeDecodeInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        maxEdge: Int = DEFAULT_MAX_EDGE,
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxEdge <= 0) return 1
        var sample = 1
        while (srcWidth / (sample * 2) >= maxEdge || srcHeight / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        return sample
    }

    /** Clamps normalized coordinates safely into `0f..1f`, mapping `NaN` to `0f`. */
    fun clampNorm(x: Float, y: Float): NormPoint {
        val cx = if (x.isNaN()) 0f else x.coerceIn(0f, 1f)
        val cy = if (y.isNaN()) 0f else y.coerceIn(0f, 1f)
        return NormPoint(cx, cy)
    }

    /** Computes the centered `ContentScale.Fit` rectangle for an image inside a stage. */
    fun computeImageDisplayRect(
        stageWidth: Float,
        stageHeight: Float,
        imageWidth: Int,
        imageHeight: Int,
    ): ImageDisplayRect {
        if (stageWidth <= 0f || stageHeight <= 0f || imageWidth <= 0 || imageHeight <= 0) {
            return ImageDisplayRect(0f, 0f, 0f, 0f)
        }
        val scale = minOf(stageWidth / imageWidth.toFloat(), stageHeight / imageHeight.toFloat())
        val drawW = imageWidth * scale
        val drawH = imageHeight * scale
        return ImageDisplayRect(
            left = (stageWidth - drawW) / 2f,
            top = (stageHeight - drawH) / 2f,
            width = drawW,
            height = drawH,
        )
    }

    /** Checks whether a stage pixel point falls inside [rect] expanded by [marginPx]. */
    fun isPointNearRect(
        offsetX: Float,
        offsetY: Float,
        rect: ImageDisplayRect,
        marginPx: Float = 0f,
    ): Boolean {
        if (!rect.isValid || offsetX.isNaN() || offsetY.isNaN()) return false
        val m = marginPx.coerceAtLeast(0f)
        return offsetX in (rect.left - m)..(rect.right + m) &&
            offsetY in (rect.top - m)..(rect.bottom + m)
    }

    /** Converts a stage pixel position into a clamped normalized [NormPoint] on [rect]. */
    fun stageOffsetToNorm(
        offsetX: Float,
        offsetY: Float,
        rect: ImageDisplayRect,
    ): NormPoint? {
        if (!rect.isValid) return null
        return clampNorm(
            x = (offsetX - rect.left) / rect.width,
            y = (offsetY - rect.top) / rect.height,
        )
    }

    /** Computes stroke width in pixels identically for preview and final bitmap export. */
    fun computeStrokeWidthPx(
        width: Float,
        height: Float,
        strokeWidthRatio: Float = DEFAULT_STROKE_WIDTH_RATIO,
    ): Float {
        val base = minOf(width, height).coerceAtLeast(1f)
        val safeRatio = if (strokeWidthRatio.isNaN() || strokeWidthRatio <= 0f) {
            DEFAULT_STROKE_WIDTH_RATIO
        } else {
            strokeWidthRatio.coerceIn(0.001f, 0.1f)
        }
        return (base * safeRatio).coerceAtLeast(2f)
    }

    /** Appends a normalized drag sample to [stroke], deduplicating tiny jitter on PEN strokes. */
    fun appendPoint(
        stroke: AnnotateStroke,
        point: NormPoint,
        minDelta: Float = 0.002f,
    ): AnnotateStroke {
        val clamped = clampNorm(point.x, point.y)
        return when (stroke.tool) {
            AnnotateTool.PEN -> {
                val last = stroke.points.lastOrNull()
                if (last != null) {
                    val dx = clamped.x - last.x
                    val dy = clamped.y - last.y
                    if (dx * dx + dy * dy < minDelta * minDelta) return stroke
                }
                stroke.copy(points = stroke.points + clamped)
            }
            AnnotateTool.RECT -> {
                val start = stroke.points.firstOrNull() ?: clamped
                stroke.copy(points = listOf(start, clamped))
            }
        }
    }

    /** Returns normalized non-inverted bounds for a [AnnotateTool.RECT] stroke, or `null`. */
    fun normalizedRectBounds(stroke: AnnotateStroke): NormRect? {
        if (stroke.tool != AnnotateTool.RECT || stroke.points.size < 2) return null
        val a = stroke.points.first()
        val b = stroke.points.last()
        return NormRect(
            left = minOf(a.x, b.x),
            top = minOf(a.y, b.y),
            right = maxOf(a.x, b.x),
            bottom = maxOf(a.y, b.y),
        )
    }

    /** Returns true when a completed stroke has enough geometry to keep in the undo stack. */
    fun isStrokeDrawable(stroke: AnnotateStroke): Boolean = when (stroke.tool) {
        AnnotateTool.PEN -> stroke.points.isNotEmpty()
        AnnotateTool.RECT -> {
            val bounds = normalizedRectBounds(stroke)
            bounds != null && (bounds.width >= MIN_RECT_NORM_SPAN || bounds.height >= MIN_RECT_NORM_SPAN)
        }
    }

    /** Pops the most recent stroke, returning the list unchanged when empty. */
    fun undoLastStroke(strokes: List<AnnotateStroke>): List<AnnotateStroke> =
        if (strokes.isEmpty()) strokes else strokes.dropLast(1)

    /** Returns an empty stroke list. */
    fun clearStrokes(): List<AnnotateStroke> = emptyList()

    /** Builds the sibling JPEG output file `annotated_<timestampMs>.jpg` next to [sourceFile]. */
    fun buildAnnotatedSiblingFile(
        sourceFile: File,
        timestampMs: Long = System.currentTimeMillis(),
    ): File {
        val fileName = "annotated_${timestampMs}.jpg"
        val parent = sourceFile.parentFile
        return if (parent != null) File(parent, fileName) else File(fileName)
    }

    /**
     * Maps static launcher shortcut Intent actions declared in `res/xml/shortcuts.xml`
     * to canonical internal route keys (`new_chat`, `camera`, `workspace`, `terminal`).
     */
    fun parseShortcutAction(action: String?): String? = when (action) {
        ACTION_SHORTCUT_NEW_CHAT -> ROUTE_NEW_CHAT
        ACTION_SHORTCUT_CAMERA -> ROUTE_CAMERA
        ACTION_SHORTCUT_WORKSPACE -> ROUTE_WORKSPACE
        ACTION_SHORTCUT_TERMINAL -> ROUTE_TERMINAL
        else -> null
    }

    /** W4-6 Mate 80 landscape/multi-window helper: returns true when dual-pane width is met. */
    fun supportsSplitPane(screenWidthDp: Int): Boolean = screenWidthDp >= SPLIT_PANE_MIN_WIDTH_DP

    /**
     * W4-6 Mate 80 split-pane ratio helper: returns `(chatWeight, sidePaneWeight)` when
     * [splitEnabled] is active on an expanded screen (`>= 840dp`), or `null` for single-pane.
     */
    fun computeSplitPaneRatios(
        screenWidthDp: Int,
        splitEnabled: Boolean,
        chatWeight: Float = DEFAULT_SPLIT_CHAT_WEIGHT,
    ): Pair<Float, Float>? {
        if (!splitEnabled || !supportsSplitPane(screenWidthDp)) return null
        val safeChat = if (chatWeight.isNaN()) DEFAULT_SPLIT_CHAT_WEIGHT else chatWeight.coerceIn(0.35f, 0.75f)
        return safeChat to (1f - safeChat)
    }
}

private sealed interface AnnotateLoadState {
    data object Loading : AnnotateLoadState
    data class Ready(val bitmap: Bitmap) : AnnotateLoadState
    data class Error(val message: String) : AnnotateLoadState
}

/**
 * W4-5 Pure-Compose lightweight image pre-send annotator dialog.
 *
 * - Decodes [sourceFile] off the main thread with EXIF orientation correction and `<= 1600px` cap
 *   so 50MP Mate 80 camera photos never OOM.
 * - Supports freehand pen (`PEN`) and highlight box (`RECT`) in 4 high-visibility colors,
 *   plus Undo, Clear, and JPEG (quality 88) export to a sibling `annotated_<ts>.jpg` file.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageAnnotateDialog(
    sourceFile: File,
    onSaveAnnotated: (File) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f

    var selectedTool by remember { mutableStateOf(AnnotateTool.PEN) }
    var selectedColorArgb by remember { mutableIntStateOf(ImageAnnotateUtils.COLOR_RED_ARGB) }
    var strokes by remember(sourceFile.absolutePath) { mutableStateOf<List<AnnotateStroke>>(emptyList()) }
    var activeStroke by remember(sourceFile.absolutePath) { mutableStateOf<AnnotateStroke?>(null) }
    var strokeEpoch by remember(sourceFile.absolutePath) { mutableIntStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }

    val loadState by produceState<AnnotateLoadState>(
        initialValue = AnnotateLoadState.Loading,
        sourceFile.absolutePath,
    ) {
        value = withContext(Dispatchers.IO) {
            try {
                val bmp = decodeBoundedAnnotatedBitmap(sourceFile, ImageAnnotateUtils.DEFAULT_MAX_EDGE)
                if (bmp != null) {
                    AnnotateLoadState.Ready(bmp)
                } else {
                    AnnotateLoadState.Error("无法解析图片文件，请确认文件未损坏")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                AnnotateLoadState.Error("加载图片失败：${err.message ?: "未知错误"}")
            }
        }
    }

    val loadedBitmap = (loadState as? AnnotateLoadState.Ready)?.bitmap

    fun handleSave() {
        val baseBitmap = loadedBitmap ?: return
        if (isSaving) return
        val snapshotStrokes = strokes
        if (snapshotStrokes.isEmpty()) {
            onSaveAnnotated(sourceFile)
            return
        }
        isSaving = true
        scope.launch {
            val exportResult = withContext(Dispatchers.IO) {
                try {
                    Result.success(exportAnnotatedBitmap(sourceFile, baseBitmap, snapshotStrokes))
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    Result.failure(err)
                }
            }
            isSaving = false
            exportResult.onSuccess { outFile ->
                onSaveAnnotated(outFile)
            }.onFailure { err ->
                Toast.makeText(
                    context,
                    "保存标注图片失败：${err.message ?: "未知错误"}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // Light/Dark system bar hygiene: match bar icon contrast to theme surface & remove grey scrim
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
                topBar = {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(
                                onClick = onDismiss,
                                enabled = !isSaving,
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "取消")
                            }
                        },
                        title = {
                            Column {
                                Text(
                                    text = "图片标注",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = when {
                                    loadedBitmap == null -> sourceFile.name
                                    strokes.isEmpty() -> "${loadedBitmap.width}×${loadedBitmap.height} · 拖动画面圈画重点"
                                    else -> "${loadedBitmap.width}×${loadedBitmap.height} · 已标注 ${strokes.size} 处"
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
                },
                bottomBar = {
                    AnnotateBottomToolbar(
                        selectedTool = selectedTool,
                        selectedColorArgb = selectedColorArgb,
                        canUndo = strokes.isNotEmpty() && !isSaving,
                        canClear = strokes.isNotEmpty() && !isSaving,
                        canSave = loadedBitmap != null && !isSaving,
                        isSaving = isSaving,
                        onSelectTool = { selectedTool = it },
                        onSelectColor = { selectedColorArgb = it },
                        onUndo = {
                            strokeEpoch++
                            activeStroke = null
                            strokes = ImageAnnotateUtils.undoLastStroke(strokes)
                        },
                        onClear = {
                            strokeEpoch++
                            activeStroke = null
                            strokes = ImageAnnotateUtils.clearStrokes()
                        },
                        onSave = { handleSave() },
                    )
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .background(Color(0xFF0E1014)),
                    contentAlignment = Alignment.Center,
                ) {
                    when (val state = loadState) {
                        AnnotateLoadState.Loading -> {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(color = Color.White)
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "正在加载图片…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFB8C0CC),
                                )
                            }
                        }
                        is AnnotateLoadState.Error -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = Color(0xFFFFCC00),
                                    modifier = Modifier.size(40.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = state.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color(0xFFE2E8F0),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        is AnnotateLoadState.Ready -> {
                            val bmp = state.bitmap
                            val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                            var stageSize by remember { mutableStateOf(IntSize.Zero) }
                            val imageRect = remember(stageSize, bmp.width, bmp.height) {
                                ImageAnnotateUtils.computeImageDisplayRect(
                                    stageWidth = stageSize.width.toFloat(),
                                    stageHeight = stageSize.height.toFloat(),
                                    imageWidth = bmp.width,
                                    imageHeight = bmp.height,
                                )
                            }
                            val cachedCompletedStrokes = remember(strokes, imageRect) {
                                if (!imageRect.isValid) {
                                    emptyList()
                                } else {
                                    strokes.map { stroke ->
                                        val penPath = if (stroke.tool == AnnotateTool.PEN && stroke.points.size >= 2) {
                                            buildComposePenPath(stroke.points, imageRect)
                                        } else {
                                            null
                                        }
                                        CachedComposeStroke(stroke = stroke, penPath = penPath)
                                    }
                                }
                            }
                            val edgeMarginPx = with(density) { 24.dp.toPx() }
                            val latestTool by rememberUpdatedState(selectedTool)
                            val latestColor by rememberUpdatedState(selectedColorArgb)
                            val latestRect by rememberUpdatedState(imageRect)
                            val latestSaving by rememberUpdatedState(isSaving)
                            val latestEpoch by rememberUpdatedState(strokeEpoch)

                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .onSizeChanged { stageSize = it }
                                    .pointerInput(bmp) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = true)
                                            if (latestSaving) return@awaitEachGesture
                                            val gestureEpoch = latestEpoch
                                            val rect = latestRect
                                            if (!ImageAnnotateUtils.isPointNearRect(
                                                    down.position.x,
                                                    down.position.y,
                                                    rect,
                                                    edgeMarginPx,
                                                )
                                            ) {
                                                return@awaitEachGesture
                                            }
                                            val startPt = ImageAnnotateUtils.stageOffsetToNorm(
                                                down.position.x,
                                                down.position.y,
                                                rect,
                                            ) ?: return@awaitEachGesture
                                            down.consume()

                                            var current = AnnotateStroke(
                                                tool = latestTool,
                                                colorArgb = latestColor,
                                                strokeWidthRatio = ImageAnnotateUtils.DEFAULT_STROKE_WIDTH_RATIO,
                                                points = listOf(startPt),
                                            )
                                            activeStroke = current

                                            var aborted = false
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                if (latestEpoch != gestureEpoch || latestSaving) {
                                                    aborted = true
                                                    break
                                                }
                                                val change = event.changes.firstOrNull { it.id == down.id }
                                                if (change == null || !change.pressed) break
                                                if (change.positionChanged()) {
                                                    change.consume()
                                                    val nextPt = ImageAnnotateUtils.stageOffsetToNorm(
                                                        change.position.x,
                                                        change.position.y,
                                                        latestRect,
                                                    )
                                                    if (nextPt != null) {
                                                        current = ImageAnnotateUtils.appendPoint(current, nextPt)
                                                        activeStroke = current
                                                    }
                                                }
                                            }

                                            if (latestEpoch == gestureEpoch) {
                                                activeStroke = null
                                                if (!aborted && ImageAnnotateUtils.isStrokeDrawable(current)) {
                                                    strokes = strokes + current
                                                }
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    bitmap = imageBitmap,
                                    contentDescription = sourceFile.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    if (!imageRect.isValid) return@Canvas
                                    clipRect(
                                        left = imageRect.left,
                                        top = imageRect.top,
                                        right = imageRect.right,
                                        bottom = imageRect.bottom,
                                    ) {
                                        cachedCompletedStrokes.forEach { cached ->
                                            drawStrokeOnComposeCanvas(
                                                stroke = cached.stroke,
                                                rect = imageRect,
                                                cachedPenPath = cached.penPath,
                                            )
                                        }
                                        activeStroke?.let { current ->
                                            drawStrokeOnComposeCanvas(current, imageRect)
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

@Composable
private fun AnnotateBottomToolbar(
    selectedTool: AnnotateTool,
    selectedColorArgb: Int,
    canUndo: Boolean,
    canClear: Boolean,
    canSave: Boolean,
    isSaving: Boolean,
    onSelectTool: (AnnotateTool) -> Unit,
    onSelectColor: (Int) -> Unit,
    onUndo: () -> Unit,
    onClear: () -> Unit,
    onSave: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Row 1: Tool switch (画笔 / 方框) + 4 high-visibility marker colors
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToolPillButton(
                            label = "画笔",
                            selected = selectedTool == AnnotateTool.PEN,
                            enabled = !isSaving,
                            onClick = { onSelectTool(AnnotateTool.PEN) },
                            icon = {
                                Icon(
                                    imageVector = Icons.Filled.Brush,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                        ToolPillButton(
                            label = "方框",
                            selected = selectedTool == AnnotateTool.RECT,
                            enabled = !isSaving,
                            onClick = { onSelectTool(AnnotateTool.RECT) },
                            icon = {
                                Icon(
                                    imageVector = Icons.Filled.CropSquare,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ImageAnnotateUtils.MARKER_COLORS.forEach { (label, argb) ->
                            val isSelected = selectedColorArgb == argb
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .semantics {
                                        contentDescription = label
                                        selected = isSelected
                                    }
                                    .clickable(enabled = !isSaving, role = Role.RadioButton) {
                                        onSelectColor(argb)
                                    }
                                    .then(
                                        if (isSelected) {
                                            Modifier.border(
                                                width = 2.dp,
                                                color = MaterialTheme.colorScheme.primary,
                                                shape = CircleShape,
                                            )
                                        } else {
                                            Modifier.border(
                                                width = 1.dp,
                                                color = MaterialTheme.colorScheme.outlineVariant,
                                                shape = CircleShape,
                                            )
                                        },
                                    ),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(if (isSelected) 20.dp else 22.dp)
                                        .clip(CircleShape)
                                        .background(Color(argb)),
                                )
                            }
                        }
                    }
                }

                // Row 2: Undo / Clear / Complete
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TextButton(
                        onClick = onUndo,
                        enabled = canUndo,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Undo,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "撤销",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(
                        onClick = onClear,
                        enabled = canClear,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "清空",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = onSave,
                        enabled = canSave,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "导出中…",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "完成标注",
                                style = MaterialTheme.typography.labelLarge,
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
}

@Composable
private fun ToolPillButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            icon()
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private data class CachedComposeStroke(
    val stroke: AnnotateStroke,
    val penPath: Path?,
)

private fun buildComposePenPath(
    pts: List<NormPoint>,
    rect: ImageDisplayRect,
): Path = Path().apply {
    val firstX = rect.left + pts[0].x * rect.width
    val firstY = rect.top + pts[0].y * rect.height
    moveTo(firstX, firstY)
    if (pts.size == 2) {
        lineTo(rect.left + pts[1].x * rect.width, rect.top + pts[1].y * rect.height)
    } else {
        for (i in 1 until pts.size) {
            val prevX = rect.left + pts[i - 1].x * rect.width
            val prevY = rect.top + pts[i - 1].y * rect.height
            val curX = rect.left + pts[i].x * rect.width
            val curY = rect.top + pts[i].y * rect.height
            val midX = (prevX + curX) / 2f
            val midY = (prevY + curY) / 2f
            quadraticTo(prevX, prevY, midX, midY)
        }
        val last = pts.last()
        lineTo(rect.left + last.x * rect.width, rect.top + last.y * rect.height)
    }
}

private fun DrawScope.drawStrokeOnComposeCanvas(
    stroke: AnnotateStroke,
    rect: ImageDisplayRect,
    cachedPenPath: Path? = null,
) {
    if (stroke.points.isEmpty() || !rect.isValid) return
    val strokeWidth = ImageAnnotateUtils.computeStrokeWidthPx(
        width = rect.width,
        height = rect.height,
        strokeWidthRatio = stroke.strokeWidthRatio,
    )
    val color = Color(stroke.colorArgb)
    when (stroke.tool) {
        AnnotateTool.PEN -> {
            val pts = stroke.points
            if (pts.size == 1) {
                val p = pts[0]
                drawCircle(
                    color = color,
                    radius = strokeWidth / 2f,
                    center = Offset(rect.left + p.x * rect.width, rect.top + p.y * rect.height),
                    style = Fill,
                )
                return
            }
            val path = cachedPenPath ?: buildComposePenPath(pts, rect)
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = strokeWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
        AnnotateTool.RECT -> {
            val bounds = ImageAnnotateUtils.normalizedRectBounds(stroke) ?: return
            val left = rect.left + bounds.left * rect.width
            val top = rect.top + bounds.top * rect.height
            val width = abs(bounds.width * rect.width)
            val height = abs(bounds.height * rect.height)
            if (width < 1f && height < 1f) return
            val radius = strokeWidth * 0.75f
            drawRoundRect(
                color = color.copy(alpha = 0.102f),
                topLeft = Offset(left, top),
                size = Size(width, height),
                cornerRadius = CornerRadius(radius, radius),
                style = Fill,
            )
            drawRoundRect(
                color = color,
                topLeft = Offset(left, top),
                size = Size(width, height),
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(
                    width = strokeWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

private fun drawStrokesOnAndroidCanvas(
    canvas: android.graphics.Canvas,
    width: Float,
    height: Float,
    strokes: List<AnnotateStroke>,
) {
    if (width <= 0f || height <= 0f || strokes.isEmpty()) return
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    val path = android.graphics.Path()
    val rectF = RectF()

    strokes.forEach { stroke ->
        if (stroke.points.isEmpty()) return@forEach
        val strokeWidth = ImageAnnotateUtils.computeStrokeWidthPx(
            width = width,
            height = height,
            strokeWidthRatio = stroke.strokeWidthRatio,
        )
        when (stroke.tool) {
            AnnotateTool.PEN -> {
                val pts = stroke.points
                if (pts.size == 1) {
                    fillPaint.color = stroke.colorArgb
                    canvas.drawCircle(
                        pts[0].x * width,
                        pts[0].y * height,
                        strokeWidth / 2f,
                        fillPaint,
                    )
                } else {
                    path.reset()
                    path.moveTo(pts[0].x * width, pts[0].y * height)
                    if (pts.size == 2) {
                        path.lineTo(pts[1].x * width, pts[1].y * height)
                    } else {
                        for (i in 1 until pts.size) {
                            val prevX = pts[i - 1].x * width
                            val prevY = pts[i - 1].y * height
                            val curX = pts[i].x * width
                            val curY = pts[i].y * height
                            path.quadTo(prevX, prevY, (prevX + curX) / 2f, (prevY + curY) / 2f)
                        }
                        val last = pts.last()
                        path.lineTo(last.x * width, last.y * height)
                    }
                    strokePaint.color = stroke.colorArgb
                    strokePaint.strokeWidth = strokeWidth
                    canvas.drawPath(path, strokePaint)
                }
            }
            AnnotateTool.RECT -> {
                val bounds = ImageAnnotateUtils.normalizedRectBounds(stroke) ?: return@forEach
                rectF.set(
                    bounds.left * width,
                    bounds.top * height,
                    bounds.right * width,
                    bounds.bottom * height,
                )
                if (rectF.width() < 1f && rectF.height() < 1f) return@forEach
                val radius = strokeWidth * 0.75f
                fillPaint.color = (stroke.colorArgb and 0x00FFFFFF) or (0x1A shl 24)
                canvas.drawRoundRect(rectF, radius, radius, fillPaint)
                strokePaint.color = stroke.colorArgb
                strokePaint.strokeWidth = strokeWidth
                canvas.drawRoundRect(rectF, radius, radius, strokePaint)
            }
        }
    }
}

private fun decodeBoundedAnnotatedBitmap(file: File, maxEdge: Int): Bitmap? {
    if (!file.exists() || !file.isFile) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val sampleSize = ImageAnnotateUtils.computeDecodeInSampleSize(
        srcWidth = bounds.outWidth,
        srcHeight = bounds.outHeight,
        maxEdge = maxEdge,
    )
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    var current = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

    val orientation = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    val matrix = Matrix()
    val needsTransform = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> {
            matrix.postRotate(90f)
            true
        }
        ExifInterface.ORIENTATION_ROTATE_180 -> {
            matrix.postRotate(180f)
            true
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> {
            matrix.postRotate(270f)
            true
        }
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
            matrix.postScale(-1f, 1f)
            true
        }
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
            matrix.postScale(1f, -1f)
            true
        }
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.postScale(-1f, 1f)
            true
        }
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.postScale(-1f, 1f)
            true
        }
        else -> false
    }

    if (needsTransform) {
        val oriented = runCatching {
            Bitmap.createBitmap(current, 0, 0, current.width, current.height, matrix, true)
        }.getOrNull()
        if (oriented != null && oriented !== current) {
            current.recycle()
            current = oriented
        }
    }

    val target = ImageAnnotateUtils.computeDownscaledSize(current.width, current.height, maxEdge)
    if (target.width > 0 && target.height > 0 && (current.width > target.width || current.height > target.height)) {
        val scaled = Bitmap.createScaledBitmap(current, target.width, target.height, true)
        if (scaled !== current) {
            current.recycle()
            current = scaled
        }
    }
    return current
}

private fun exportAnnotatedBitmap(
    sourceFile: File,
    baseBitmap: Bitmap,
    strokes: List<AnnotateStroke>,
): File {
    val target = ImageAnnotateUtils.computeDownscaledSize(
        srcWidth = baseBitmap.width,
        srcHeight = baseBitmap.height,
        maxEdge = ImageAnnotateUtils.DEFAULT_MAX_EDGE,
    )
    if (target.width <= 0 || target.height <= 0) {
        throw IOException("无效的图片尺寸")
    }

    val ts = System.currentTimeMillis()
    var outFile = ImageAnnotateUtils.buildAnnotatedSiblingFile(sourceFile, ts)
    if (outFile.exists()) {
        val parent = sourceFile.parentFile
        val uniqueName = "annotated_${ts}_${System.nanoTime() % 10000L}.jpg"
        outFile = if (parent != null) File(parent, uniqueName) else File(uniqueName)
    }
    outFile.parentFile?.mkdirs()

    var exportBitmap: Bitmap? = null
    var scaledSrc: Bitmap? = null
    var writeSucceeded = false
    try {
        val drawSource = if (baseBitmap.width != target.width || baseBitmap.height != target.height) {
            Bitmap.createScaledBitmap(baseBitmap, target.width, target.height, true).also {
                if (it !== baseBitmap) scaledSrc = it
            }
        } else {
            baseBitmap
        }
        exportBitmap = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(exportBitmap)
        if (drawSource.hasAlpha()) {
            canvas.drawColor(android.graphics.Color.WHITE)
        }
        canvas.drawBitmap(drawSource, 0f, 0f, null)
        drawStrokesOnAndroidCanvas(canvas, target.width.toFloat(), target.height.toFloat(), strokes)

        FileOutputStream(outFile).use { fos ->
            val ok = exportBitmap.compress(
                Bitmap.CompressFormat.JPEG,
                ImageAnnotateUtils.DEFAULT_JPEG_QUALITY,
                fos,
            )
            if (!ok) throw IOException("JPEG 编码失败")
            fos.flush()
        }
        writeSucceeded = true
        return outFile
    } finally {
        if (scaledSrc != null && !scaledSrc!!.isRecycled) {
            scaledSrc!!.recycle()
        }
        if (exportBitmap != null && !exportBitmap!!.isRecycled) {
            exportBitmap!!.recycle()
        }
        if (!writeSucceeded && outFile.exists()) {
            runCatching { outFile.delete() }
        }
    }
}
