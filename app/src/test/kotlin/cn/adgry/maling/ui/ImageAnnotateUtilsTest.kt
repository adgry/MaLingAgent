package cn.adgry.maling.ui

import cn.adgry.maling.ui.components.AnnotateStroke
import cn.adgry.maling.ui.components.AnnotateTool
import cn.adgry.maling.ui.components.ImageAnnotateUtils
import cn.adgry.maling.ui.components.NormPoint
import cn.adgry.maling.ui.components.NormRect
import cn.adgry.maling.ui.components.ScaledSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ImageAnnotateUtilsTest {

    // ============ computeDownscaledSize ============

    @Test
    fun computeDownscaledSizeScalesLandscapeAndPortraitPreservingAspectRatio() {
        // 50MP Mate 80 landscape photo (4:3)
        assertEquals(ScaledSize(1600, 1200), ImageAnnotateUtils.computeDownscaledSize(8192, 6144))
        // 4:3 portrait photo
        assertEquals(ScaledSize(1200, 1600), ImageAnnotateUtils.computeDownscaledSize(6144, 8192))
        // 16:9 landscape
        assertEquals(ScaledSize(1600, 900), ImageAnnotateUtils.computeDownscaledSize(3840, 2160))
        // Square
        assertEquals(ScaledSize(1600, 1600), ImageAnnotateUtils.computeDownscaledSize(3200, 3200))
        // Custom maxEdge
        assertEquals(ScaledSize(400, 200), ImageAnnotateUtils.computeDownscaledSize(1000, 500, maxEdge = 400))
    }

    @Test
    fun computeDownscaledSizeNeverUpscalesSmallOrExactImages() {
        assertEquals(ScaledSize(800, 600), ImageAnnotateUtils.computeDownscaledSize(800, 600))
        assertEquals(ScaledSize(1600, 1200), ImageAnnotateUtils.computeDownscaledSize(1600, 1200))
        assertEquals(ScaledSize(1200, 1600), ImageAnnotateUtils.computeDownscaledSize(1200, 1600))
        assertEquals(ScaledSize(1, 1), ImageAnnotateUtils.computeDownscaledSize(1, 1))
    }

    @Test
    fun computeDownscaledSizeHandlesExtremeAspectRatiosWithoutCollapsingToZero() {
        assertEquals(ScaledSize(1600, 1), ImageAnnotateUtils.computeDownscaledSize(20_000, 10))
        assertEquals(ScaledSize(1, 1600), ImageAnnotateUtils.computeDownscaledSize(10, 20_000))
        assertEquals(ScaledSize(1600, 1), ImageAnnotateUtils.computeDownscaledSize(100_000, 1))
        assertEquals(ScaledSize(1, 1600), ImageAnnotateUtils.computeDownscaledSize(1, 100_000))
    }

    @Test
    fun computeDownscaledSizeGuardsZeroAndNegativeInputs() {
        assertEquals(ScaledSize(0, 0), ImageAnnotateUtils.computeDownscaledSize(0, 1000))
        assertEquals(ScaledSize(0, 0), ImageAnnotateUtils.computeDownscaledSize(1000, 0))
        assertEquals(ScaledSize(0, 0), ImageAnnotateUtils.computeDownscaledSize(-800, 600))
        assertEquals(ScaledSize(0, 0), ImageAnnotateUtils.computeDownscaledSize(800, -600))
        assertEquals(ScaledSize(0, 0), ImageAnnotateUtils.computeDownscaledSize(0, 0))
        assertEquals(ScaledSize(0, 0), ImageAnnotateUtils.computeDownscaledSize(1000, 1000, maxEdge = 0))
        assertEquals(ScaledSize(0, 0), ImageAnnotateUtils.computeDownscaledSize(1000, 1000, maxEdge = -1600))
    }

    @Test
    fun computeDecodeInSampleSizeAvoidsOomAndPreservesDetail() {
        assertEquals(1, ImageAnnotateUtils.computeDecodeInSampleSize(800, 600, maxEdge = 1600))
        assertEquals(1, ImageAnnotateUtils.computeDecodeInSampleSize(2000, 1500, maxEdge = 1600))
        assertEquals(2, ImageAnnotateUtils.computeDecodeInSampleSize(3200, 2400, maxEdge = 1600))
        assertEquals(4, ImageAnnotateUtils.computeDecodeInSampleSize(8192, 6144, maxEdge = 1600))
        assertEquals(1, ImageAnnotateUtils.computeDecodeInSampleSize(0, 1000, maxEdge = 1600))
        assertEquals(1, ImageAnnotateUtils.computeDecodeInSampleSize(1000, 1000, maxEdge = 0))
    }

    // ============ clampNorm & Coordinate Mapping ============

    @Test
    fun clampNormClampsOutOfRangeAndNonFiniteValues() {
        assertEquals(NormPoint(0.25f, 0.75f), ImageAnnotateUtils.clampNorm(0.25f, 0.75f))
        assertEquals(NormPoint(0f, 1f), ImageAnnotateUtils.clampNorm(-0.5f, 1.5f))
        assertEquals(NormPoint(0f, 0f), ImageAnnotateUtils.clampNorm(Float.NaN, Float.NEGATIVE_INFINITY))
        assertEquals(NormPoint(1f, 0f), ImageAnnotateUtils.clampNorm(Float.POSITIVE_INFINITY, Float.NaN))
    }

    @Test
    fun computeImageDisplayRectAndStageOffsetMapAccurately() {
        // Landscape 1600x800 photo fitted inside portrait 1000x2000 stage -> draw 1000x500 centered at y=750
        val rect = ImageAnnotateUtils.computeImageDisplayRect(1000f, 2000f, 1600, 800)
        assertTrue(rect.isValid)
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(750f, rect.top, 0.01f)
        assertEquals(1000f, rect.width, 0.01f)
        assertEquals(500f, rect.height, 0.01f)

        val center = ImageAnnotateUtils.stageOffsetToNorm(500f, 1000f, rect)
        assertNotNull(center)
        assertEquals(0.5f, center!!.x, 0.001f)
        assertEquals(0.5f, center.y, 0.001f)

        // Points dragged past the image border clamp smoothly to 0..1
        val topLeftClamp = ImageAnnotateUtils.stageOffsetToNorm(-40f, 100f, rect)
        assertEquals(NormPoint(0f, 0f), topLeftClamp)
        val bottomRightClamp = ImageAnnotateUtils.stageOffsetToNorm(1200f, 1900f, rect)
        assertEquals(NormPoint(1f, 1f), bottomRightClamp)

        assertTrue(ImageAnnotateUtils.isPointNearRect(500f, 740f, rect, marginPx = 20f))
        assertFalse(ImageAnnotateUtils.isPointNearRect(500f, 100f, rect, marginPx = 20f))

        // Invalid stage or image yields invalid rect and null norm mapping
        val invalid = ImageAnnotateUtils.computeImageDisplayRect(0f, 1000f, 1600, 800)
        assertFalse(invalid.isValid)
        assertNull(ImageAnnotateUtils.stageOffsetToNorm(10f, 10f, invalid))
    }

    // ============ AnnotateStroke State ============

    @Test
    fun penStrokeAppendsDistinctPointsAndFiltersTinyJitter() {
        val initial = AnnotateStroke(
            tool = AnnotateTool.PEN,
            colorArgb = ImageAnnotateUtils.COLOR_RED_ARGB,
            strokeWidthRatio = ImageAnnotateUtils.DEFAULT_STROKE_WIDTH_RATIO,
            points = listOf(NormPoint(0.1f, 0.2f)),
        )
        assertTrue(ImageAnnotateUtils.isStrokeDrawable(initial))

        // Tiny jitter (< 0.002) is ignored
        val afterJitter = ImageAnnotateUtils.appendPoint(initial, NormPoint(0.1005f, 0.2005f))
        assertEquals(1, afterJitter.points.size)

        // Meaningful movement is appended and clamped
        val afterMove = ImageAnnotateUtils.appendPoint(afterJitter, NormPoint(1.2f, -0.3f))
        assertEquals(2, afterMove.points.size)
        assertEquals(NormPoint(1f, 0f), afterMove.points.last())
    }

    @Test
    fun rectStrokeNormalizesBoundsInAllDragDirections() {
        val start = AnnotateStroke(
            tool = AnnotateTool.RECT,
            colorArgb = ImageAnnotateUtils.COLOR_CYAN_ARGB,
            strokeWidthRatio = ImageAnnotateUtils.DEFAULT_STROKE_WIDTH_RATIO,
            points = listOf(NormPoint(0.8f, 0.7f)),
        )
        assertFalse(ImageAnnotateUtils.isStrokeDrawable(start))
        assertNull(ImageAnnotateUtils.normalizedRectBounds(start))

        // Drag bottom-right toward top-left
        val dragged = ImageAnnotateUtils.appendPoint(start, NormPoint(0.2f, 0.3f))
        assertEquals(2, dragged.points.size)
        assertTrue(ImageAnnotateUtils.isStrokeDrawable(dragged))
        assertEquals(NormRect(0.2f, 0.3f, 0.8f, 0.7f), ImageAnnotateUtils.normalizedRectBounds(dragged))

        // Updating drag replaces end point rather than growing list
        val moved = ImageAnnotateUtils.appendPoint(dragged, NormPoint(0.9f, 0.1f))
        assertEquals(2, moved.points.size)
        assertEquals(NormRect(0.8f, 0.1f, 0.9f, 0.7f), ImageAnnotateUtils.normalizedRectBounds(moved))

        // Degenerate micro-tap box is rejected
        val micro = ImageAnnotateUtils.appendPoint(start, NormPoint(0.801f, 0.701f))
        assertFalse(ImageAnnotateUtils.isStrokeDrawable(micro))
    }

    @Test
    fun undoAndClearStrokeStacksAndSiblingFileNaming() {
        val s1 = AnnotateStroke(AnnotateTool.PEN, ImageAnnotateUtils.COLOR_RED_ARGB, 0.008f, listOf(NormPoint(0.1f, 0.1f)))
        val s2 = AnnotateStroke(AnnotateTool.RECT, ImageAnnotateUtils.COLOR_AMBER_ARGB, 0.008f, listOf(NormPoint(0.2f, 0.2f), NormPoint(0.5f, 0.5f)))

        val list = listOf(s1, s2)
        val afterUndo1 = ImageAnnotateUtils.undoLastStroke(list)
        assertEquals(listOf(s1), afterUndo1)
        val afterUndo2 = ImageAnnotateUtils.undoLastStroke(afterUndo1)
        assertTrue(afterUndo2.isEmpty())
        // Undo on empty list is a safe no-op
        assertTrue(ImageAnnotateUtils.undoLastStroke(afterUndo2).isEmpty())
        assertTrue(ImageAnnotateUtils.clearStrokes().isEmpty())

        // Stroke width scaling & sibling naming
        assertEquals(9.6f, ImageAnnotateUtils.computeStrokeWidthPx(1600f, 1200f, 0.008f), 0.01f)
        assertTrue(ImageAnnotateUtils.computeStrokeWidthPx(100f, 100f, Float.NaN) >= 2f)

        val sibling = ImageAnnotateUtils.buildAnnotatedSiblingFile(File("/tmp/ws/photo.png"), timestampMs = 1730000000123L)
        assertEquals(File("/tmp/ws/annotated_1730000000123.jpg"), sibling)
    }

    // ============ parseShortcutAction (W4-6) ============

    @Test
    fun parseShortcutActionMapsAllFourStaticShortcutsAndRejectsUnknowns() {
        assertEquals("new_chat", ImageAnnotateUtils.parseShortcutAction("cn.adgry.maling.shortcut.NEW_CHAT"))
        assertEquals("camera", ImageAnnotateUtils.parseShortcutAction("cn.adgry.maling.shortcut.CAMERA"))
        assertEquals("workspace", ImageAnnotateUtils.parseShortcutAction("cn.adgry.maling.shortcut.WORKSPACE"))
        assertEquals("terminal", ImageAnnotateUtils.parseShortcutAction("cn.adgry.maling.shortcut.TERMINAL"))

        assertNull(ImageAnnotateUtils.parseShortcutAction(null))
        assertNull(ImageAnnotateUtils.parseShortcutAction(""))
        assertNull(ImageAnnotateUtils.parseShortcutAction("   "))
        assertNull(ImageAnnotateUtils.parseShortcutAction("android.intent.action.MAIN"))
        assertNull(ImageAnnotateUtils.parseShortcutAction("cn.adgry.maling.shortcut.UNKNOWN"))
        assertNull(ImageAnnotateUtils.parseShortcutAction("cn.adgry.maling.shortcut.new_chat"))
        assertNull(ImageAnnotateUtils.parseShortcutAction("cn.adgry.maling.shortcut.NEW_CHAT "))
    }

    // ============ Split-Pane Layout Helper (W4-6) ============

    @Test
    fun splitPaneHelperEnforcesExpandedBreakpointAndClampsRatios() {
        assertFalse(ImageAnnotateUtils.supportsSplitPane(390))
        assertFalse(ImageAnnotateUtils.supportsSplitPane(839))
        assertTrue(ImageAnnotateUtils.supportsSplitPane(840))
        assertTrue(ImageAnnotateUtils.supportsSplitPane(1260))

        assertNull(ImageAnnotateUtils.computeSplitPaneRatios(screenWidthDp = 412, splitEnabled = true))
        assertNull(ImageAnnotateUtils.computeSplitPaneRatios(screenWidthDp = 960, splitEnabled = false))

        val defaultRatios = ImageAnnotateUtils.computeSplitPaneRatios(screenWidthDp = 960, splitEnabled = true)
        assertNotNull(defaultRatios)
        assertEquals(0.55f, defaultRatios!!.first, 0.001f)
        assertEquals(0.45f, defaultRatios.second, 0.001f)

        val clampedLow = ImageAnnotateUtils.computeSplitPaneRatios(screenWidthDp = 960, splitEnabled = true, chatWeight = 0.1f)
        assertEquals(0.35f, clampedLow!!.first, 0.001f)
        assertEquals(0.65f, clampedLow.second, 0.001f)

        val nanFallback = ImageAnnotateUtils.computeSplitPaneRatios(screenWidthDp = 960, splitEnabled = true, chatWeight = Float.NaN)
        assertEquals(0.55f, nanFallback!!.first, 0.001f)
    }
}
