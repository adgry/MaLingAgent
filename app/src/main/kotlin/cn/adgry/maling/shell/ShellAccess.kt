package cn.adgry.maling.shell

import android.content.Context
import cn.adgry.maling.plugin.PluginExecutor
import cn.adgry.maling.provider.LlmClient
import cn.adgry.maling.provider.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * 免提权沙箱 Shell 访问层：
 * - 执行优先级（exec）：AXS[若已配] → PRoot Ubuntu → 内嵌 Termux/BusyBox → localExec（app uid 工作区）
 * - 文件操作（readFile/writeFile/listDir/delete）：纯 app uid，无权限时返回明确中文引导
 */
object ShellAccess {

    enum class Mode { PROOT_UBUNTU, TERMUX_EMBED, AXS, LOCAL_SANDBOX }

    private const val MAX_READ_BYTES = 512 * 1024

    @Volatile
    var axsUrl: String = ""   // AXS/Termux HTTP shell 桥接地址（设置页配置）

    /** 复用共享连接池的 AXS HTTP 客户端，避免每次调用新建 OkHttpClient 泄漏线程池 */
    private val axsBaseClient: OkHttpClient by lazy {
        LlmClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    /** POSIX 单引号安全转义：避免命令注入（禁止 $() / 反引号 / ; / 空格等被 shell 展开） */
    fun shellQuote(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

    /** 纯函数通道判定（便于 JVM 单测） */
    fun resolveMode(prootReady: Boolean, termuxReady: Boolean, axsUrl: String): Mode = when {
        axsUrl.isNotBlank() -> Mode.AXS
        prootReady -> Mode.PROOT_UBUNTU
        termuxReady -> Mode.TERMUX_EMBED
        else -> Mode.LOCAL_SANDBOX
    }

    private fun resolveAvailableMode(ctx: Context?, includeAxs: Boolean): Mode {
        val effectiveAxs = if (includeAxs) axsUrl else ""
        val c = ctx ?: runCatching { cn.adgry.maling.tools.BuiltinTools.appContext() }.getOrNull()
            ?: return resolveMode(prootReady = false, termuxReady = false, axsUrl = effectiveAxs)
        val prootReady = runCatching { PRootUbuntu.status(c).first }.getOrDefault(false)
        val termuxReady = runCatching { TermuxRuntime.isReady(c) }.getOrDefault(false)
        return resolveMode(prootReady = prootReady, termuxReady = termuxReady, axsUrl = effectiveAxs)
    }

    /** 当前实际可用的 Shell 通道 */
    fun availableMode(ctx: Context? = null): Mode = resolveAvailableMode(ctx, includeAxs = true)

    /** 内置沙箱当前通道（与 linuxExec 一致：PRoot Ubuntu → 内嵌 Termux/BusyBox → 本地沙箱，不含 AXS） */
    fun sandboxMode(ctx: Context? = null): Mode = resolveAvailableMode(ctx, includeAxs = false)

    /** 将宿主真实路径映射为对 AI 友好的虚拟 Linux 路径（/home/user/workspace、/data/maling） */
    fun mapToVirtualLinuxPath(
        raw: String,
        wsPath: String,
        termuxHome: String,
        usrPath: String,
        filesDir: String,
    ): String {
        var out = raw
        if (wsPath.isNotEmpty()) out = out.replace(wsPath, "/home/user/workspace")
        if (termuxHome.isNotEmpty()) out = out.replace(termuxHome, "/home/user")
        if (usrPath.isNotEmpty()) out = out.replace(usrPath, "/usr")
        if (filesDir.isNotEmpty()) out = out.replace(filesDir, "/data/maling")
        return out
    }

    /** 将虚拟 Linux 路径映射回宿主路径以便内嵌 Termux 执行 */
    fun mapFromVirtualLinuxPath(cmd: String, wsPath: String, termuxHome: String): String {
        var out = cmd
            .replace("/home/user/workspace", wsPath)
            .replace("/home/user", termuxHome)
            .replace(" ~/", " $termuxHome/")
        if (out.startsWith("~/")) out = "$termuxHome/${out.removePrefix("~/")}"
        return out
    }

    /** AXS/Termux HTTP 桥接执行：POST {url} body=命令，响应纯文本即输出（传入 urlOverride 时仅测试该地址，不修改全局 axsUrl） */
    fun axsExec(command: String, timeoutSec: Long = 15, urlOverride: String? = null): String {
        val url = (urlOverride ?: axsUrl).trim().takeIf { it.isNotBlank() }
            ?: return "ERROR: AXS 未配置（设置→工具与权限）"
        return runCatching {
            val body = command.toRequestBody("text/plain; charset=utf-8".toMediaType())
            val req = Request.Builder().url(url).post(body).build()
            val safeTimeout = timeoutSec.coerceIn(1L, 600L)
            axsBaseClient.newBuilder()
                .readTimeout(Duration.ofSeconds(safeTimeout))
                .callTimeout(Duration.ofSeconds(safeTimeout + 5L))
                .build()
                .newCall(req)
                .execute()
                .use { resp ->
                    if (resp.code !in 200..299) "ERROR(axs): HTTP ${resp.code}"
                    else PluginExecutor.readBoundedBody(resp.body, maxBytes = 256 * 1024).first
                        .take(30000).ifEmpty { "(空响应)" }
                }
        }.getOrElse { "ERROR(axs): ${it.message}" }
    }

    /** 可取消的 AXS HTTP 桥接执行：协程取消时立即 cancel OkHttp Call，防止后台悬挂 */
    internal suspend fun axsExecSuspend(command: String, timeoutSec: Long = 15, urlOverride: String? = null): String {
        val url = (urlOverride ?: axsUrl).trim().takeIf { it.isNotBlank() }
            ?: return "ERROR: AXS 未配置（设置→工具与权限）"
        return withContext(Dispatchers.IO) {
            try {
                val body = command.toRequestBody("text/plain; charset=utf-8".toMediaType())
                val req = Request.Builder().url(url).post(body).build()
                val safeTimeout = timeoutSec.coerceIn(1L, 600L)
                val client = axsBaseClient.newBuilder()
                    .readTimeout(Duration.ofSeconds(safeTimeout))
                    .callTimeout(Duration.ofSeconds(safeTimeout + 5L))
                    .build()
                client.newCall(req).await().use { resp ->
                    if (resp.code !in 200..299) "ERROR(axs): HTTP ${resp.code}"
                    else PluginExecutor.readBoundedBody(resp.body, maxBytes = 256 * 1024).first
                        .take(30000).ifEmpty { "(空响应)" }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "ERROR(axs): ${e.message}"
            }
        }
    }

    /** 判断 TermuxRuntime 输出是否表示引擎启动/执行二进制失败（应降级至 localExec） */
    fun isTermuxLaunchFailure(output: String): Boolean =
        output.startsWith("ERROR(termux):")

    /**
     * 免提权沙箱链统一调度（PRoot Ubuntu → 内嵌 Termux → localExec）：
     * - PRoot 可用且执行成功则返回其输出；
     * - 否则尝试内嵌 Termux，若未就绪或返回 ERROR(termux):（如 ROM 禁执行应用数据目录二进制），自动降级至 localExec。
     */
    internal inline fun executeWithSandboxFallback(
        tryProot: () -> String?,
        termuxReady: () -> Boolean,
        tryTermux: () -> String,
        fallbackLocal: () -> String,
    ): String {
        tryProot()?.let { return it }
        if (termuxReady()) {
            val termuxOut = tryTermux()
            if (!isTermuxLaunchFailure(termuxOut)) return termuxOut
        }
        return fallbackLocal()
    }

    private suspend fun execSandboxChain(
        ctx: Context,
        command: String,
        prootTimeoutSec: Int,
        termuxTimeoutSec: Long,
        localTimeoutSec: Long,
        stdin: String? = null,
    ): String = executeWithSandboxFallback(
        tryProot = {
            if (runCatching { PRootUbuntu.ensure(ctx) }.getOrDefault(false)) {
                val out = try {
                    PRootUbuntu.exec(ctx, command, prootTimeoutSec, stdin = stdin)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (out != null && PRootUbuntu.status(ctx).first) out else null
            } else {
                null
            }
        },
        termuxReady = { runCatching { TermuxRuntime.ensure(ctx) }.getOrDefault(false) },
        tryTermux = { TermuxRuntime.exec(ctx, command, timeoutSec = termuxTimeoutSec, stdin = stdin) },
        fallbackLocal = { runInterruptible(Dispatchers.IO) { localExec(command, localTimeoutSec, stdin = stdin) } },
    )

    /** Linux 沙盒执行：PRoot Ubuntu → 内嵌 Termux → localExec（含虚拟路径双向映射与超时控制） */
    suspend fun linuxExec(command: String, cwd: String = "/root", timeoutSec: Long = 120L): String {
        val c = cn.adgry.maling.tools.BuiltinTools.appContext()
        val ws = cn.adgry.maling.tools.BuiltinTools.workspaceRoot().absolutePath
        val usrPath = File(c.filesDir, "termux/usr").absolutePath
        val termuxHome = File(TermuxRuntime.prefix(c), "home").absolutePath
        val mappedCmd = mapFromVirtualLinuxPath(command, ws, termuxHome)
        val safeTimeout = timeoutSec.coerceIn(1L, 3600L)
        return executeWithSandboxFallback(
            tryProot = {
                val ubOk = runCatching { PRootUbuntu.ensure(c) }.getOrDefault(false)
                if (ubOk) {
                    val out = PRootUbuntu.exec(c, command, safeTimeout.toInt())
                    if (PRootUbuntu.status(c).first) {
                        cn.adgry.maling.util.DebugLog.i(
                            "PRoot",
                            "exec raw head=[${out.lineSequence().take(6).joinToString(" | ").take(400)}]",
                        )
                        out
                    } else {
                        cn.adgry.maling.util.DebugLog.w("PRoot", "proot unavailable (${PRootUbuntu.status(c).second ?: PRootUbuntu.fatalReason()}), 降级内嵌 Termux")
                        null
                    }
                } else {
                    cn.adgry.maling.util.DebugLog.w("PRoot", "ensure failed → ${PRootUbuntu.fatalReason()}, 降级内嵌 Termux")
                    null
                }
            },
            termuxReady = { runCatching { TermuxRuntime.ensure(c) }.getOrDefault(false) },
            tryTermux = {
                val raw = TermuxRuntime.exec(c, mappedCmd, safeTimeout, cwd)
                if (isTermuxLaunchFailure(raw)) raw
                else mapToVirtualLinuxPath(raw, ws, termuxHome, usrPath, c.filesDir.absolutePath)
            },
            fallbackLocal = {
                cn.adgry.maling.util.DebugLog.w("ShellAccess", "Termux unavailable or blocked (${TermuxRuntime.lastError}), 降级本地沙盒")
                val localOut = runInterruptible(Dispatchers.IO) { localExec(mappedCmd, safeTimeout) }
                mapToVirtualLinuxPath(localOut, ws, termuxHome, usrPath, c.filesDir.absolutePath)
            },
        )
    }

    /** 本地沙盒执行（app uid，工作目录=工作区）：toybox 提供常规命令，可访问应用私有目录与工作区 */
    fun localExec(command: String, timeoutSec: Long = 15, stdin: String? = null): String {
        var process: Process? = null
        return try {
            val ws = cn.adgry.maling.tools.BuiltinTools.workspaceRoot()
            val p = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .apply { directory(ws) }
                .start()
            process = p
            if (stdin != null) {
                Thread {
                    runCatching {
                        p.outputStream.use { it.write(stdin.toByteArray(Charsets.UTF_8)) }
                    }
                }.apply { isDaemon = true; start() }
            } else {
                runCatching { p.outputStream.close() }
            }
            val out = StringBuilder()
            val t = Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(out) { if (out.length < 60_000) out.appendLine(line) }
                    }
                } catch (_: InterruptedIOException) {
                } catch (_: IOException) {
                } catch (_: Throwable) {
                }
            }
            t.isDaemon = true
            t.start()
            val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!done) {
                p.destroyForcibly()
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
                return "[sandbox|app权限] (超时 ${timeoutSec}s，已终止。长任务请后台化：nohup … & 后轮询输出文件)"
            }
            val code = p.exitValue()
            t.join(400)
            val result = synchronized(out) { out.toString() }.ifBlank { "(exit=$code，无标准输出)" }
            "[sandbox|app权限] $result"
        } catch (e: InterruptedException) {
            process?.destroyForcibly()
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            "ERROR(sandbox): ${e.message}"
        } finally {
            process?.let { proc ->
                if (proc.isAlive) {
                    proc.destroyForcibly()
                    runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
                }
            }
        }
    }

    /** 沙盒执行：PRoot Ubuntu 优先，内嵌 Termux 兜底，异常或不可用回退本地 toybox */
    suspend fun execSandbox(command: String, timeoutSec: Int = 150, stdin: String? = null): String {
        return try {
            val ctx = cn.adgry.maling.tools.BuiltinTools.appContext()
            execSandboxChain(
                ctx = ctx,
                command = command,
                prootTimeoutSec = timeoutSec,
                termuxTimeoutSec = timeoutSec.toLong(),
                localTimeoutSec = timeoutSec.toLong(),
                stdin = stdin,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            runInterruptible(Dispatchers.IO) { localExec(command, timeoutSec.toLong(), stdin = stdin) }
        }
    }

    /** 统一免提权执行链：AXS[若已配] → PRoot Ubuntu → 内嵌 Termux/BusyBox → localExec */
    suspend fun exec(command: String): String {
        if (axsUrl.isNotBlank()) return axsExecSuspend(command)
        val ctx = cn.adgry.maling.tools.BuiltinTools.appContext()
        return execSandboxChain(
            ctx = ctx,
            command = command,
            prootTimeoutSec = 150,
            termuxTimeoutSec = 30,
            localTimeoutSec = 15,
        )
    }

    /** 纯 app uid 读文本文件（限流读字节防大文件 OOM）；工作区外受限路径给出明确中文提示 */
    suspend fun readFile(path: String, maxBytes: Int = MAX_READ_BYTES): String {
        val f = File(path)
        if (!f.exists()) return "ERROR: 文件不存在: $path"
        if (!f.isFile) return "ERROR: 路径不是普通文件: $path"
        if (!f.canRead()) {
            return "ERROR: 无权限读取系统路径: $path（当前运行于 Android 应用沙箱，工作区外受系统权限限制，请将文件导入工作区后重试）"
        }
        val limit = maxBytes.coerceAtLeast(1024)
        return runCatching {
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            var truncated = false
            f.inputStream().use { input ->
                while (true) {
                    val toRead = minOf(buf.size, (limit - total) + 1)
                    val n = input.read(buf, 0, toRead)
                    if (n < 0) break
                    if (total + n > limit) {
                        val remain = limit - total
                        if (remain > 0) baos.write(buf, 0, remain)
                        truncated = true
                        break
                    }
                    baos.write(buf, 0, n)
                    total += n
                }
            }
            val text = baos.toString(Charsets.UTF_8.name())
            if (truncated) "$text\n…（文件超过 ${limit / 1024} KB，已截断读取）" else text
        }.getOrElse {
            "ERROR: 读取失败（无权限或受沙箱限制: $path）：${it.message}"
        }
    }

    /** 纯 app uid 写文本文件；工作区外受限路径给出明确中文提示 */
    suspend fun writeFile(path: String, data: String): String {
        val target = File(path)
        val parent = target.parentFile
        runCatching { parent?.mkdirs() }
        val cantWriteExisting = target.exists() && !target.canWrite()
        val cantCreateNew = !target.exists() && parent != null && (!parent.exists() || !parent.canWrite())
        if (cantWriteExisting || cantCreateNew) {
            return "ERROR: 无权限写入路径: $path（工作区外路径受 Android 应用沙箱限制，无法越权写入，请改写到工作区目录内）"
        }
        return runCatching {
            target.writeText(data)
            "OK"
        }.getOrElse {
            "ERROR: 写入失败（无权限或受沙箱限制: $path）：${it.message}"
        }
    }

    /** 纯 app uid 列目录；无权限时给出明确中文提示 */
    suspend fun listDir(path: String): String {
        val f = File(path)
        if (!f.exists()) return "ERROR: 目录不存在: $path"
        if (!f.isDirectory) return "ERROR: 路径不是目录: $path"
        if (!f.canRead()) {
            return "ERROR: 无权限读取目录: $path（工作区外目录受 Android 应用沙箱限制，请使用工作区相对路径）"
        }
        return runCatching {
            val entries = f.list() ?: return "ERROR: 无权限读取目录内容: $path（受 Android 应用沙箱限制）"
            if (entries.isEmpty()) "(empty)" else entries.joinToString("\n")
        }.getOrElse {
            "ERROR: 列目录失败（无权限或受沙箱限制: $path）：${it.message}"
        }
    }

    /** 纯 app uid 删除文件/目录；父目录不可写时直接拒绝，防止对目录做局部误删 */
    suspend fun delete(path: String): String {
        val f = File(path)
        if (!f.exists()) return "OK（不存在）"
        val parent = f.parentFile ?: f.absoluteFile.parentFile
        if (parent?.canWrite() != true) {
            return "ERROR: 无权限删除路径: $path（父目录不可写或受 Android 应用沙箱限制，无法删除系统或其他应用文件）"
        }
        return if (f.deleteRecursively()) "OK" else "ERROR: 删除失败（无权限或文件被占用: $path）"
    }
}
