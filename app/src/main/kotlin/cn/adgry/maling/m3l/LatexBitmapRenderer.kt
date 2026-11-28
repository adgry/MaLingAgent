package cn.adgry.maling.m3l

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import cn.adgry.maling.latex.core.AjLatexMath
import cn.adgry.maling.latex.core.Insets
import cn.adgry.maling.latex.core.TeXConstants
import cn.adgry.maling.latex.core.TeXFormula
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object LatexBitmapRenderer {
    private const val MaxCacheBytes = 24 * 1024 * 1024
    private const val MaxBitmapDimension = 4096f
    private val initialized = AtomicBoolean(false)
    private val renderLock = Any()

    private val cache = object : LruCache<String, LatexRenderResult>(MaxCacheBytes) {
        override fun sizeOf(key: String, value: LatexRenderResult): Int = value.bitmap.byteCount
    }

    /**
     * Converts pixel size (which already includes Compose density * fontScale * uiScale) into the
     * SP argument expected by [TeXFormula.TeXIconBuilder.setSize], avoiding double application of
     * system `fontScale`.
     */
    internal fun computeTeXSizeSp(textSizePx: Float, density: Float, systemFontScale: Float): Float {
        val denom = (density * systemFontScale.coerceAtLeast(0.5f)).coerceAtLeast(0.5f)
        return textSizePx / denom
    }

    suspend fun render(
        context: Context,
        latex: String,
        textColor: Int,
        textSizePx: Float,
        displayMode: Boolean
    ): LatexRenderResult? = withContext(Dispatchers.Default) {
        val normalized = normalizeLatex(latex)
        if (normalized.isBlank()) return@withContext null
        val density = context.resources.displayMetrics.density
        val systemFontScale = context.resources.configuration.fontScale.takeIf { it > 0f } ?: 1f
        val key = "$textColor:${textSizePx.roundToInt()}:$displayMode:$normalized"
        cache.get(key)?.let { return@withContext it }

        synchronized(renderLock) {
            cache.get(key)?.let { return@withContext it }
            if (initialized.compareAndSet(false, true)) {
                AjLatexMath.init(context.applicationContext)
            }
            AjLatexMath.setColor(textColor)
            val formula = runCatching { TeXFormula(normalized) }.getOrNull() ?: return@withContext null
            val textSizeSp = computeTeXSizeSp(textSizePx, density, systemFontScale)
            val style = if (displayMode) TeXConstants.STYLE_DISPLAY else TeXConstants.STYLE_TEXT
            val icon = formula.createTeXIcon(style, textSizeSp)
            icon.setInsets(Insets(0, 0, 0, 0))

            val sourceWidth = icon.iconWidth
            val sourceHeight = icon.iconHeight
            if (sourceWidth <= 0 || sourceHeight <= 0) return@withContext null
            val scale = min(1f, MaxBitmapDimension / max(sourceWidth, sourceHeight).toFloat())
            val bitmapWidth = max(1, (sourceWidth * scale).roundToInt())
            val bitmapHeight = max(1, (sourceHeight * scale).roundToInt())
            val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.TRANSPARENT)
            canvas.scale(scale, scale)
            icon.paintIcon(canvas, 0, 0)

            val result = LatexRenderResult(
                bitmap = bitmap,
                baselinePx = ((icon.iconHeight - icon.iconDepth) * scale).roundToInt(),
                depthPx = (icon.iconDepth * scale).roundToInt()
            )
            cache.put(key, result)
            result
        }
    }

    fun clear() {
        cache.evictAll()
    }

    private fun normalizeLatex(latex: String): String {
        val trimmed = latex.trim()
        val unwrapped = when {
            trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length > 4 ->
                trimmed.substring(2, trimmed.length - 2).trim()
            trimmed.startsWith("\\[") && trimmed.endsWith("\\]") && trimmed.length > 4 ->
                trimmed.substring(2, trimmed.length - 2).trim()
            trimmed.startsWith("$") && trimmed.endsWith("$") && trimmed.length > 2 ->
                trimmed.substring(1, trimmed.length - 1).trim()
            trimmed.startsWith("\\(") && trimmed.endsWith("\\)") && trimmed.length > 4 ->
                trimmed.substring(2, trimmed.length - 2).trim()
            else -> trimmed
        }
        return unwrapped
    }
}

data class LatexRenderResult(
    val bitmap: Bitmap,
    val baselinePx: Int,
    val depthPx: Int
)
