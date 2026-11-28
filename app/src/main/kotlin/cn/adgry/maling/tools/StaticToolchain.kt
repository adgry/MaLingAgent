package cn.adgry.maling.tools

import android.content.Context
import cn.adgry.maling.MaLingApp
import cn.adgry.maling.provider.LlmClient
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.AppUpdate
import cn.adgry.maling.util.DebugLog
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

/**
 * v0.4.9 静态工具链兜底（ROM 禁 ptrace 场景的终极方案）：
 * apt 三路全灭（PRoot Ubuntu 被 seccomp 杀 / Termux proot 包装被杀 / Termux dpkg 编译期路径错）
 * 时，下载 musl 静态二进制——完全静态无动态依赖，直接 syscall，Android 内核原生执行零翻译。
 *
 * python：python-build-standalone（astral-sh）cpython-3.13 aarch64-unknown-linux-musl
 * install_only_stripped（26MB tar.gz），解压即用 files/static/python3/bin/python3
 */
object StaticToolchain {
    const val PY_SHA256 = "5616ed1d426cb12cc135e5998b42bfd665cf2f9e3f3f9f6c77c73f0ae26f7d03"
    private const val PY_URL = "https://github.com/astral-sh/python-build-standalone/releases/download/20261110/cpython-3.13.18%2B20261110-aarch64-unknown-linux-musl-install_only_stripped.tar.gz"
    private val PY_URL_FALLBACKS = listOf(
        PY_URL,
        "https://ghfast.top/https://github.com/astral-sh/python-build-standalone/releases/download/20261110/cpython-3.13.18%2B20261110-aarch64-unknown-linux-musl-install_only_stripped.tar.gz",
        "https://gh-proxy.com/https://github.com/astral-sh/python-build-standalone/releases/download/20261110/cpython-3.13.18%2B20261110-aarch64-unknown-linux-musl-install_only_stripped.tar.gz",
    )

    fun pythonDir(ctx: Context): File = File(ctx.filesDir, "static/python3")
    fun pythonBin(ctx: Context): File = File(pythonDir(ctx), "bin/python3")

    fun isPythonReady(ctx: Context): Boolean = pythonBin(ctx).isFile

    /** 计算文件 SHA-256 并与期望十六进制摘要比对（忽略大小写） */
    fun verifySha256(file: File, expectedHex: String): Boolean =
        AppUpdate.verifySha256(file, expectedHex)

    private fun resolveDownloadProxyUrl(): String = runCatching {
        runBlocking {
            withTimeoutOrNull(1000L) {
                val s = MaLingApp.instance.settingsRepo.settings.first()
                ProxySupport.resolveProxyUrl(s.updateProxyUrl, s.globalProxyUrl)
            }
        } ?: ""
    }.getOrDefault("")

    /** 并发排空 stdout/stderr 并带超时等待子进程退出，避免管道缓冲区满或进程挂起死锁 */
    internal fun runVerifyCommand(command: List<String>, timeoutSec: Long = 20L): Pair<Boolean, String> {
        val p = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        return try {
            val out = StringBuilder()
            val drain = Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(out) {
                            if (out.length < 4096) out.appendLine(line)
                        }
                    }
                } catch (_: InterruptedIOException) {
                } catch (_: IOException) {
                }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                runCatching { p.waitFor(3, TimeUnit.SECONDS) }
                drain.join(500)
                return false to synchronized(out) { out.toString() }
            }
            drain.join(500)
            (p.exitValue() == 0) to synchronized(out) { out.toString() }
        } finally {
            if (p.isAlive) {
                p.destroyForcibly()
                runCatching { p.waitFor(2, TimeUnit.SECONDS) }
            }
        }
    }

    /** 下载并解压静态 python（阻塞，跑在 IO 协程，遵循 ProxySupport 全局/更新代理）。成功返回 true */
    fun ensurePython(ctx: Context, log: (String) -> Unit = {}): Boolean {
        if (isPythonReady(ctx)) return true
        val dir = pythonDir(ctx)
        val tmp = File(ctx.cacheDir, "py_static.tar.gz")
        return runCatching {
            log("下载静态 Python（约 26MB）…")
            val proxyUrl = resolveDownloadProxyUrl()
            val client = ProxySupport.applyProxy(
                LlmClient.newBuilder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.MINUTES)
                    .followRedirects(true)
                    .followSslRedirects(false),
                proxyUrl,
            ).build()
            var lastErr: Exception? = null
            for (u in PY_URL_FALLBACKS) {
                var copied = 0L
                tmp.delete()
                try {
                    val req = Request.Builder()
                        .url(u)
                        .header("User-Agent", AppConfig.USER_AGENT_PREFIX)
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        DebugLog.i("StaticToolchain", "downloading: code=${resp.code} len=${resp.body?.contentLength()} src=${u.take(60)}")
                        if (!resp.isSuccessful) error("下载失败 HTTP ${resp.code}")
                        val body = resp.body ?: error("响应体为空")
                        body.byteStream().use { input ->
                            tmp.outputStream().use { os ->
                                val buf = ByteArray(1 shl 16)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    os.write(buf, 0, n)
                                    copied += n
                                }
                            }
                        }
                    }
                    if (copied < 10_000_000) error("下载不完整：仅 $copied 字节（26MB 预期）")
                    if (!verifySha256(tmp, PY_SHA256)) {
                        tmp.delete()
                        error("SHA-256 校验失败，已删除损坏文件")
                    }
                    DebugLog.i("StaticToolchain", "downloaded ${copied / 1048576}MB (sha256 verified) -> ${tmp.absolutePath}")
                    lastErr = null
                    break
                } catch (e: Exception) {
                    tmp.delete()
                    lastErr = e
                    DebugLog.w("StaticToolchain", "source failed (${u.take(40)}): ${e.message}")
                }
            }
            lastErr?.let { throw it }
            if (!tmp.isFile) error("安装包缓存缺失")
            log("解压中…")
            dir.deleteRecursively()
            dir.parentFile?.mkdirs()
            dir.mkdirs()
            try {
                java.util.zip.GZIPInputStream(tmp.inputStream().buffered(), 1 shl 16).use { gz ->
                    extractTar(gz, dir)
                }
            } finally {
                tmp.delete()
            }
            File(dir, "bin").listFiles()?.forEach { runCatching { it.setExecutable(true, false) } }
            val (ok, pOut) = runVerifyCommand(listOf(pythonBin(ctx).absolutePath, "--version"), timeoutSec = 20L)
            DebugLog.i("StaticToolchain", "verify: ok=$ok out=[${pOut.trim()}] bin=${pythonBin(ctx).absolutePath} exists=${pythonBin(ctx).isFile}")
            if (!ok) {
                dir.deleteRecursively()
                error("python --version 验证失败")
            }
            log("静态 Python 就绪")
            DebugLog.i("StaticToolchain", "python ready at ${pythonBin(ctx)}")
            true
        }.onFailure {
            DebugLog.w("StaticToolchain", "install failed: ${it.message}")
            log("安装失败：${it.message}")
        }.getOrDefault(false)
    }

    private fun parsePaxRecords(data: ByteArray): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val text = String(data, Charsets.UTF_8)
        var idx = 0
        while (idx < text.length) {
            val sp = text.indexOf(' ', idx)
            if (sp <= idx) break
            val recLen = text.substring(idx, sp).toIntOrNull() ?: break
            if (recLen <= 0) break
            val nl = text.indexOf('\n', sp + 1)
            val end = if (nl >= 0) nl else text.length
            val kv = text.substring(sp + 1, end)
            val eq = kv.indexOf('=')
            if (eq > 0) {
                result[kv.substring(0, eq)] = kv.substring(eq + 1)
            }
            idx = if (nl >= 0) nl + 1 else text.length
        }
        return result
    }

    /** ustar / GNU 'L'/'K' / PAX 'x' tar 流式解压（支持普通文件/目录/软链/硬链与规范路径逃逸校验） */
    internal fun extractTar(input: java.io.InputStream, destRoot: File) {
        val destCanon = destRoot.canonicalPath.trimEnd(File.separatorChar)
        val header = ByteArray(512)
        var pendingLongName: String? = null
        var pendingLongLink: String? = null
        while (true) {
            var off = 0
            while (off < 512) {
                val n = input.read(header, off, 512 - off)
                if (n < 0) return
                off += n
            }
            if (header.all { it == 0.toByte() }) return
            fun str(a: Int, b: Int) = String(header, a, b - a, Charsets.UTF_8).trimEnd('\u0000', ' ')
            fun oct(a: Int, b: Int): Long {
                val raw = String(header, a, b - a, Charsets.UTF_8).trimEnd('\u0000', ' ')
                return if (raw.isEmpty()) 0L else runCatching { java.lang.Long.parseLong(raw.trim(), 8) }.getOrDefault(0L)
            }
            val type = header[156]
            val mode = oct(100, 108)
            val size = oct(124, 136)
            var name = str(0, 100)
            val prefix = str(345, 500)
            if (prefix.isNotBlank()) name = "$prefix/$name"
            val data = ByteArray(size.toInt())
            var rd = 0
            while (rd < size.toInt()) {
                val n = input.read(data, rd, size.toInt() - rd)
                if (n < 0) error("tar 数据截断")
                rd += n
            }
            val pad = ((512 - (size % 512)) % 512).toInt()
            if (pad > 0) {
                val skip = ByteArray(pad)
                var sk = 0
                while (sk < pad) {
                    val n = input.read(skip, sk, pad - sk)
                    if (n < 0) break
                    sk += n
                }
            }
            when (type) {
                'L'.code.toByte() -> { pendingLongName = String(data, Charsets.UTF_8).trimEnd('\u0000', ' '); continue }
                'K'.code.toByte() -> { pendingLongLink = String(data, Charsets.UTF_8).trimEnd('\u0000', ' '); continue }
                'x'.code.toByte() -> {
                    val pax = parsePaxRecords(data)
                    pax["path"]?.let { pendingLongName = it }
                    pax["linkpath"]?.let { pendingLongLink = it }
                    continue
                }
                'g'.code.toByte() -> continue
            }
            val realName = (pendingLongName ?: name).replace('\\', '/').trimStart('/')
            val linkTarget = pendingLongLink ?: str(157, 257)
            pendingLongName = null
            pendingLongLink = null
            if (realName.isEmpty() || realName == "." || realName.split('/').any { it == ".." }) continue
            val out = File(destRoot, realName.removePrefix("./"))
            val outCanon = runCatching { out.canonicalPath }.getOrNull() ?: continue
            if (outCanon != destCanon && !outCanon.startsWith(destCanon + File.separator)) continue
            when (type) {
                '5'.code.toByte() -> out.mkdirs()
                '2'.code.toByte() -> runCatching {
                    out.parentFile?.mkdirs()
                    Files.deleteIfExists(out.toPath())
                    Files.createSymbolicLink(out.toPath(), Paths.get(linkTarget))
                }
                '1'.code.toByte() -> runCatching {
                    val cleanTarget = linkTarget.replace('\\', '/').trimStart('/').removePrefix("./")
                    if (cleanTarget.split('/').any { it == ".." }) return@runCatching
                    val targetFile = File(destRoot, cleanTarget)
                    val targetCanon = targetFile.canonicalPath
                    if (!targetCanon.startsWith(destCanon + File.separator)) return@runCatching
                    out.parentFile?.mkdirs()
                    Files.deleteIfExists(out.toPath())
                    if (targetFile.exists()) {
                        runCatching { Files.createLink(out.toPath(), targetFile.toPath()) }
                            .onFailure { targetFile.copyTo(out, overwrite = true) }
                    }
                }
                '0'.code.toByte(), 0.toByte() -> {
                    out.parentFile?.mkdirs()
                    out.writeBytes(data)
                    if ((mode and 0b001_001_001L) != 0L) {
                        runCatching { out.setExecutable(true, false) }
                    }
                }
            }
        }
    }
}
