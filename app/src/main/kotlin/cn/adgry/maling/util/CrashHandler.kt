package cn.adgry.maling.util

import android.app.Application
import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 全局崩溃捕获：堆栈脱敏后落盘 filesDir/crash/，下次启动提示用户复制上报 */
object CrashHandler {

    private const val MAX_REPORTS = 5

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { DebugLog.e("Crash", "uncaught exception in thread ${thread.name}", throwable) }
            runCatching {
                val dir = File(app.filesDir, "crash")
                writeCrashReport(
                    dir = dir,
                    threadName = thread.name,
                    throwable = throwable,
                    versionInfo = "v${cn.adgry.maling.BuildConfig.VERSION_NAME} (${cn.adgry.maling.BuildConfig.VERSION_CODE})",
                    deviceInfo = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE}",
                )
            }
            runCatching { DebugLog.flush(timeoutMs = 500L) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    internal fun buildCrashReportText(
        threadName: String,
        throwable: Throwable,
        versionInfo: String = "unknown",
        deviceInfo: String = "unknown",
        now: Date = Date(),
    ): String {
        val raw = buildString {
            appendLine("time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(now)}")
            appendLine("thread: $threadName")
            appendLine("version: $versionInfo")
            appendLine("device: $deviceInfo")
            appendLine()
            appendLine(DebugLog.formatThrowable(throwable))
        }
        return DebugLog.redact(raw)
    }

    internal fun writeCrashReport(
        dir: File,
        threadName: String,
        throwable: Throwable,
        versionInfo: String = "unknown",
        deviceInfo: String = "unknown",
        now: Date = Date(),
    ): File? = runCatching {
        if (!dir.exists() && !dir.mkdirs()) return null
        if (!dir.isDirectory || !dir.canWrite()) return null
        val name = "crash_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(now) + ".txt"
        val reportFile = File(dir, name)
        reportFile.writeText(
            buildCrashReportText(
                threadName = threadName,
                throwable = throwable,
                versionInfo = versionInfo,
                deviceInfo = deviceInfo,
                now = now,
            ),
            Charsets.UTF_8,
        )
        // 只保留最近 5 份
        dir.listFiles { f -> f.isFile && f.name.startsWith("crash_") }
            ?.sortedByDescending { it.name }
            ?.drop(MAX_REPORTS)
            ?.forEach { runCatching { it.delete() } }
        reportFile
    }.getOrNull()

    /** 最近一次崩溃报告（用于启动提示，确保脱敏） */
    fun latestReport(context: Context): String? = runCatching {
        val dir = File(context.filesDir, "crash")
        dir.listFiles { f -> f.isFile }
            ?.maxByOrNull { it.name }
            ?.takeIf { it.length() > 0 }
            ?.readText(Charsets.UTF_8)
            ?.let { DebugLog.redact(it) }
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { File(context.filesDir, "crash").deleteRecursively() }
    }
}
