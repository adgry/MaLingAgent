package cn.adgry.maling.service

import android.accessibilityservice.AccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class MlAccessibilityServiceTest {

    @Test
    fun screenshotErrorMessageMapsAllKnownErrorCodesAndFallbackToClearChinese() {
        val codes = listOf(
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW,
        )

        val messages = codes.map { MlAccessibilityService.screenshotErrorMessage(it) }
        assertEquals(codes.size, messages.toSet().size)
        messages.forEach { msg ->
            assertTrue("Expected non-blank Chinese guidance, got: $msg", msg.isNotBlank())
        }

        val internal = MlAccessibilityService.screenshotErrorMessage(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)
        assertTrue(internal.contains("内部错误") && internal.contains("重试"))

        val noAccess = MlAccessibilityService.screenshotErrorMessage(AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS)
        assertTrue(noAccess.contains("无障碍") && noAccess.contains("权限"))

        val tooShort = MlAccessibilityService.screenshotErrorMessage(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT)
        assertTrue(tooShort.contains("频繁") || tooShort.contains("间隔"))

        val invalidDisplay = MlAccessibilityService.screenshotErrorMessage(AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY)
        assertTrue(invalidDisplay.contains("屏幕") || invalidDisplay.contains("显示"))

        val invalidWindow = MlAccessibilityService.screenshotErrorMessage(AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW)
        assertTrue(invalidWindow.contains("窗口"))

        val secureWindow = MlAccessibilityService.screenshotErrorMessage(AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW)
        assertTrue(secureWindow.contains("安全") || secureWindow.contains("禁止截屏"))

        val unknown = MlAccessibilityService.screenshotErrorMessage(99)
        assertTrue(unknown.contains("99") && unknown.contains("截屏失败"))
    }

    @Test
    fun captureScreenshotFailsGracefullyWithChineseGuidanceWhenServiceDisabled() = runTest {
        assertNull(MlAccessibilityService.instance)
        val tmpDir = Files.createTempDirectory("maling_a11y_shot_test").toFile()
        val destFile = File(tmpDir, "nested/shot.png")
        try {
            val result = MlAccessibilityService.captureScreenshot(destFile)
            assertTrue("Expected failure when accessibility service is disabled", result.isFailure)
            val msg = result.exceptionOrNull()?.message.orEmpty()
            assertTrue("Expected Chinese guidance mentioning 无障碍服务未启用, got: $msg", msg.contains("无障碍") && msg.contains("未启用"))
            assertFalse("Destination file must not be created when service is disabled", destFile.exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun writePngSafelyDeletesPartialFileOnCompressionFailureIoExceptionAndCancellation() = runTest {
        val tmpDir = Files.createTempDirectory("maling_a11y_write_test").toFile()
        try {
            // 1. Partial bytes written before compress returns false -> partial file must be deleted
            val compressFailFile = File(tmpDir, "nested/compress_fail.png")
            val compressFailRes = MlAccessibilityService.writePngSafely(compressFailFile) { out ->
                out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
                out.flush()
                false
            }
            assertTrue(compressFailRes.isFailure)
            assertFalse("Partial PNG must be deleted when compress returns false", compressFailFile.exists())

            // 2. Partial bytes written before IOException -> partial file must be deleted
            val ioFailFile = File(tmpDir, "nested/io_fail.png")
            val ioFailRes = MlAccessibilityService.writePngSafely(ioFailFile) { out ->
                out.write(byteArrayOf(1, 2, 3, 4))
                out.flush()
                throw IOException("disk full")
            }
            assertTrue(ioFailRes.isFailure)
            assertFalse("Partial PNG must be deleted when write throws IOException", ioFailFile.exists())

            // 3. CancellationException mid-write -> rethrows CancellationException AND deletes partial file
            val cancelFile = File(tmpDir, "nested/cancel.png")
            var caughtCancel = false
            try {
                MlAccessibilityService.writePngSafely(cancelFile) { out ->
                    out.write(byteArrayOf(9, 8, 7))
                    out.flush()
                    throw CancellationException("cancelled")
                }
            } catch (_: CancellationException) {
                caughtCancel = true
            }
            assertTrue("CancellationException must propagate", caughtCancel)
            assertFalse("Partial PNG must be deleted on cancellation", cancelFile.exists())

            // 4. Success keeps exact written bytes
            val okFile = File(tmpDir, "nested/ok.png")
            val expectedBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
            val okRes = MlAccessibilityService.writePngSafely(okFile) { out ->
                out.write(expectedBytes)
                true
            }
            assertTrue(okRes.isSuccess)
            assertTrue(okFile.exists())
            assertArrayEquals(expectedBytes, okFile.readBytes())
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
