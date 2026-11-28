package cn.adgry.maling.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import cn.adgry.maling.util.AppConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.OutputStream

/** 无障碍服务：屏幕内容快照 + Android 11+ 无障碍截屏 + 手势自动化（点击/滑动/返回/主页） */
class MlAccessibilityService : AccessibilityService() {

    companion object {
        private const val SCREENSHOT_TIMEOUT_MS = 15_000L
        internal const val MAX_SNAPSHOT_DEPTH = 40

        @Volatile var instance: MlAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null

        /** 按真实屏幕尺寸比例计算滑动起止坐标 (startX, startY, endX, endY)，兼容大屏与分屏小窗 */
        internal fun computeScrollCoords(widthPx: Int, heightPx: Int, down: Boolean): FloatArray {
            val w = widthPx.coerceAtLeast(1)
            val h = heightPx.coerceAtLeast(1)
            val maxY = (h - 1).coerceAtLeast(1).toFloat()
            val cx = (w * 0.5f).coerceIn(1f, (w - 1).coerceAtLeast(1).toFloat())
            val highY = (h * 0.72f).coerceIn(1f, maxY)
            val lowY = (h * 0.28f).coerceIn(1f, maxY)
            return if (down) floatArrayOf(cx, highY, cx, lowY) else floatArrayOf(cx, lowY, cx, highY)
        }

        /** 将 AccessibilityService.ERROR_TAKE_SCREENSHOT_* 错误码映射为清晰中文提示 */
        internal fun screenshotErrorMessage(errorCode: Int): String = when (errorCode) {
            ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR ->
                "系统截屏内部错误（错误码 1），请稍后重试"
            ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                "无障碍截屏权限未就绪（错误码 2），请在「系统设置 → 无障碍 → ${AppConfig.APP_NAME}无障碍服务」重新开启后再试"
            ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                "截屏请求过于频繁（错误码 3），系统限制连续截屏间隔过短，请稍后再试"
            ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
                "无效的显示屏幕（错误码 4），请确认设备处于亮屏解锁状态后重试"
            ERROR_TAKE_SCREENSHOT_INVALID_WINDOW ->
                "当前窗口无效或暂不可捕获（错误码 5），请切换回正常应用界面后重试"
            ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                "当前界面受安全保护（FLAG_SECURE，如密码或隐私页面，错误码 6），系统禁止截屏"
            else ->
                "无障碍截屏失败（错误码 $errorCode），请确认无障碍服务已开启且当前页面允许截屏"
        }

        /** 安全写入 PNG 到目标文件；任何写入/编码失败或协程取消都会清理半截文件 */
        internal suspend fun writePngSafely(
            destFile: File,
            writePng: (OutputStream) -> Boolean,
        ): Result<File> = withContext(Dispatchers.IO) {
            var succeeded = false
            try {
                destFile.parentFile?.mkdirs()
                destFile.outputStream().buffered().use { out ->
                    if (!writePng(out)) {
                        error("PNG 编码写入失败")
                    }
                }
                succeeded = true
                Result.success(destFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                if (!succeeded) {
                    runCatching { destFile.delete() }
                }
            }
        }

        @RequiresApi(Build.VERSION_CODES.R)
        private suspend fun requestHardwareScreenshot(svc: AccessibilityService): Result<ScreenshotResult>? =
            withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
                suspendCancellableCoroutine<Result<ScreenshotResult>> { cont ->
                    try {
                        svc.takeScreenshot(
                            Display.DEFAULT_DISPLAY,
                            svc.mainExecutor,
                            object : TakeScreenshotCallback {
                                override fun onSuccess(screenshot: ScreenshotResult) {
                                    if (!cont.isActive) {
                                        runCatching { screenshot.hardwareBuffer.close() }
                                        return
                                    }
                                    cont.resume(Result.success(screenshot)) { _, res, _ ->
                                        res.getOrNull()?.let { runCatching { it.hardwareBuffer.close() } }
                                    }
                                }

                                override fun onFailure(errorCode: Int) {
                                    if (cont.isActive) {
                                        cont.resume(Result.failure(IllegalStateException(screenshotErrorMessage(errorCode)))) { _, _, _ -> }
                                    }
                                }
                            },
                        )
                    } catch (e: Exception) {
                        if (cont.isActive) {
                            cont.resume(Result.failure(e)) { _, _, _ -> }
                        }
                    }
                }
            }

        @RequiresApi(Build.VERSION_CODES.R)
        private suspend fun saveScreenshotToFile(screenshot: ScreenshotResult, destFile: File): Result<File> {
            val hwBuf = screenshot.hardwareBuffer
            return try {
                withContext(Dispatchers.IO) {
                    var hwBitmap: Bitmap? = null
                    var swBitmap: Bitmap? = null
                    try {
                        hwBitmap = Bitmap.wrapHardwareBuffer(hwBuf, screenshot.colorSpace)
                            ?: return@withContext Result.failure(IllegalStateException("无法解析屏幕硬件缓冲区"))
                        swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            ?: return@withContext Result.failure(IllegalStateException("无法将截屏转换为软件位图"))
                        writePngSafely(destFile) { out ->
                            swBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                    } finally {
                        runCatching { swBitmap?.recycle() }
                        runCatching { hwBitmap?.recycle() }
                    }
                }
            } finally {
                runCatching { hwBuf.close() }
            }
        }

        /** 通过 Android 11+ 无障碍服务截取当前屏幕并保存为 PNG，确保 HardwareBuffer 与 Bitmap 在 finally 中安全释放 */
        suspend fun captureScreenshot(destFile: File): Result<File> {
            val svc = instance ?: return Result.failure(
                IllegalStateException(
                    "无障碍服务未启用：请前往「设置 → 工具与权限 → 无障碍服务」一键跳转系统设置，开启「${AppConfig.APP_NAME}无障碍服务」后重试",
                ),
            )
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                return Result.failure(
                    UnsupportedOperationException(
                        "无障碍截屏需要 Android 11（API 30）及以上系统，当前系统为 Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）",
                    ),
                )
            }

            val screenshotRes = requestHardwareScreenshot(svc)
                ?: return Result.failure(IllegalStateException("无障碍截屏超时（15 秒未收到系统回调），请重试或检查无障碍服务状态"))
            val screenshot = screenshotRes.getOrElse { return Result.failure(it) }
            return saveScreenshotToFile(screenshot, destFile)
        }

        /** 屏幕文本快照（前 200 个可交互/文本节点，限制最大递归深度防深层视图栈溢出/ANR） */
        fun snapshot(maxNodes: Int = 200, maxDepth: Int = MAX_SNAPSHOT_DEPTH): String {
            val svc = instance ?: return "ERROR: 无障碍服务未启用"
            val root = svc.rootInActiveWindow ?: return "(当前窗口无可读取内容)"
            val depthCap = maxDepth.coerceIn(1, MAX_SNAPSHOT_DEPTH)
            val sb = StringBuilder()
            var count = 0
            fun walk(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || count >= maxNodes || depth > depthCap) return
                val text = node.text?.toString()?.trim()
                val desc = node.contentDescription?.toString()?.trim()
                val cls = node.className?.toString()?.substringAfterLast('.') ?: ""
                if (text?.isNotEmpty() == true || desc?.isNotEmpty() == true) {
                    val r = Rect().also { node.getBoundsInScreen(it) }
                    val label = when {
                        text?.isNotEmpty() == true -> text
                        else -> desc ?: ""
                    }
                    sb.appendLine("${" ".repeat(depth.coerceAtMost(4))}[$cls] \"$label\" @(${r.left},${r.top},${r.right},${r.bottom})")
                    count++
                }
                val childCount = runCatching { node.childCount }.getOrDefault(0)
                for (i in 0 until childCount) {
                    if (count >= maxNodes) break
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    walk(child, depth + 1)
                }
            }
            walk(root, 0)
            return sb.toString().ifBlank { "(无文本节点)" }
        }

        fun tap(x: Float, y: Float): Boolean {
            val svc = instance ?: return false
            val metrics = svc.resources.displayMetrics
            val safeX = x.coerceIn(0f, (metrics.widthPixels - 1).coerceAtLeast(1).toFloat())
            val safeY = y.coerceIn(0f, (metrics.heightPixels - 1).coerceAtLeast(1).toFloat())
            val path = Path().apply { moveTo(safeX, safeY); lineTo(safeX + 1f, safeY) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
                .build()
            return svc.dispatchGesture(gesture, null, Handler(Looper.getMainLooper()))
        }

        fun scroll(down: Boolean): Boolean {
            val svc = instance ?: return false
            val metrics = svc.resources.displayMetrics
            val coords = computeScrollCoords(metrics.widthPixels, metrics.heightPixels, down)
            val path = Path().apply {
                moveTo(coords[0], coords[1])
                lineTo(coords[2], coords[3])
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 280))
                .build()
            return svc.dispatchGesture(gesture, null, Handler(Looper.getMainLooper()))
        }

        fun back(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_BACK) ?: false
        fun home(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_HOME) ?: false
        fun recents(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_RECENTS) ?: false
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }
}
