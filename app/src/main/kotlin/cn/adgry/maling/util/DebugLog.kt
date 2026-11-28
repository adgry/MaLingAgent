package cn.adgry.maling.util

import android.content.Context
import android.util.Log
import cn.adgry.maling.BuildConfig
import cn.adgry.maling.MaLingApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 调试日志：filesDir/logs 下的环形文件日志（两个文件，各最多 512KB），Logcat 与落盘前均脱敏，可导出 zip */
object DebugLog {

    private const val MAX_BYTES = 512L * 1024
    private const val MAX_MSG = 4000

    @Volatile private var dir: File? = null
    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US) }

    // 脱敏规则：覆盖 Bearer/Basic、Google(Gemini) API Key、GitHub PAT/Token、OpenAI/Anthropic sk-、常见键值凭据
    private val bearer = Regex("(?i)\\bbearer\\s+[^\\s,\"'\\]\\}&]+")
    private val basicAuth = Regex("(?i)\\bbasic\\s+[A-Za-z0-9+/=]{8,}")
    private val googleApiKey = Regex("AIza[0-9A-Za-z_-]{20,}")
    private val githubPat = Regex("github_pat_[0-9A-Za-z_]{20,}")
    private val githubToken = Regex("gh[pousr]_[0-9A-Za-z]{20,}")
    private val skKey = Regex("sk-[0-9A-Za-z_-]{16,}")
    private val keyValue = Regex("(?i)(api[_-]?key|authorization|token|password|secret)(\\s*[\"':=]+\\s*)(?:(bearer|basic)\\s+)?[^\\s,\"'}\\]&]+")

    fun init(context: Context) {
        dir = File(context.filesDir, "logs").apply { mkdirs() }
        i("App", "start v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE}")
    }

    internal fun initForTest(logDir: File?) {
        dir = logDir?.apply { mkdirs() }
    }

    internal fun formatThrowable(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }

    fun redact(text: String): String = text
        .replace(bearer, "Bearer ***")
        .replace(basicAuth, "Basic ***")
        .replace(googleApiKey, "AIza***")
        .replace(githubPat, "github_pat_***")
        .replace(githubToken) { m -> m.value.substring(0, 4) + "***" }
        .replace(skKey, "sk-***")
        .replace(keyValue) { m ->
            val scheme = m.groupValues[3]
            if (scheme.isNotEmpty()) "${m.groupValues[1]}${m.groupValues[2]}$scheme ***"
            else "${m.groupValues[1]}${m.groupValues[2]}***"
        }

    fun i(tag: String, msg: String) = write("I", tag, msg, null)
    fun w(tag: String, msg: String, t: Throwable? = null) = write("W", tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = write("E", tag, msg, t)

    internal fun prepareLogPayload(msg: String, t: Throwable?): String {
        val safeMsg = redact(msg.take(MAX_MSG))
        if (t == null) return safeMsg
        val safeTrace = redact(formatThrowable(t))
        return "$safeMsg\n$safeTrace"
    }

    @Synchronized
    private fun write(level: String, tag: String, msg: String, t: Throwable?) {
        val safePayload = prepareLogPayload(msg, t)
        // P0-9：先脱敏再写入 Android Logcat（不把未脱敏的 Throwable 原文传给 Log）
        runCatching {
            when (level) {
                "E" -> Log.e(tag, safePayload)
                "W" -> Log.w(tag, safePayload)
                else -> Log.i(tag, safePayload)
            }
        }
        val d = dir ?: return
        runCatching {
            val f = File(d, "debug.log")
            if (f.length() > MAX_BYTES) {
                val old = File(d, "debug.1.log")
                old.delete()
                f.renameTo(old)
            }
            val line = buildString {
                append(timeFmt.get()!!.format(Date())).append(' ').append(level).append('/').append(tag).append(": ")
                append(safePayload)
                append('\n')
            }
            f.appendText(line, Charsets.UTF_8)
        }
    }

    private suspend fun settingsSummary(): String = runCatching {
        val s = MaLingApp.instance.settingsRepo.settings.first()
        buildString {
            appendLine("providers: ${s.providers.size}")
            s.providers.forEach { p ->
                appendLine("- ${p.name} type=${p.type} baseUrl=${p.baseUrl} apiKey=${if (p.apiKey.isBlank()) "empty" else "set(len=${p.apiKey.length})"}")
            }
            appendLine("sshHost set: ${s.sshHost.isNotBlank()}")
            appendLine("axsUrl set: ${s.axsUrl.isNotBlank()}")
            appendLine("globalProxy set: ${s.globalProxyUrl.isNotBlank()}")
            appendLine("workspaceDir: ${s.workspaceDir}")
        }
    }.getOrElse { "settings summary unavailable: ${it.message}" }

    /** 导出 zip：logs/、crash/、info.txt、settings_summary.txt（均已脱敏，不含密钥原文） */
    suspend fun exportZip(context: Context, out: OutputStream) = withContext(Dispatchers.IO) {
        val summary = settingsSummary()
        ZipOutputStream(out.buffered()).use { zip ->
            fun addText(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(redact(text).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            addText("info.txt", buildString {
                appendLine("time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
                appendLine("version: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                appendLine("device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                appendLine("android: ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
                appendLine("abi: ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
            })
            addText("settings_summary.txt", summary)
            listOf("logs", "crash").forEach { sub ->
                File(context.filesDir, sub).listFiles()?.sortedBy { it.name }?.forEach { f ->
                    if (f.isFile) runCatching { addText("$sub/${f.name}", f.readText()) }
                }
            }
        }
    }
}
