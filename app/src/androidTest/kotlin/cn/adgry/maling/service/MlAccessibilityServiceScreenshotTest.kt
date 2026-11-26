package cn.adgry.maling.service

import android.app.UiAutomation
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.adgry.maling.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MlAccessibilityServiceScreenshotTest {

    @Test
    fun captureScreenshotWritesValidPngWhenAccessibilityServiceEnabled() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext

        // Launch MainActivity so a real non-secure window is on screen for takeScreenshot
        val launchIntent = Intent(targetContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        targetContext.startActivity(launchIntent)
        instrumentation.waitForIdleSync()

        if (!MlAccessibilityService.isEnabled()) {
            // Re-enable via UiAutomation (with FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) so
            // am instrument process restart doesn't leave the service stuck in Crashed services.
            val uiAuto = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val svcName = "${targetContext.packageName}/${MlAccessibilityService::class.java.name}"
            runShellCmd(uiAuto, "settings put secure enabled_accessibility_services \"\"")
            Thread.sleep(300)
            runShellCmd(uiAuto, "settings put secure enabled_accessibility_services $svcName")
            runShellCmd(uiAuto, "settings put secure accessibility_enabled 1")
        }

        var attempts = 0
        while (!MlAccessibilityService.isEnabled() && attempts < 30) {
            Thread.sleep(200)
            attempts++
        }
        assertTrue("MlAccessibilityService failed to bind within 6s", MlAccessibilityService.isEnabled())

        val outFile = File(targetContext.cacheDir, "a11y_capture_verify.png").apply { delete() }
        val extOutFile = targetContext.externalCacheDir?.let { File(it, "a11y_capture_verify.png").apply { delete() } }
        try {
            val res = runBlocking { MlAccessibilityService.captureScreenshot(outFile) }
            assertTrue("Expected captureScreenshot success, got: ${res.exceptionOrNull()}", res.isSuccess)
            assertTrue("PNG file must exist", outFile.isFile)
            assertTrue("PNG file must be non-trivial (>10KB), actual=${outFile.length()}", outFile.length() > 10_000L)

            val header = ByteArray(8)
            outFile.inputStream().use { ins ->
                val read = ins.read(header)
                assertTrue("Expected 8 PNG header bytes, read=$read", read == 8)
            }
            assertArrayEquals(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
                header,
            )

            val bmp = BitmapFactory.decodeFile(outFile.absolutePath)
            assertNotNull("Decoded Bitmap must not be null", bmp)
            assertTrue("Decoded Bitmap width must be > 0", bmp!!.width > 0)
            assertTrue("Decoded Bitmap height must be > 0", bmp.height > 0)
            bmp.recycle()

            if (extOutFile != null) {
                outFile.copyTo(extOutFile, overwrite = true)
            }
        } finally {
            outFile.delete()
        }
    }

    private fun runShellCmd(uiAuto: UiAutomation, cmd: String) {
        val pfd: ParcelFileDescriptor = uiAuto.executeShellCommand(cmd)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }
}
