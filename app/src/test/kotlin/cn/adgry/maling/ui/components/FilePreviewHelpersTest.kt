package cn.adgry.maling.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FilePreviewHelpersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeShareFileNameStripsTraversalPreservesExtensionAndHandlesUnicode() {
        assertEquals("passwd", sanitizeShareFileName("../../etc/passwd"))
        assertEquals("preview_file", sanitizeShareFileName(".."))
        assertEquals("preview_file", sanitizeShareFileName("."))
        assertEquals("preview_file", sanitizeShareFileName("   "))
        assertEquals("bashrc", sanitizeShareFileName(".bashrc"))
        assertEquals("foo_bar.pdf", sanitizeShareFileName("foo..bar.pdf"))
        assertEquals("季度_报告_v1_final.xlsx", sanitizeShareFileName("季度 报告?v1#final.xlsx"))
        assertEquals("c_d.html", sanitizeShareFileName("a/b\\c\u0000d.html"))

        val longName = "中文名称".repeat(40) + ".docx"
        val sanitizedLong = sanitizeShareFileName(longName)
        assertTrue(sanitizedLong.endsWith(".docx"))
        assertTrue(sanitizedLong.toByteArray(Charsets.UTF_8).size <= 255)
        assertFalse(sanitizedLong.contains(".."))
    }

    @Test
    fun cleanupExpiredShareFilesRemovesOnlyExpiredRegularFiles() {
        val shareDir = tempFolder.newFolder("preview_share")
        val now = 1_700_000_000_000L
        val maxAge = 30L * 60L * 1000L

        val expired = File(shareDir, "old.pdf").apply {
            writeText("old")
            setLastModified(now - maxAge - 5_000L)
        }
        val boundaryFresh = File(shareDir, "fresh.pdf").apply {
            writeText("fresh")
            setLastModified(now - maxAge + 5_000L)
        }
        val nestedDir = File(shareDir, "subdir").apply {
            mkdirs()
            setLastModified(now - maxAge - 60_000L)
        }

        cleanupExpiredShareFiles(shareDir = shareDir, nowMs = now, maxAgeMs = maxAge)

        assertFalse(expired.exists())
        assertTrue(boundaryFresh.exists())
        assertTrue(nestedDir.exists())
    }

    @Test
    fun charsetForMimeTypeUsesUtf8ForTextAndNullForBinary() {
        assertEquals("UTF-8", charsetForMimeType("text/html"))
        assertEquals("UTF-8", charsetForMimeType("text/html; charset=utf-8"))
        assertEquals("UTF-8", charsetForMimeType("text/css"))
        assertEquals("UTF-8", charsetForMimeType("application/javascript"))
        assertEquals("UTF-8", charsetForMimeType("image/svg+xml"))
        assertEquals("UTF-8", charsetForMimeType("application/json"))
        assertEquals("UTF-8", charsetForMimeType("text/csv"))

        assertNull(charsetForMimeType("image/png"))
        assertNull(charsetForMimeType("image/jpeg"))
        assertNull(charsetForMimeType("font/woff2"))
        assertNull(charsetForMimeType("application/pdf"))
        assertNull(charsetForMimeType("application/octet-stream"))
    }

    @Test
    fun computePdfTargetDimensionsCapsWidthAndPreservesAspectRatio() {
        assertEquals(1080 to 1527, computePdfTargetDimensions(595, 841, maxWidthPx = 1080))
        assertEquals(1440 to 1080, computePdfTargetDimensions(800, 600, maxWidthPx = 2160))
        assertEquals(1 to 1, computePdfTargetDimensions(0, 800, maxWidthPx = 1080))

        // Extreme tall banner PDF: height capped at 4096 while preserving ratio
        val (w, h) = computePdfTargetDimensions(100, 1000, maxWidthPx = 1440)
        assertEquals(4096, h)
        assertTrue(w in 409..410)
    }

    @Test
    fun computeInSampleSizeDownsamplesOversizedImagesByPowersOfTwo() {
        assertEquals(1, computeInSampleSize(1920, 1080, maxDimension = 4096))
        assertEquals(1, computeInSampleSize(4096, 4096, maxDimension = 4096))
        assertEquals(2, computeInSampleSize(5000, 3000, maxDimension = 4096))
        assertEquals(4, computeInSampleSize(10000, 9000, maxDimension = 4096))
    }

    @Test
    fun navigationDecisionClassifiesHtmlAndOfflineOfficeLinksSafely() {
        val ws = tempFolder.newFolder("ws")
        File(ws, "index.html").writeText("<h1>hi</h1>")

        assertEquals(
            WebNavigationAction.ALLOW_IN_WEBVIEW,
            classifyHtmlNavigation("https://workspace.maling.local/index.html", ws),
        )
        assertEquals(
            WebNavigationAction.ALLOW_IN_WEBVIEW,
            classifyHtmlNavigation("https://workspace.maling.local/sub/missing.html", ws),
        )
        assertEquals(
            WebNavigationAction.ALLOW_IN_WEBVIEW,
            classifyHtmlNavigation("about:blank", ws),
        )
        assertEquals(
            WebNavigationAction.OPEN_EXTERNAL,
            classifyHtmlNavigation("https://example.com/docs", ws),
        )
        assertEquals(
            WebNavigationAction.BLOCK,
            classifyHtmlNavigation("file:///etc/passwd", ws),
        )
        assertEquals(
            WebNavigationAction.BLOCK,
            classifyHtmlNavigation("content://cn.adgry.maling.fileprovider/updates/a.apk", ws),
        )
        assertEquals(
            WebNavigationAction.BLOCK,
            classifyHtmlNavigation("javascript:alert(1)", ws),
        )
        assertEquals(
            WebNavigationAction.BLOCK,
            classifyHtmlNavigation("https://workspace.maling.local/../secret.txt", ws),
        )

        assertEquals(
            WebNavigationAction.OPEN_EXTERNAL,
            classifyOfflineNavigation("https://example.com/report"),
        )
        assertEquals(
            WebNavigationAction.OPEN_EXTERNAL,
            classifyOfflineNavigation("mailto:team@example.com"),
        )
        assertEquals(
            WebNavigationAction.BLOCK,
            classifyOfflineNavigation("file:///data/local/tmp/x"),
        )
        assertEquals(
            WebNavigationAction.BLOCK,
            classifyOfflineNavigation("javascript:alert(1)"),
        )
    }
}
